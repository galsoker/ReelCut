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

find_package(JNI REQUIRED)
add_library(whisper_jni SHARED ../whisper_jni.cpp)
target_include_directories(whisper_jni PRIVATE ${JNI_INCLUDE_DIRS})
target_link_libraries(whisper_jni PRIVATE whisper)
