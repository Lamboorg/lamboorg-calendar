cmake_minimum_required(VERSION 3.22.1)
project("lamboorg_llm")

# llama.cpp, pinned to a release tag so builds stay reproducible.
include(FetchContent)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
# Every phone from the last ~6 years has dot-product and fp16 instructions (Pixel 8a: Tensor G3).
set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "" FORCE)

FetchContent_Declare(
    llama
    GIT_REPOSITORY https://github.com/ggml-org/llama.cpp
    GIT_TAG        b7400
    GIT_SHALLOW    TRUE
)
FetchContent_MakeAvailable(llama)

add_library(lamboorg_llm SHARED llama_jni.cpp)
target_link_libraries(lamboorg_llm llama log)
target_link_options(lamboorg_llm PRIVATE "-Wl,-z,max-page-size=16384")
