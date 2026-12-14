cmake_minimum_required(VERSION 3.22.1)
project(offlineai LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(LLAMA_SRC ${CMAKE_CURRENT_LIST_DIR}/../../../../third_party/llama.cpp)

# llama.cpp is built as shared libraries with every ARM CPU variant as its own module
# (armv8.0 up to armv9.2); at start-up ggml picks the best one this phone's CPU supports.
# On an S24 FE that is a variant with dot products and int8 matrix multiply.
set(BUILD_SHARED_LIBS ON)
if(ANDROID_ABI STREQUAL "x86_64")
    set(GGML_SYSTEM_ARCH "x86")  # emulator builds for the on-device tests only
else()
    set(GGML_SYSTEM_ARCH "ARM")
endif()
set(GGML_NATIVE OFF)
set(GGML_BACKEND_DL ON)
set(GGML_CPU_ALL_VARIANTS ON)
set(GGML_OPENMP OFF)        # ggml's own thread pool; nothing extra to package
set(GGML_CPU_KLEIDIAI OFF)  # helps Q4_0 models only, and would download at configure time
set(GGML_LLAMAFILE OFF)
# Phones working together: the RPC backend, as one more loadable module (libggml-rpc.so), used to
# put part of a model on another phone and to lend this one (see engine.cpp, pool/)
set(GGML_RPC ON)
set(LLAMA_BUILD_COMMON ON)
set(LLAMA_BUILD_TESTS OFF)
set(LLAMA_BUILD_EXAMPLES OFF)
set(LLAMA_BUILD_TOOLS OFF)
set(LLAMA_BUILD_SERVER OFF)
set(LLAMA_BUILD_APP OFF)
set(LLAMA_OPENSSL OFF)
set(LLAMA_SUBPROCESS OFF)
set(LLAMA_BUILD_UI OFF)
# pictures and sound: the multimodal library, without its command-line tools and without video
# (its video path runs ffmpeg as a separate program; the app extracts frames itself)
set(LLAMA_BUILD_MTMD ON)
set(MTMD_VIDEO OFF CACHE BOOL "" FORCE)

# Offline AI's own changes to llama.cpp (faster ARM kernels for the Bonsai formats)
execute_process(COMMAND sh ${CMAKE_CURRENT_LIST_DIR}/../../../../third_party/patches/apply.sh RESULT_VARIABLE OA_PATCH_RESULT)
if(NOT OA_PATCH_RESULT EQUAL 0)
    message(FATAL_ERROR "third_party/patches/apply.sh failed")
endif()

# stable-diffusion.cpp (pictures) shares llama.cpp's ggml, and its tensor names are longer than
# ggml's default limit of 64 characters: everything is compiled with the same longer limit, so
# all parts agree on the size of a tensor
add_compile_definitions(GGML_MAX_NAME=160)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

add_subdirectory(${LLAMA_SRC} llama-build)

set(SD_SRC ${CMAKE_CURRENT_LIST_DIR}/../../../../third_party/stable-diffusion.cpp)
set(SD_USE_UPSTREAM_GGML ON CACHE BOOL "" FORCE)
set(SD_GGML_SOURCE_DIR ${LLAMA_SRC}/ggml CACHE PATH "" FORCE)
set(SD_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(SD_BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(SD_WEBP OFF CACHE BOOL "" FORCE)
set(SD_WEBM OFF CACHE BOOL "" FORCE)
add_subdirectory(${SD_SRC} sd-build)

add_library(offlineai SHARED
        jni_bridge.cpp
        engine.cpp
        pictures.cpp
        ggml_extra.c)

target_include_directories(offlineai PRIVATE
        ${CMAKE_CURRENT_LIST_DIR}
        ${LLAMA_SRC}/include
        ${LLAMA_SRC}/common
        ${LLAMA_SRC}/ggml/include
        ${LLAMA_SRC}/src
        ${LLAMA_SRC}/tools/mtmd
        ${LLAMA_SRC}/vendor
        ${SD_SRC}/include
        ${LLAMA_SRC}/ggml/src)

target_link_libraries(offlineai
        llama
        llama-common
        mtmd
        stable-diffusion
        android
        log)

# bitnet.cpp (1.58-bit models): Microsoft's llama.cpp fork with its ternary kernels, as one more
# library loaded only when such a model is. The fork has the same names as the app's llama.cpp
# (llama_*, ggml_*), so it is built on its own as static libraries with every name hidden, and
# libbitnet_jni.so keeps its copy private. Its I2_S kernels want ARM dot products (armv8.2).
include(ExternalProject)
set(BN_SRC ${CMAKE_CURRENT_LIST_DIR}/../../../../third_party/bitnet)
set(BN_BUILD ${CMAKE_CURRENT_BINARY_DIR}/bitnet-build)
if(ANDROID_ABI STREQUAL "x86_64")
    set(BN_ARCH "-mavx2 -mfma -mf16c")
else()
    set(BN_ARCH "-march=armv8.2-a+dotprod+fp16")
endif()
set(BN_FLAGS "${BN_ARCH} -fvisibility=hidden -fvisibility-inlines-hidden")
ExternalProject_Add(bitnet_llama
        SOURCE_DIR ${BN_SRC}/3rdparty/llama.cpp
        BINARY_DIR ${BN_BUILD}
        CMAKE_ARGS
            -DCMAKE_TOOLCHAIN_FILE=${CMAKE_TOOLCHAIN_FILE}
            -DANDROID_ABI=${ANDROID_ABI}
            -DANDROID_PLATFORM=${ANDROID_PLATFORM}
            -DANDROID_STL=${ANDROID_STL}
            -DCMAKE_MAKE_PROGRAM=${CMAKE_MAKE_PROGRAM}
            -DCMAKE_BUILD_TYPE=Release
            -DCMAKE_C_COMPILER_LAUNCHER=${CMAKE_C_COMPILER_LAUNCHER}
            -DCMAKE_CXX_COMPILER_LAUNCHER=${CMAKE_CXX_COMPILER_LAUNCHER}
            -DCMAKE_C_FLAGS=${BN_FLAGS}
            -DCMAKE_CXX_FLAGS=${BN_FLAGS}
            -DCMAKE_POSITION_INDEPENDENT_CODE=ON
            -DBUILD_SHARED_LIBS=OFF
            -DGGML_NATIVE=OFF
            -DGGML_OPENMP=OFF
            -DGGML_BITNET_ARM_TL1=OFF
            -DGGML_BITNET_X86_TL2=OFF
            -DLLAMA_BUILD_TESTS=OFF
            -DLLAMA_BUILD_EXAMPLES=OFF
            -DLLAMA_BUILD_SERVER=OFF
        BUILD_COMMAND ${CMAKE_COMMAND} --build <BINARY_DIR> --target llama
        BUILD_ALWAYS ON
        INSTALL_COMMAND ""
        BUILD_BYPRODUCTS ${BN_BUILD}/src/libllama.a ${BN_BUILD}/ggml/src/libggml.a)

add_library(bitnet_jni SHARED bitnet/bitnet_engine.cpp bitnet/bitnet_jni.cpp)
add_dependencies(bitnet_jni bitnet_llama)
target_compile_options(bitnet_jni PRIVATE -fvisibility=hidden -fvisibility-inlines-hidden)
target_include_directories(bitnet_jni PRIVATE
        ${CMAKE_CURRENT_LIST_DIR}/bitnet
        ${BN_SRC}/3rdparty/llama.cpp/include
        ${BN_SRC}/3rdparty/llama.cpp/ggml/include)
target_link_libraries(bitnet_jni
        ${BN_BUILD}/src/libllama.a
        ${BN_BUILD}/ggml/src/libggml.a
        log)
target_link_options(bitnet_jni PRIVATE -Wl,--exclude-libs,ALL)

# MNN (Alibaba's engine) for models exported to MNN: built on its own as one static library with
# its LLM layer and the OpenCL backend (the graphics chip, found at run time), into libmnn_jni.so,
# loaded only when such a model is.
set(MNN_SRC ${CMAKE_CURRENT_LIST_DIR}/../../../../third_party/mnn)
set(MNN_BUILD ${CMAKE_CURRENT_BINARY_DIR}/mnn-build)
ExternalProject_Add(mnn_static
        SOURCE_DIR ${MNN_SRC}
        BINARY_DIR ${MNN_BUILD}
        CMAKE_ARGS
            -DCMAKE_TOOLCHAIN_FILE=${CMAKE_TOOLCHAIN_FILE}
            -DANDROID_ABI=${ANDROID_ABI}
            -DANDROID_PLATFORM=${ANDROID_PLATFORM}
            -DANDROID_STL=${ANDROID_STL}
            -DCMAKE_MAKE_PROGRAM=${CMAKE_MAKE_PROGRAM}
            -DCMAKE_BUILD_TYPE=Release
            -DCMAKE_C_COMPILER_LAUNCHER=${CMAKE_C_COMPILER_LAUNCHER}
            -DCMAKE_CXX_COMPILER_LAUNCHER=${CMAKE_CXX_COMPILER_LAUNCHER}
            -DCMAKE_C_FLAGS=-fvisibility=hidden
            -DCMAKE_CXX_FLAGS=-fvisibility=hidden
            -DCMAKE_POSITION_INDEPENDENT_CODE=ON
            -DMNN_BUILD_SHARED_LIBS=OFF
            -DMNN_SEP_BUILD=OFF
            -DMNN_BUILD_LLM=ON
            # its Android settings otherwise copy headers after building an object library (an error)
            -DMNN_BUILD_FOR_ANDROID_COMMAND=ON
            -DMNN_LLM_BUILD_DEMO=OFF
            -DLLM_SUPPORT_HTTP_RESOURCE=OFF
            -DMNN_LOW_MEMORY=ON
            -DMNN_CPU_WEIGHT_DEQUANT_GEMM=ON
            -DMNN_SUPPORT_TRANSFORMER_FUSE=ON
            -DMNN_ARM82=ON
            -DMNN_OPENCL=ON
            -DMNN_USE_LOGCAT=ON
            -DMNN_BUILD_TOOLS=OFF
            -DMNN_BUILD_DEMO=OFF
            -DMNN_BUILD_TEST=OFF
            -DMNN_BUILD_BENCHMARK=OFF
            -DMNN_BUILD_CONVERTER=OFF
        BUILD_COMMAND ${CMAKE_COMMAND} --build <BINARY_DIR> --target MNN
        BUILD_ALWAYS ON
        INSTALL_COMMAND ""
        BUILD_BYPRODUCTS ${MNN_BUILD}/libMNN.a)

add_library(mnn_jni SHARED mnn/mnn_engine.cpp mnn/mnn_jni.cpp)
add_dependencies(mnn_jni mnn_static)
target_compile_options(mnn_jni PRIVATE -fvisibility=hidden -fvisibility-inlines-hidden)
target_include_directories(mnn_jni PRIVATE
        ${CMAKE_CURRENT_LIST_DIR}/mnn
        ${MNN_SRC}/include
        ${MNN_SRC}/transformers/llm/engine/include)
# the whole library: MNN finds its backends and layers by registration, not by reference
target_link_libraries(mnn_jni -Wl,--whole-archive ${MNN_BUILD}/libMNN.a -Wl,--no-whole-archive log android dl)
target_link_options(mnn_jni PRIVATE -Wl,--exclude-libs,ALL)
