cmake_minimum_required(VERSION 3.22)
project(reelcut_whisper_desktop C CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# One static C runtime for whisper.cpp AND the JNI DLL (mixing /MT and /MD fails to link on Windows),
# so the DLL needs no Visual C++ redistributable on the user's PC.
set(CMAKE_MSVC_RUNTIME_LIBRARY "MultiThreaded$<$<CONFIG:Debug>:Debug>")

include(FetchContent)
set(WHISPER_CPP_VERSION "v1.7.6" CACHE STRING "whisper.cpp git tag")
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
# Built on the user's own machine, so optimize for this CPU (AVX2/NEON...). On macOS Apple Silicon, Metal is used too.
set(GGML_NATIVE ON CACHE BOOL "" FORCE)

FetchContent_Declare(whisper
    URL https://github.com/ggml-org/whisper.cpp/archive/refs/tags/${WHISPER_CPP_VERSION}.tar.gz)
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

find_package(JNI REQUIRED)
add_library(whisper_jni SHARED ../whisper_jni.cpp)
target_include_directories(whisper_jni PRIVATE ${JNI_INCLUDE_DIRS})
target_link_libraries(whisper_jni PRIVATE whisper rnnoise)
