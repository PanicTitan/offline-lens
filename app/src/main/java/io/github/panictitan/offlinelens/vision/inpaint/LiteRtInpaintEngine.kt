package io.github.panictitan.offlinelens.vision.inpaint

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.GpuDelegate
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Stage 4 (Neural Tier): Google AI Edge LiteRT 1.4.0 GPU Inpainting Engine.
 *
 * Runs quantized LaMa-Dilated / big-lama-512 `.tflite` neural inpainting models locally on
 * GPU (via `com.google.ai.edge.litert:litert:1.4.0` & `litert-gpu:1.4.0`) with automatic
 * multi-threaded CPU XNNPACK fallback.
 *
 * High-precision enhancements:
 * - Automatically detects input tensor order (image vs mask) and layout (NHWC vs NCHW).
 * - Runs neural inference on a generous high-resolution local crop around the masked text
 *   region instead of squashing a 1920px image down to 512px (2x–4x sharper background texture).
 * - Feather-blends the inpainted mask boundary (4px smooth alpha ramp) for seamless edges.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LiteRtInpaintEngine : Closeable {

    private val inferenceDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val nativeLock = Any()

    @Volatile
    private var interpreter: Interpreter? = null
    private var gpuDelegate: GpuDelegate? = null
    private var loadedPath: String? = null
    @Volatile
    private var activeAcceleratorLabel: String = "Standby (OpenCV Telea)"

    val isReady: Boolean
        get() = interpreter != null

    val acceleratorStatus: String
        get() = activeAcceleratorLabel

    suspend fun loadModel(modelFile: File?): Boolean = withContext(inferenceDispatcher) {
        synchronized(nativeLock) {
            if (modelFile == null || !modelFile.exists()) {
                releaseInternalLocked()
                activeAcceleratorLabel = "Standby (OpenCV Telea)"
                return@withContext false
            }
            if (loadedPath == modelFile.absolutePath && interpreter != null) {
                return@withContext true
            }
            releaseInternalLocked()

            val gpuInit = tryCreateGpuInterpreter(modelFile)
            if (gpuInit != null) {
                interpreter = gpuInit.first
                gpuDelegate = gpuInit.second
                loadedPath = modelFile.absolutePath
                activeAcceleratorLabel = "LiteRT GPU Delegate"
                Log.i(TAG, "LiteRT GPU neural inpainting initialized from ${modelFile.name}")
                return@withContext true
            }

            val cpuInit = tryCreateCpuInterpreter(modelFile)
            if (cpuInit != null) {
                interpreter = cpuInit
                loadedPath = modelFile.absolutePath
                activeAcceleratorLabel = "LiteRT CPU XNNPACK"
                Log.i(TAG, "LiteRT CPU neural inpainting initialized from ${modelFile.name}")
                return@withContext true
            }

            activeAcceleratorLabel = "Fallback (OpenCV Telea)"
            false
        }
    }

    private fun tryCreateGpuInterpreter(modelFile: File): Pair<Interpreter, GpuDelegate>? {
        var delegate: GpuDelegate? = null
        return try {
            delegate = GpuDelegate()
            val options = Interpreter.Options().apply {
                addDelegate(delegate)
                setNumThreads(4)
            }
            val interp = Interpreter(modelFile, options)
            interp to delegate
        } catch (t: Throwable) {
            runCatching { delegate?.close() }
            Log.w(TAG, "LiteRT GPU Delegate unavailable on device (${t.message}); trying CPU")
            null
        }
    }

    private fun tryCreateCpuInterpreter(modelFile: File): Interpreter? {
        return try {
            val options = Interpreter.Options().apply {
                setNumThreads(4)
                setUseXNNPACK(true)
            }
            Interpreter(modelFile, options)
        } catch (t: Throwable) {
            Log.w(TAG, "LiteRT CPU initialization failed: ${t.message}")
            null
        }
    }

    /**
     * Runs high-resolution local-crop LaMa neural inpainting on [sourceBitmap] using binary
     * [maskBytes] (0 or 255) and feather-blends ONLY the masked regions back into the original
     * resolution bitmap so unmasked pixels retain 100% original crispness.
     */
    suspend fun inpaintHighPrecision(
        sourceBitmap: Bitmap,
        maskBytes: ByteArray
    ): Bitmap? = withContext(inferenceDispatcher) {
        synchronized(nativeLock) {
            val interp = interpreter ?: return@withContext null
            if (sourceBitmap.isRecycled || sourceBitmap.width <= 0 || sourceBitmap.height <= 0) {
                return@withContext null
            }

            val origW = sourceBitmap.width
            val origH = sourceBitmap.height

            try {
                // 1. Find tight bounding box of all masked pixels for high-res local context cropping
                var minX = origW
                var minY = origH
                var maxX = -1
                var maxY = -1
                for (y in 0 until origH) {
                    val rowOff = y * origW
                    for (x in 0 until origW) {
                        if ((maskBytes[rowOff + x].toInt() and 0xFF) > 0) {
                            if (x < minX) minX = x
                            if (y < minY) minY = y
                            if (x > maxX) maxX = x
                            if (y > maxY) maxY = y
                        }
                    }
                }
                if (maxX < minX || maxY < minY) {
                    return@withContext sourceBitmap.copy(Bitmap.Config.ARGB_8888, true)
                }

            // Expand into a generous square-ish context crop (gives LaMa rich surrounding texture
            // while keeping 2x–4x higher effective pixel resolution than full-frame downscaling)
            val maskW = maxX - minX + 1
            val maskH = maxY - minY + 1
            val padX = max(96, (maskW * 0.38f).roundToInt())
            val padY = max(96, (maskH * 0.55f).roundToInt())

            var cropLeft = max(0, minX - padX)
            var cropTop = max(0, minY - padY)
            var cropRight = min(origW, maxX + 1 + padX)
            var cropBottom = min(origH, maxY + 1 + padY)

            // Keep crop at least 512px in each dimension (when image is big enough) and near-square
            val desiredSide = max(MODEL_INPUT_SIZE, max(cropRight - cropLeft, cropBottom - cropTop))
            val targetW = min(origW, desiredSide)
            val targetH = min(origH, desiredSide)
            val centerX = (cropLeft + cropRight) / 2
            val centerY = (cropTop + cropBottom) / 2
            cropLeft = (centerX - targetW / 2).coerceIn(0, max(0, origW - targetW))
            cropTop = (centerY - targetH / 2).coerceIn(0, max(0, origH - targetH))
            val cropW = min(targetW, origW - cropLeft).coerceAtLeast(1)
            val cropH = min(targetH, origH - cropTop).coerceAtLeast(1)

            // 2. Inspect input tensors cleanly (supports both [image, mask] and [mask, image], NHWC and NCHW)
            val inputCount = interp.inputTensorCount
            var imageInputIdx = 0
            var maskInputIdx = 1
            if (inputCount >= 2) {
                val s0 = interp.getInputTensor(0).shape()
                val s1 = interp.getInputTensor(1).shape()
                val c0 = channelCountOf(s0)
                val c1 = channelCountOf(s1)
                if (c0 == 1 && c1 == 3) {
                    imageInputIdx = 1
                    maskInputIdx = 0
                }
            }

            val imgTensor = interp.getInputTensor(imageInputIdx)
            val imgShape = imgTensor.shape()
            val isNchw = imgShape.size == 4 && imgShape[1] <= 4 && imgShape[2] > 16
            val netH = if (imgShape.size == 4) (if (isNchw) imgShape[2] else imgShape[1]) else MODEL_INPUT_SIZE
            val netW = if (imgShape.size == 4) (if (isNchw) imgShape[3] else imgShape[2]) else MODEL_INPUT_SIZE
            val imgIsUint8 = imgTensor.dataType() == DataType.UINT8

            // Note: Bitmap.createBitmap / createScaledBitmap may return sourceBitmap itself when
            // dimensions match and the bitmap is immutable, so never manually recycle them here.
            val cropBitmap = Bitmap.createBitmap(sourceBitmap, cropLeft, cropTop, cropW, cropH)
            val scaledImg = if (cropW != netW || cropH != netH) {
                Bitmap.createScaledBitmap(cropBitmap, netW, netH, true)
            } else {
                cropBitmap
            }

            val scaledPixels = IntArray(netW * netH)
            scaledImg.getPixels(scaledPixels, 0, netW, 0, 0, netW, netH)

            val imgBuf = ByteBuffer.allocateDirect(
                netW * netH * 3 * if (imgIsUint8) 1 else 4
            ).order(ByteOrder.nativeOrder())

            val maskIsUint8 = inputCount >= 2 && interp.getInputTensor(maskInputIdx).dataType() == DataType.UINT8
            val maskBuf = ByteBuffer.allocateDirect(
                netW * netH * if (maskIsUint8) 1 else 4
            ).order(ByteOrder.nativeOrder())

            val netMask = FloatArray(netW * netH)
            for (y in 0 until netH) {
                val srcY = (cropTop + ((y.toFloat() / netH) * cropH).toInt()).coerceIn(0, origH - 1)
                val rowOff = srcY * origW
                for (x in 0 until netW) {
                    val srcX = (cropLeft + ((x.toFloat() / netW) * cropW).toInt()).coerceIn(0, origW - 1)
                    val m = if ((maskBytes[rowOff + srcX].toInt() and 0xFF) > 0) 1f else 0f
                    netMask[y * netW + x] = m
                    if (maskIsUint8) {
                        maskBuf.put(if (m > 0.5f) 255.toByte() else 0.toByte())
                    } else {
                        maskBuf.putFloat(m)
                    }
                }
            }

            if (isNchw) {
                val plane = netW * netH
                val rArr = FloatArray(plane)
                val gArr = FloatArray(plane)
                val bArr = FloatArray(plane)
                for (idx in 0 until plane) {
                    val px = scaledPixels[idx]
                    val keep = 1f - netMask[idx]
                    rArr[idx] = (Color.red(px) / 255f) * keep
                    gArr[idx] = (Color.green(px) / 255f) * keep
                    bArr[idx] = (Color.blue(px) / 255f) * keep
                }
                if (imgIsUint8) {
                    for (v in rArr) imgBuf.put((v * 255f).roundToInt().coerceIn(0, 255).toByte())
                    for (v in gArr) imgBuf.put((v * 255f).roundToInt().coerceIn(0, 255).toByte())
                    for (v in bArr) imgBuf.put((v * 255f).roundToInt().coerceIn(0, 255).toByte())
                } else {
                    for (v in rArr) imgBuf.putFloat(v)
                    for (v in gArr) imgBuf.putFloat(v)
                    for (v in bArr) imgBuf.putFloat(v)
                }
            } else {
                for (idx in 0 until netW * netH) {
                    val px = scaledPixels[idx]
                    val keep = 1f - netMask[idx]
                    if (imgIsUint8) {
                        imgBuf.put((Color.red(px) * keep).roundToInt().coerceIn(0, 255).toByte())
                        imgBuf.put((Color.green(px) * keep).roundToInt().coerceIn(0, 255).toByte())
                        imgBuf.put((Color.blue(px) * keep).roundToInt().coerceIn(0, 255).toByte())
                    } else {
                        imgBuf.putFloat((Color.red(px) / 255f) * keep)
                        imgBuf.putFloat((Color.green(px) / 255f) * keep)
                        imgBuf.putFloat((Color.blue(px) / 255f) * keep)
                    }
                }
            }
            imgBuf.rewind()
            maskBuf.rewind()

            val outTensor = interp.getOutputTensor(0)
            val outShape = outTensor.shape()
            val outIsNchw = outShape.size == 4 && outShape[1] <= 4 && outShape[2] > 16
            val outIsUint8 = outTensor.dataType() == DataType.UINT8
            val outBuf = ByteBuffer.allocateDirect(
                netW * netH * 3 * if (outIsUint8) 1 else 4
            ).order(ByteOrder.nativeOrder())
            val outputs = mutableMapOf<Int, Any>(0 to outBuf)

            if (inputCount >= 2) {
                val inputArray: Array<Any> = if (imageInputIdx == 0) {
                    arrayOf(imgBuf, maskBuf)
                } else {
                    arrayOf(maskBuf, imgBuf)
                }
                interp.runForMultipleInputsOutputs(inputArray, outputs)
            } else {
                val rgbmBuf = ByteBuffer.allocateDirect(netW * netH * 4 * 4).order(ByteOrder.nativeOrder())
                for (i in 0 until netW * netH) {
                    rgbmBuf.putFloat(imgBuf.float)
                    rgbmBuf.putFloat(imgBuf.float)
                    rgbmBuf.putFloat(imgBuf.float)
                    rgbmBuf.putFloat(maskBuf.float)
                }
                rgbmBuf.rewind()
                interp.run(rgbmBuf, outBuf)
            }

            outBuf.rewind()
            val plane = netW * netH
            val outPixels = IntArray(plane)

            if (outIsUint8) {
                val outBytes = ByteArray(plane * 3)
                outBuf.get(outBytes)
                for (idx in 0 until plane) {
                    val r = (if (outIsNchw) outBytes[idx] else outBytes[idx * 3]).toInt() and 0xFF
                    val g = (if (outIsNchw) outBytes[plane + idx] else outBytes[idx * 3 + 1]).toInt() and 0xFF
                    val b = (if (outIsNchw) outBytes[plane * 2 + idx] else outBytes[idx * 3 + 2]).toInt() and 0xFF
                    outPixels[idx] = Color.argb(255, r, g, b)
                }
            } else {
                val outFloats = FloatArray(plane * 3)
                outBuf.asFloatBuffer().get(outFloats)

                var maxVal = 0f
                val step = (outFloats.size / 96).coerceAtLeast(1)
                var sIdx = 0
                while (sIdx < outFloats.size) {
                    if (outFloats[sIdx] > maxVal) maxVal = outFloats[sIdx]
                    sIdx += step
                }
                val multiplier = if (maxVal <= 1.5f) 255f else 1f

                for (idx in 0 until plane) {
                    val rF = if (outIsNchw) outFloats[idx] else outFloats[idx * 3]
                    val gF = if (outIsNchw) outFloats[plane + idx] else outFloats[idx * 3 + 1]
                    val bF = if (outIsNchw) outFloats[plane * 2 + idx] else outFloats[idx * 3 + 2]
                    val r = (rF * multiplier).roundToInt().coerceIn(0, 255)
                    val g = (gF * multiplier).roundToInt().coerceIn(0, 255)
                    val b = (bF * multiplier).roundToInt().coerceIn(0, 255)
                    outPixels[idx] = Color.argb(255, r, g, b)
                }
            }

            val neuralSmall = Bitmap.createBitmap(outPixels, netW, netH, Bitmap.Config.ARGB_8888)
            val upscaledCrop = if (cropW != netW || cropH != netH) {
                Bitmap.createScaledBitmap(neuralSmall, cropW, cropH, true)
            } else {
                neuralSmall
            }

            // 3. Feather-blend the inpainted local crop back into the full-res bitmap
            val resultBitmap = sourceBitmap.copy(Bitmap.Config.ARGB_8888, true)
                ?: return@withContext null
            val cropOrigPixels = IntArray(cropW * cropH)
            val cropNeuralPixels = IntArray(cropW * cropH)
            resultBitmap.getPixels(cropOrigPixels, 0, cropW, cropLeft, cropTop, cropW, cropH)
            upscaledCrop.getPixels(cropNeuralPixels, 0, cropW, 0, 0, cropW, cropH)

            val featherAlpha = computeFeatheredCropAlpha(maskBytes, origW, cropLeft, cropTop, cropW, cropH, radius = 3)
            for (p in cropOrigPixels.indices) {
                val a = featherAlpha[p]
                if (a >= 0.99f) {
                    cropOrigPixels[p] = cropNeuralPixels[p]
                } else if (a > 0.01f) {
                    val oPx = cropOrigPixels[p]
                    val nPx = cropNeuralPixels[p]
                    val inv = 1f - a
                    val r = (Color.red(oPx) * inv + Color.red(nPx) * a).roundToInt().coerceIn(0, 255)
                    val g = (Color.green(oPx) * inv + Color.green(nPx) * a).roundToInt().coerceIn(0, 255)
                    val b = (Color.blue(oPx) * inv + Color.blue(nPx) * a).roundToInt().coerceIn(0, 255)
                    cropOrigPixels[p] = Color.argb(255, r, g, b)
                }
            }
            resultBitmap.setPixels(cropOrigPixels, 0, cropW, cropLeft, cropTop, cropW, cropH)
            resultBitmap
        } catch (t: Throwable) {
            Log.w(TAG, "LiteRT neural inpainting failed, falling back to OpenCV Telea", t)
            null
        }
        }
    }

    private fun channelCountOf(shape: IntArray): Int {
        if (shape.size != 4) return 3
        return if (shape[1] <= 4 && shape[2] > 16) shape[1] else shape[3]
    }

    /**
     * Builds a smooth separable box-blurred alpha ramp around the binary mask inside the crop
     * so neural-inpainted pixels blend invisibly with surrounding original pixels.
     */
    private fun computeFeatheredCropAlpha(
        maskBytes: ByteArray,
        origW: Int,
        cropLeft: Int,
        cropTop: Int,
        cropW: Int,
        cropH: Int,
        radius: Int
    ): FloatArray {
        val raw = FloatArray(cropW * cropH)
        for (y in 0 until cropH) {
            val rowOff = (cropTop + y) * origW
            val dstOff = y * cropW
            for (x in 0 until cropW) {
                raw[dstOff + x] = if ((maskBytes[rowOff + cropLeft + x].toInt() and 0xFF) > 0) 1f else 0f
            }
        }
        val horiz = FloatArray(cropW * cropH)
        val win = (radius * 2 + 1).toFloat()
        for (y in 0 until cropH) {
            val rowOff = y * cropW
            for (x in 0 until cropW) {
                var sum = 0f
                for (dx in -radius..radius) {
                    val nx = (x + dx).coerceIn(0, cropW - 1)
                    sum += raw[rowOff + nx]
                }
                horiz[rowOff + x] = sum / win
            }
        }
        val out = FloatArray(cropW * cropH)
        for (y in 0 until cropH) {
            val rowOff = y * cropW
            for (x in 0 until cropW) {
                if (raw[rowOff + x] >= 0.5f) {
                    // Keep interior mask fully opaque so zero original text bleeds through
                    out[rowOff + x] = 1f
                } else {
                    var sum = 0f
                    for (dy in -radius..radius) {
                        val ny = (y + dy).coerceIn(0, cropH - 1)
                        sum += horiz[ny * cropW + x]
                    }
                    out[rowOff + x] = (sum / win).coerceIn(0f, 1f)
                }
            }
        }
        return out
    }

    private fun releaseInternalLocked() {
        runCatching { interpreter?.close() }
        runCatching { gpuDelegate?.close() }
        interpreter = null
        gpuDelegate = null
        loadedPath = null
    }

    override fun close() {
        synchronized(nativeLock) {
            releaseInternalLocked()
        }
    }

    companion object {
        private const val TAG = "LiteRtInpaintEngine"
        private const val MODEL_INPUT_SIZE = 512
    }
}
