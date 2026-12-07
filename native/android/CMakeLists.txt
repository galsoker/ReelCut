cmake_minimum_required(VERSION 3.22.1)
project(reelcut_native C CXX)

include(FetchContent)

# ---- whisper.cpp (MIT) is downloaded automatically at the first build ----
set(WHISPER_CPP_VERSION "v1.7.6" CACHE STRING "whisper.cpp git tag")

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)

if(ANDROID_ABI STREQUAL "arm64-v8a")
    # dotprod + fp16 make q8_0 models 2-3x faster. Supported by almost every phone since 2018
    # (Cortex-A55/A75 and newer). For very old phones (Cortex-A53/A73 only) remove these two lines.
    set(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} -march=armv8.2-a+dotprod+fp16")
    set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} -march=armv8.2-a+dotprod+fp16")
endif()

FetchContent_Declare(
    whisper
    URL https://github.com/ggml-org/whisper.cpp/archive/refs/tags/${WHISPER_CPP_VERSION}.tar.gz
)
FetchContent_MakeAvailable(whisper)


# ---- RNNoise (xiph, BSD-3) for speech noise suppression; v0.1.1 ships its trained model in the sources ----
FetchContent_Declare(rnnoise URL https://github.com/xiph/rnnoise/archive/refs/tags/v0.1.1.tar.gz)
FetchContent_GetProperties(rnnoise)
if(NOT rnnoise_POPULATED)
    FetchContent_Populate(rnnoise)
endif()
add_library(rnnoise STATIC
    ${rnnoise_SOURCE_DIR}/src/denoise.c ${rnnoise_SOURCE_DIR}/src/rnn.c ${rnnoise_SOURCE_DIR}/src/rnn_data.c
    ${rnnoise_SOURCE_DIR}/src/pitch.c ${rnnoise_SOURCE_DIR}/src/kiss_fft.c ${rnnoise_SOURCE_DIR}/src/celt_lpc.c)
target_include_directories(rnnoise PUBLIC ${rnnoise_SOURCE_DIR}/include PRIVATE ${rnnoise_SOURCE_DIR}/src)
if(NOT MSVC)
    target_link_libraries(rnnoise PRIVATE m)
endif()

add_library(whisper_jni SHARED ../whisper_jni.cpp)
target_link_libraries(whisper_jni PRIVATE whisper rnnoise android log)
# Google Play requires 16 KB page alignment for native libraries (Android 15+ devices).
target_link_options(whisper_jni PRIVATE "-Wl,-z,max-page-size=16384")
