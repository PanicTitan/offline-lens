#include <jni.h>
#include <android/bitmap.h>
#include <android/log.h>
#include <dlfcn.h>

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <string>
#include <utility>
#include <vector>

#ifdef HAVE_OPENCV_SDK
#include <opencv2/core.hpp>
#include <opencv2/core/ocl.hpp>
#include <opencv2/imgproc.hpp>
#include <opencv2/photo.hpp>
#endif

#define LOG_TAG "OfflineLensOpenCL"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

// Minimal OpenCL C ABI definitions so we can dynamically dlopen vendor libOpenCL.so
// without requiring vendor SDK headers at compile time.
using cl_int = int32_t;
using cl_uint = uint32_t;
using cl_ulong = uint64_t;
using cl_bitfield = cl_ulong;
using cl_platform_id = void*;
using cl_device_id = void*;
using cl_context = void*;
using cl_command_queue = void*;
using cl_mem = void*;
using cl_program = void*;
using cl_kernel = void*;
using cl_device_type = cl_bitfield;
using cl_mem_flags = cl_bitfield;
using cl_device_info = cl_uint;

constexpr cl_int CL_SUCCESS = 0;
constexpr cl_device_type CL_DEVICE_TYPE_GPU = (1 << 2);
constexpr cl_device_type CL_DEVICE_TYPE_ALL = 0xFFFFFFFF;
constexpr cl_device_info CL_DEVICE_NAME = 0x102B;
constexpr cl_device_info CL_DEVICE_VENDOR = 0x102C;
constexpr cl_mem_flags CL_MEM_READ_WRITE = (1 << 0);
constexpr cl_mem_flags CL_MEM_READ_ONLY = (1 << 2);
constexpr cl_mem_flags CL_MEM_COPY_HOST_PTR = (1 << 5);

using clGetPlatformIDs_fn = cl_int (*)(cl_uint, cl_platform_id*, cl_uint*);
using clGetDeviceIDs_fn = cl_int (*)(cl_platform_id, cl_device_type, cl_uint, cl_device_id*, cl_uint*);
using clGetDeviceInfo_fn = cl_int (*)(cl_device_id, cl_device_info, size_t, void*, size_t*);
using clCreateContext_fn = cl_context (*)(const intptr_t*, cl_uint, const cl_device_id*, void*, void*, cl_int*);
using clCreateCommandQueue_fn = cl_command_queue (*)(cl_context, cl_device_id, cl_bitfield, cl_int*);
using clCreateBuffer_fn = cl_mem (*)(cl_context, cl_mem_flags, size_t, void*, cl_int*);
using clCreateProgramWithSource_fn = cl_program (*)(cl_context, cl_uint, const char**, const size_t*, cl_int*);
using clBuildProgram_fn = cl_int (*)(cl_program, cl_uint, const cl_device_id*, const char*, void*, void*);
using clCreateKernel_fn = cl_kernel (*)(cl_program, const char*, cl_int*);
using clSetKernelArg_fn = cl_int (*)(cl_kernel, cl_uint, size_t, const void*);
using clEnqueueNDRangeKernel_fn = cl_int (*)(cl_command_queue, cl_kernel, cl_uint, const size_t*, const size_t*, const size_t*, cl_uint, const void*, void*);
using clEnqueueReadBuffer_fn = cl_int (*)(cl_command_queue, cl_mem, cl_uint, size_t, size_t, void*, cl_uint, const void*, void*);
using clFinish_fn = cl_int (*)(cl_command_queue);
using clReleaseMemObject_fn = cl_int (*)(cl_mem);
using clReleaseKernel_fn = cl_int (*)(cl_kernel);
using clReleaseProgram_fn = cl_int (*)(cl_program);
using clReleaseCommandQueue_fn = cl_int (*)(cl_command_queue);
using clReleaseContext_fn = cl_int (*)(cl_context);

