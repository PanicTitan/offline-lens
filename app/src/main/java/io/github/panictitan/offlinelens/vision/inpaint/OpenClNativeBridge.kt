package io.github.panictitan.offlinelens.vision.inpaint

import android.graphics.Bitmap
import android.util.Log

/**
 * JNI bridge to app/src/main/cpp/inpaint_opencl.cpp (libofflinelens_opencl.so).
 * Dynamically dlopens vendor libOpenCL.so on device and falls back gracefully when
 * native OpenCL or vendor GPU drivers are unavailable.
 */
object OpenClNativeBridge {

    private const val TAG = "OpenClNativeBridge"

    val isNativeLibraryLoaded: Boolean = try {
        System.loadLibrary("offlinelens_opencl")
        true
    } catch (t: Throwable) {
        Log.i(TAG, "Native OpenCL bridge not bundled/loaded (${t.message}); using OpenCV 4.10.0 fallback.")
        false
    }

    fun isOpenClGpuAvailable(): Boolean {
        if (!isNativeLibraryLoaded) return false
        return try {
            nativeCheckOpenCl()
        } catch (t: Throwable) {
            Log.w(TAG, "OpenCL probe failed", t)
            false
        }
    }

    fun getOpenClDeviceInfo(): String {
        if (!isNativeLibraryLoaded) return "OpenCV 4.10.0 Native CPU"
        return try {
            nativeGetOpenClDeviceInfo()
        } catch (_: Throwable) {
            "OpenCV 4.10.0 Native CPU"
        }
    }

    /**
     * Runs GPU mask dilation + OpenCL harmonic inpainting in-place on [bitmap] and returns
     * packed [fgArgb, bgArgb, bgVariance] triples for each box in [boxRects], or null if
     * GPU execution is unavailable (triggering OpenCV Telea fallback).
     */
    fun inpaintAndSampleColors(
        bitmap: Bitmap,
        maskBytes: ByteArray,
        boxRects: IntArray,
        dilateRadius: Int = 3,
        iterations: Int = 14
    ): IntArray? {
        if (!isNativeLibraryLoaded) return null
        return try {
            nativeInpaintAndSampleColors(bitmap, maskBytes, boxRects, dilateRadius, iterations)
        } catch (t: Throwable) {
            Log.w(TAG, "OpenCL JNI inpaint failed, falling back to OpenCV", t)
            null
        }
    }

    private external fun nativeCheckOpenCl(): Boolean
    private external fun nativeGetOpenClDeviceInfo(): String
    private external fun nativeInpaintAndSampleColors(
        bitmap: Bitmap,
        maskArray: ByteArray,
        boxRects: IntArray,
        dilateRadius: Int,
        iterations: Int
    ): IntArray?
}
