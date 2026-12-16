cmake_minimum_required(VERSION 3.22.1)
project("offlinelens_opencl" LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Optional OpenCV Android SDK native C++ UMat/OpenCL acceleration if OPENCV_ANDROID_SDK is passed
if(DEFINED ENV{OPENCV_ANDROID_SDK})
    set(OpenCV_DIR "$ENV{OPENCV_ANDROID_SDK}/sdk/native/jni")
    find_package(OpenCV QUIET)
endif()

add_library(
    offlinelens_opencl
    SHARED
    inpaint_opencl.cpp
)

if(OpenCV_FOUND)
    target_compile_definitions(offlinelens_opencl PRIVATE HAVE_OPENCV_SDK=1)
    target_include_directories(offlinelens_opencl PRIVATE ${OpenCV_INCLUDE_DIRS})
    target_link_libraries(offlinelens_opencl PRIVATE ${OpenCV_LIBS})
endif()

target_link_libraries(
    offlinelens_opencl
    PRIVATE
    android
    jnigraphics
    log
    dl
)

target_link_options(
    offlinelens_opencl
    PRIVATE
    "-Wl,-z,max-page-size=16384"
)