// GPU OpenCL kernel: 3x3 mask dilation followed by iterative harmonic diffusion inpainting
const char* kOpenClInpaintKernel = R"CLC(
__kernel void dilate_mask(
    __global const uchar* srcMask,
    __global uchar* dstMask,
    const int width,
    const int height,
    const int radius) {
    int x = get_global_id(0);
    int y = get_global_id(1);
    if (x >= width || y >= height) return;
    uchar maxVal = 0;
    for (int dy = -radius; dy <= radius; ++dy) {
        int ny = clamp(y + dy, 0, height - 1);
        for (int dx = -radius; dx <= radius; ++dx) {
            int nx = clamp(x + dx, 0, width - 1);
            uchar v = srcMask[ny * width + nx];
            if (v > maxVal) maxVal = v;
        }
    }
    dstMask[y * width + x] = maxVal;
}

__kernel void inpaint_diffuse_step(
    __global const uchar4* srcImg,
    __global uchar4* dstImg,
    __global const uchar* mask,
    const int width,
    const int height) {
    int x = get_global_id(0);
    int y = get_global_id(1);
    if (x >= width || y >= height) return;
    int idx = y * width + x;
    if (mask[idx] == 0) {
        dstImg[idx] = srcImg[idx];
        return;
    }
    float4 sum = (float4)(0.0f, 0.0f, 0.0f, 0.0f);
    float wSum = 0.0f;
    const int ox[8] = {-1, 1, 0, 0, -1, 1, -1, 1};
    const int oy[8] = {0, 0, -1, 1, -1, -1, 1, 1};
    const float ow[8] = {1.0f, 1.0f, 1.0f, 1.0f, 0.707f, 0.707f, 0.707f, 0.707f};
    for (int i = 0; i < 8; ++i) {
        int nx = clamp(x + ox[i], 0, width - 1);
        int ny = clamp(y + oy[i], 0, height - 1);
        int nIdx = ny * width + nx;
        float weight = (mask[nIdx] == 0) ? (ow[i] * 2.5f) : ow[i];
        uchar4 p = srcImg[nIdx];
        sum += (float4)((float)p.x, (float)p.y, (float)p.z, 255.0f) * weight;
        wSum += weight;
    }
    float4 avg = sum / fmax(wSum, 1.0f);
    dstImg[idx] = (uchar4)(
        (uchar)clamp(avg.x, 0.0f, 255.0f),
        (uchar)clamp(avg.y, 0.0f, 255.0f),
        (uchar)clamp(avg.z, 0.0f, 255.0f),
        (uchar)255
    );
}
)CLC";

struct OpenClRuntime {
    void* handle = nullptr;
    bool initialized = false;
    bool available = false;
    std::string deviceSummary = "Unavailable (CPU Fallback)";

    cl_platform_id platform = nullptr;
    cl_device_id device = nullptr;
    cl_context context = nullptr;
    cl_command_queue queue = nullptr;
    cl_program program = nullptr;
    cl_kernel dilateKernel = nullptr;
    cl_kernel diffuseKernel = nullptr;

    clGetPlatformIDs_fn clGetPlatformIDs = nullptr;
    clGetDeviceIDs_fn clGetDeviceIDs = nullptr;
    clGetDeviceInfo_fn clGetDeviceInfo = nullptr;
    clCreateContext_fn clCreateContext = nullptr;
    clCreateCommandQueue_fn clCreateCommandQueue = nullptr;
    clCreateBuffer_fn clCreateBuffer = nullptr;
    clCreateProgramWithSource_fn clCreateProgramWithSource = nullptr;
    clBuildProgram_fn clBuildProgram = nullptr;
    clCreateKernel_fn clCreateKernel = nullptr;
    clSetKernelArg_fn clSetKernelArg = nullptr;
    clEnqueueNDRangeKernel_fn clEnqueueNDRangeKernel = nullptr;
    clEnqueueReadBuffer_fn clEnqueueReadBuffer = nullptr;
    clFinish_fn clFinish = nullptr;
    clReleaseMemObject_fn clReleaseMemObject = nullptr;
    clReleaseKernel_fn clReleaseKernel = nullptr;
    clReleaseProgram_fn clReleaseProgram = nullptr;
    clReleaseCommandQueue_fn clReleaseCommandQueue = nullptr;
    clReleaseContext_fn clReleaseContext = nullptr;

