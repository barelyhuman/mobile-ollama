cmake_minimum_required(VERSION 3.22)
project(kamal_engine LANGUAGES C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# llama.cpp, pinned as a git submodule. Only the libraries are built, none of its tools, tests or servers.
set(LLAMA_SRC ${CMAKE_CURRENT_LIST_DIR}/../../../third_party/llama.cpp)
set(LLAMA_BUILD_COMMON   ON  CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS    OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS    OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER   OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP      OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL        OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP          OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE       OFF CACHE BOOL "" FORCE)
if(ANDROID)
    # GPU: llama.cpp's OpenCL backend, built for Qualcomm Adreno (the Snapdragon in most Android phones). It is loaded at run
    # time like the CPU variants, so on a phone without a usable OpenCL driver only that one backend fails to load and the
    # CPU path carries on. Building it needs the OpenCL headers and a libOpenCL.so to link against; that library is only a
    # stub for the linker: the app must NOT ship it, because at run time the phone's own driver has to be the one loaded
    # (see packaging excludes in app/build.gradle.kts and <uses-native-library> in the manifest).
    include(FetchContent)
    set(OPENCL_KHRONOS_TAG v2025.07.22)
    FetchContent_Declare(opencl_headers GIT_REPOSITORY https://github.com/KhronosGroup/OpenCL-Headers.git GIT_TAG ${OPENCL_KHRONOS_TAG} GIT_SHALLOW ON)
    FetchContent_Declare(opencl_icd_loader GIT_REPOSITORY https://github.com/KhronosGroup/OpenCL-ICD-Loader.git GIT_TAG ${OPENCL_KHRONOS_TAG} GIT_SHALLOW ON)
    FetchContent_GetProperties(opencl_headers)
    if(NOT opencl_headers_POPULATED)
        FetchContent_Populate(opencl_headers)
    endif()
    FetchContent_GetProperties(opencl_icd_loader)
    if(NOT opencl_icd_loader_POPULATED)
        FetchContent_Populate(opencl_icd_loader)
    endif()
    set(KAMAL_ICD_BUILD ${CMAKE_BINARY_DIR}/opencl-icd-stub)
    if(NOT EXISTS ${KAMAL_ICD_BUILD}/libOpenCL.so)
        execute_process(COMMAND ${CMAKE_COMMAND} -S ${opencl_icd_loader_SOURCE_DIR} -B ${KAMAL_ICD_BUILD}
                -G ${CMAKE_GENERATOR} -DCMAKE_MAKE_PROGRAM=${CMAKE_MAKE_PROGRAM}
                -DCMAKE_TOOLCHAIN_FILE=${CMAKE_TOOLCHAIN_FILE} -DANDROID_ABI=${ANDROID_ABI} -DANDROID_PLATFORM=${ANDROID_PLATFORM}
                -DANDROID_STL=c++_shared -DCMAKE_BUILD_TYPE=Release
                -DOPENCL_ICD_LOADER_HEADERS_DIR=${opencl_headers_SOURCE_DIR} -DBUILD_TESTING=OFF
                RESULT_VARIABLE icd_configure_rc)
        if(NOT icd_configure_rc EQUAL 0)
            message(FATAL_ERROR "Could not configure the OpenCL stub library")
        endif()
        execute_process(COMMAND ${CMAKE_COMMAND} --build ${KAMAL_ICD_BUILD} RESULT_VARIABLE icd_build_rc)
        if(NOT icd_build_rc EQUAL 0)
            message(FATAL_ERROR "Could not build the OpenCL stub library")
        endif()
    endif()
    set(OpenCL_INCLUDE_DIR ${opencl_headers_SOURCE_DIR} CACHE PATH "" FORCE)
    set(OpenCL_LIBRARY ${KAMAL_ICD_BUILD}/libOpenCL.so CACHE FILEPATH "" FORCE)
    set(GGML_OPENCL                       ON  CACHE BOOL "" FORCE)
    set(GGML_OPENCL_EMBED_KERNELS         ON  CACHE BOOL "" FORCE)
    set(GGML_OPENCL_USE_ADRENO_KERNELS    ON  CACHE BOOL "" FORCE)
    set(GGML_OPENCL_USE_ADRENO_BIN_KERNELS OFF CACHE BOOL "" FORCE)

    # One CPU backend library per feature level (dotprod, i8mm, ...), chosen at run time from what the phone supports.
    set(BUILD_SHARED_LIBS      ON  CACHE BOOL "" FORCE)
    set(GGML_NATIVE            OFF CACHE BOOL "" FORCE)
    set(GGML_BACKEND_DL        ON  CACHE BOOL "" FORCE)
    set(GGML_CPU_ALL_VARIANTS  ON  CACHE BOOL "" FORCE)
else()
    set(BUILD_SHARED_LIBS      OFF CACHE BOOL "" FORCE)
endif()
add_subdirectory(${LLAMA_SRC} build-llama)

add_library(kamal_core STATIC engine_core.cpp)
target_include_directories(kamal_core PUBLIC ${CMAKE_CURRENT_LIST_DIR} ${LLAMA_SRC}/common ${LLAMA_SRC}/include ${LLAMA_SRC}/ggml/include)
target_link_libraries(kamal_core PUBLIC llama llama-common)

if(ANDROID)
    add_library(kamal_engine SHARED jni.cpp)
    target_link_libraries(kamal_engine PRIVATE kamal_core log android)
else()
    add_executable(kamal_cli cli.cpp)
    target_link_libraries(kamal_cli PRIVATE kamal_core)
endif()