    void initOnce() {
        if (initialized) return;
        initialized = true;

#ifdef HAVE_OPENCV_SDK
        if (cv::ocl::haveOpenCL()) {
            cv::ocl::setUseOpenCL(true);
            if (cv::ocl::useOpenCL()) {
                cv::ocl::Device dev = cv::ocl::Device::getDefault();
                available = true;
                deviceSummary = "OpenCV UMat OpenCL: " + dev.name() + " (" + dev.vendorName() + ")";
                LOGI("%s", deviceSummary.c_str());
                return;
            }
        }
#endif

        const char* candidates[] = {
            "libOpenCL.so",
            "/system/vendor/lib64/libOpenCL.so",
            "/vendor/lib64/libOpenCL.so",
            "/system/lib64/libOpenCL.so",
            "libOpenCL-pixel.so",
            "libGLES_mali.so",
            "/vendor/lib64/egl/libGLES_mali.so"
        };

        for (const char* path : candidates) {
            handle = dlopen(path, RTLD_NOW | RTLD_LOCAL);
            if (handle != nullptr) {
                LOGI("Loaded OpenCL driver: %s", path);
                break;
            }
        }
        if (!handle) {
            LOGW("No vendor OpenCL shared library available; using CPU fallback.");
            return;
        }

        clGetPlatformIDs = reinterpret_cast<clGetPlatformIDs_fn>(dlsym(handle, "clGetPlatformIDs"));
        clGetDeviceIDs = reinterpret_cast<clGetDeviceIDs_fn>(dlsym(handle, "clGetDeviceIDs"));
        clGetDeviceInfo = reinterpret_cast<clGetDeviceInfo_fn>(dlsym(handle, "clGetDeviceInfo"));
        clCreateContext = reinterpret_cast<clCreateContext_fn>(dlsym(handle, "clCreateContext"));
        clCreateCommandQueue = reinterpret_cast<clCreateCommandQueue_fn>(dlsym(handle, "clCreateCommandQueue"));
        clCreateBuffer = reinterpret_cast<clCreateBuffer_fn>(dlsym(handle, "clCreateBuffer"));
        clCreateProgramWithSource = reinterpret_cast<clCreateProgramWithSource_fn>(dlsym(handle, "clCreateProgramWithSource"));
        clBuildProgram = reinterpret_cast<clBuildProgram_fn>(dlsym(handle, "clBuildProgram"));
        clCreateKernel = reinterpret_cast<clCreateKernel_fn>(dlsym(handle, "clCreateKernel"));
        clSetKernelArg = reinterpret_cast<clSetKernelArg_fn>(dlsym(handle, "clSetKernelArg"));
        clEnqueueNDRangeKernel = reinterpret_cast<clEnqueueNDRangeKernel_fn>(dlsym(handle, "clEnqueueNDRangeKernel"));
        clEnqueueReadBuffer = reinterpret_cast<clEnqueueReadBuffer_fn>(dlsym(handle, "clEnqueueReadBuffer"));
        clFinish = reinterpret_cast<clFinish_fn>(dlsym(handle, "clFinish"));
        clReleaseMemObject = reinterpret_cast<clReleaseMemObject_fn>(dlsym(handle, "clReleaseMemObject"));
        clReleaseKernel = reinterpret_cast<clReleaseKernel_fn>(dlsym(handle, "clReleaseKernel"));
        clReleaseProgram = reinterpret_cast<clReleaseProgram_fn>(dlsym(handle, "clReleaseProgram"));
        clReleaseCommandQueue = reinterpret_cast<clReleaseCommandQueue_fn>(dlsym(handle, "clReleaseCommandQueue"));
        clReleaseContext = reinterpret_cast<clReleaseContext_fn>(dlsym(handle, "clReleaseContext"));

        if (!clGetPlatformIDs || !clGetDeviceIDs || !clCreateContext || !clCreateCommandQueue ||
            !clCreateBuffer || !clCreateProgramWithSource || !clBuildProgram || !clCreateKernel ||
            !clSetKernelArg || !clEnqueueNDRangeKernel || !clEnqueueReadBuffer || !clFinish) {
            LOGW("OpenCL driver missing required symbols; falling back to CPU.");
            return;
        }

        cl_uint numPlatforms = 0;
        if (clGetPlatformIDs(1, &platform, &numPlatforms) != CL_SUCCESS || numPlatforms == 0) {
            return;
        }
        cl_uint numDevices = 0;
        if (clGetDeviceIDs(platform, CL_DEVICE_TYPE_GPU, 1, &device, &numDevices) != CL_SUCCESS || numDevices == 0) {
            if (clGetDeviceIDs(platform, CL_DEVICE_TYPE_ALL, 1, &device, &numDevices) != CL_SUCCESS || numDevices == 0) {
                return;
            }
        }

        char devName[128] = {0};
        char devVendor[128] = {0};
        if (clGetDeviceInfo) {
            clGetDeviceInfo(device, CL_DEVICE_NAME, sizeof(devName) - 1, devName, nullptr);
            clGetDeviceInfo(device, CL_DEVICE_VENDOR, sizeof(devVendor) - 1, devVendor, nullptr);
        }

        cl_int err = CL_SUCCESS;
        context = clCreateContext(nullptr, 1, &device, nullptr, nullptr, &err);
        if (err != CL_SUCCESS || !context) return;

        queue = clCreateCommandQueue(context, device, 0, &err);
        if (err != CL_SUCCESS || !queue) return;

        const char* src = kOpenClInpaintKernel;
        size_t len = std::strlen(kOpenClInpaintKernel);
        program = clCreateProgramWithSource(context, 1, &src, &len, &err);
        if (err != CL_SUCCESS || !program) return;

        if (clBuildProgram(program, 1, &device, nullptr, nullptr, nullptr) != CL_SUCCESS) {
            LOGW("Failed to compile OpenCL inpaint kernel.");
            return;
        }

        dilateKernel = clCreateKernel(program, "dilate_mask", &err);
        diffuseKernel = clCreateKernel(program, "inpaint_diffuse_step", &err);
        if (!dilateKernel || !diffuseKernel) return;

        available = true;
        deviceSummary = std::string(devName) + " (" + std::string(devVendor) + ")";
        LOGI("OpenCL GPU pipeline initialized: %s", deviceSummary.c_str());
    }

    bool runGpuInpaint(uint32_t* rgbaPixels, const uint8_t* rawMask, int width, int height, int dilateRadius, int iterations) {
        if (!available || !context || !queue || !dilateKernel || !diffuseKernel) return false;

        const size_t pixelCount = static_cast<size_t>(width) * static_cast<size_t>(height);
        const size_t imgBytes = pixelCount * 4;
        const size_t maskBytes = pixelCount;
        cl_int err = CL_SUCCESS;

        cl_mem bufRawMask = clCreateBuffer(context, CL_MEM_READ_ONLY | CL_MEM_COPY_HOST_PTR, maskBytes, const_cast<uint8_t*>(rawMask), &err);
        cl_mem bufDilatedMask = clCreateBuffer(context, CL_MEM_READ_WRITE, maskBytes, nullptr, &err);
        cl_mem bufImgA = clCreateBuffer(context, CL_MEM_READ_WRITE | CL_MEM_COPY_HOST_PTR, imgBytes, rgbaPixels, &err);
        cl_mem bufImgB = clCreateBuffer(context, CL_MEM_READ_WRITE, imgBytes, nullptr, &err);

        if (!bufRawMask || !bufDilatedMask || !bufImgA || !bufImgB) {
            if (bufRawMask) clReleaseMemObject(bufRawMask);
            if (bufDilatedMask) clReleaseMemObject(bufDilatedMask);
            if (bufImgA) clReleaseMemObject(bufImgA);
            if (bufImgB) clReleaseMemObject(bufImgB);
            return false;
        }

        size_t globalSize[2] = {static_cast<size_t>(width), static_cast<size_t>(height)};

        // Step 1: Dilate binary mask on GPU
        clSetKernelArg(dilateKernel, 0, sizeof(cl_mem), &bufRawMask);
        clSetKernelArg(dilateKernel, 1, sizeof(cl_mem), &bufDilatedMask);
        clSetKernelArg(dilateKernel, 2, sizeof(int), &width);
        clSetKernelArg(dilateKernel, 3, sizeof(int), &height);
        clSetKernelArg(dilateKernel, 4, sizeof(int), &dilateRadius);
        clEnqueueNDRangeKernel(queue, dilateKernel, 2, nullptr, globalSize, nullptr, 0, nullptr, nullptr);

        // Step 2: Ping-pong harmonic diffusion inpainting on GPU
        cl_mem src = bufImgA;
        cl_mem dst = bufImgB;
        const int steps = std::clamp(iterations, 4, 32);
        for (int i = 0; i < steps; ++i) {
            clSetKernelArg(diffuseKernel, 0, sizeof(cl_mem), &src);
            clSetKernelArg(diffuseKernel, 1, sizeof(cl_mem), &dst);
            clSetKernelArg(diffuseKernel, 2, sizeof(cl_mem), &bufDilatedMask);
            clSetKernelArg(diffuseKernel, 3, sizeof(int), &width);
            clSetKernelArg(diffuseKernel, 4, sizeof(int), &height);
            clEnqueueNDRangeKernel(queue, diffuseKernel, 2, nullptr, globalSize, nullptr, 0, nullptr, nullptr);
            std::swap(src, dst);
        }

        clEnqueueReadBuffer(queue, src, 1 /* CL_TRUE */, 0, imgBytes, rgbaPixels, 0, nullptr, nullptr);
        clFinish(queue);

        clReleaseMemObject(bufRawMask);
        clReleaseMemObject(bufDilatedMask);
        clReleaseMemObject(bufImgA);
        clReleaseMemObject(bufImgB);
        return true;
    }
};

OpenClRuntime gOpenCl;

// Otsu threshold + foreground/background median RGB sampler for a single bounding box
void sampleColorsOtsu(
    const uint32_t* rgbaPixels,
    int width,
    int height,
    int left,
    int top,
    int right,
    int bottom,
    int32_t& outFgArgb,
    int32_t& outBgArgb,
    int32_t& outBgVariance) {
    left = std::clamp(left, 0, width - 1);
    top = std::clamp(top, 0, height - 1);
    right = std::clamp(right, left + 1, width);
    bottom = std::clamp(bottom, top + 1, height);

    int hist[256] = {0};
    int total = 0;

    // Sample perimeter ring for background median & variance
    std::vector<uint8_t> bgR, bgG, bgB;
    const int pad = 4;
    const int pLeft = std::max(0, left - pad);
    const int pTop = std::max(0, top - pad);
    const int pRight = std::min(width - 1, right + pad);
    const int pBottom = std::min(height - 1, bottom + pad);

    for (int x = pLeft; x <= pRight; x += 2) {
        uint32_t p1 = rgbaPixels[pTop * width + x];
        uint32_t p2 = rgbaPixels[pBottom * width + x];
        bgR.push_back(p1 & 0xFF); bgG.push_back((p1 >> 8) & 0xFF); bgB.push_back((p1 >> 16) & 0xFF);
        bgR.push_back(p2 & 0xFF); bgG.push_back((p2 >> 8) & 0xFF); bgB.push_back((p2 >> 16) & 0xFF);
    }
    for (int y = pTop; y <= pBottom; y += 2) {
        uint32_t p1 = rgbaPixels[y * width + pLeft];
        uint32_t p2 = rgbaPixels[y * width + pRight];
        bgR.push_back(p1 & 0xFF); bgG.push_back((p1 >> 8) & 0xFF); bgB.push_back((p1 >> 16) & 0xFF);
        bgR.push_back(p2 & 0xFF); bgG.push_back((p2 >> 8) & 0xFF); bgB.push_back((p2 >> 16) & 0xFF);
    }

    uint8_t medBgR = 240, medBgG = 240, medBgB = 240;
    double variance = 0.0;
    if (!bgR.empty()) {
        std::sort(bgR.begin(), bgR.end());
        std::sort(bgG.begin(), bgG.end());
        std::sort(bgB.begin(), bgB.end());
        size_t mid = bgR.size() / 2;
        medBgR = bgR[mid];
        medBgG = bgG[mid];
        medBgB = bgB[mid];
        for (size_t i = 0; i < bgR.size(); ++i) {
            double dr = static_cast<double>(bgR[i]) - medBgR;
            double dg = static_cast<double>(bgG[i]) - medBgG;
            double db = static_cast<double>(bgB[i]) - medBgB;
            variance += (dr * dr + dg * dg + db * db) / 3.0;
        }
        variance /= static_cast<double>(bgR.size());
    }

    // Build luminance histogram inside ROI for Otsu threshold
    for (int y = top; y < bottom; y += 2) {
        for (int x = left; x < right; x += 2) {
            uint32_t px = rgbaPixels[y * width + x];
            int r = px & 0xFF;
            int g = (px >> 8) & 0xFF;
            int b = (px >> 16) & 0xFF;
            int lum = (77 * r + 150 * g + 29 * b) >> 8;
            hist[lum]++;
            total++;
        }
    }

    int threshold = 128;
    if (total > 0) {
        double sumAll = 0.0;
        for (int i = 0; i < 256; ++i) sumAll += i * hist[i];
        double sumB = 0.0;
        int wB = 0;
        double maxBetween = -1.0;
        for (int t = 0; t < 256; ++t) {
            wB += hist[t];
            if (wB == 0) continue;
            int wF = total - wB;
            if (wF == 0) break;
            sumB += t * hist[t];
            double mB = sumB / wB;
            double mF = (sumAll - sumB) / wF;
            double between = static_cast<double>(wB) * static_cast<double>(wF) * (mB - mF) * (mB - mF);
            if (between > maxBetween) {
                maxBetween = between;
                threshold = t;
            }
        }
    }

    int bgLum = (77 * medBgR + 150 * medBgG + 29 * medBgB) >> 8;
    bool fgIsDark = bgLum >= threshold;

    std::vector<uint8_t> fgR, fgG, fgB;
    for (int y = top; y < bottom; y += 2) {
        for (int x = left; x < right; x += 2) {
            uint32_t px = rgbaPixels[y * width + x];
            int r = px & 0xFF;
            int g = (px >> 8) & 0xFF;
            int b = (px >> 16) & 0xFF;
            int lum = (77 * r + 150 * g + 29 * b) >> 8;
            bool isFg = fgIsDark ? (lum < threshold) : (lum >= threshold);
            if (isFg) {
                fgR.push_back(static_cast<uint8_t>(r));
                fgG.push_back(static_cast<uint8_t>(g));
                fgB.push_back(static_cast<uint8_t>(b));
            }
        }
    }

    uint8_t medFgR = fgIsDark ? 20 : 245;
    uint8_t medFgG = fgIsDark ? 20 : 245;
    uint8_t medFgB = fgIsDark ? 20 : 245;
    if (!fgR.empty()) {
        std::sort(fgR.begin(), fgR.end());
        std::sort(fgG.begin(), fgG.end());
        std::sort(fgB.begin(), fgB.end());
        size_t mid = fgR.size() / 2;
        medFgR = fgR[mid];
        medFgG = fgG[mid];
        medFgB = fgB[mid];
    }

    outFgArgb = static_cast<int32_t>((0xFFu << 24) | (static_cast<uint32_t>(medFgR) << 16) | (static_cast<uint32_t>(medFgG) << 8) | medFgB);
    outBgArgb = static_cast<int32_t>((0xFFu << 24) | (static_cast<uint32_t>(medBgR) << 16) | (static_cast<uint32_t>(medBgG) << 8) | medBgB);
    outBgVariance = static_cast<int32_t>(std::round(variance));
}

} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_io_github_panictitan_offlinelens_vision_inpaint_OpenClNativeBridge_nativeCheckOpenCl(JNIEnv*, jobject) {
    gOpenCl.initOnce();
    return gOpenCl.available ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_io_github_panictitan_offlinelens_vision_inpaint_OpenClNativeBridge_nativeGetOpenClDeviceInfo(JNIEnv* env, jobject) {
    gOpenCl.initOnce();
    return env->NewStringUTF(gOpenCl.deviceSummary.c_str());
}

JNIEXPORT jintArray JNICALL
Java_io_github_panictitan_offlinelens_vision_inpaint_OpenClNativeBridge_nativeInpaintAndSampleColors(
    JNIEnv* env,
    jobject,
    jobject bitmap,
    jbyteArray maskArray,
    jintArray boxRects,
    jint dilateRadius,
    jint iterations) {
    gOpenCl.initOnce();

    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
        return nullptr;
    }

    void* pixelPtr = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixelPtr) != ANDROID_BITMAP_RESULT_SUCCESS || !pixelPtr) {
        return nullptr;
    }

    auto* rgbaPixels = reinterpret_cast<uint32_t*>(pixelPtr);
    const int width = static_cast<int>(info.width);
    const int height = static_cast<int>(info.height);

    // Sample foreground & background colors for every bounding box BEFORE inpainting erases strokes
    jsize rectLen = boxRects ? env->GetArrayLength(boxRects) : 0;
    int boxCount = rectLen / 4;
    std::vector<jint> colorResults(static_cast<size_t>(boxCount) * 3, 0);
    if (boxCount > 0) {
        jint* rects = env->GetIntArrayElements(boxRects, nullptr);
        if (rects) {
            for (int i = 0; i < boxCount; ++i) {
                int32_t fg = 0, bg = 0, var = 0;
                sampleColorsOtsu(
                    rgbaPixels, width, height,
                    rects[i * 4], rects[i * 4 + 1], rects[i * 4 + 2], rects[i * 4 + 3],
                    fg, bg, var);
                colorResults[i * 3] = fg;
                colorResults[i * 3 + 1] = bg;
                colorResults[i * 3 + 2] = var;
            }
            env->ReleaseIntArrayElements(boxRects, rects, JNI_ABORT);
        }
    }

    bool gpuSuccess = false;
    if (maskArray) {
        jbyte* maskBytes = env->GetByteArrayElements(maskArray, nullptr);
        if (maskBytes) {
#ifdef HAVE_OPENCV_SDK
            if (cv::ocl::useOpenCL()) {
                cv::Mat rgbaMat(height, width, CV_8UC4, rgbaPixels);
                cv::Mat bgrMat;
                cv::cvtColor(rgbaMat, bgrMat, cv::COLOR_RGBA2BGR);
                cv::Mat maskMat(height, width, CV_8UC1, reinterpret_cast<uint8_t*>(maskBytes));

                cv::UMat uBgr, uMask, uDilated, uOut;
                bgrMat.copyTo(uBgr);
                maskMat.copyTo(uMask);

                int kSize = std::max(3, dilateRadius * 2 + 1);
                cv::Mat kernel = cv::getStructuringElement(cv::MORPH_ELLIPSE, cv::Size(kSize, kSize));
                cv::dilate(uMask, uDilated, kernel);
                cv::inpaint(uBgr, uDilated, uOut, 3.0, cv::INPAINT_TELEA);

                cv::Mat outBgr;
                uOut.copyTo(outBgr);
                cv::cvtColor(outBgr, rgbaMat, cv::COLOR_BGR2RGBA);
                gpuSuccess = true;
            }
#endif
            if (!gpuSuccess && gOpenCl.available) {
                gpuSuccess = gOpenCl.runGpuInpaint(
                    rgbaPixels,
                    reinterpret_cast<const uint8_t*>(maskBytes),
                    width,
                    height,
                    std::max(1, static_cast<int>(dilateRadius)),
                    static_cast<int>(iterations));
            }
            env->ReleaseByteArrayElements(maskArray, maskBytes, JNI_ABORT);
        }
    }

    AndroidBitmap_unlockPixels(env, bitmap);

    if (!gpuSuccess) {
        // Return null so Kotlin caller knows to invoke OpenCV 4.10.0 Telea CPU fallback
        return nullptr;
    }

    jintArray out = env->NewIntArray(static_cast<jsize>(colorResults.size()));
    if (out && !colorResults.empty()) {
        env->SetIntArrayRegion(out, 0, static_cast<jsize>(colorResults.size()), colorResults.data());
    }
    return out;
}

} // extern "C"
