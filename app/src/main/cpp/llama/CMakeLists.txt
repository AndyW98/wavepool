# llama.cpp has its own ggml version and builds separately from the other engines.
include(ExternalProject)

set(LLAMA_PREFIX ${CMAKE_CURRENT_BINARY_DIR}/llama.cpp)
set(LLAMA_SOURCE ${LLAMA_PREFIX}/src/llama_cpp)
set(LLAMA_BUILD ${LLAMA_PREFIX}/build)
set(LLAMA_LIBRARIES
    ${LLAMA_BUILD}/common/libllama-common.a
    ${LLAMA_BUILD}/common/libllama-common-base.a
    ${LLAMA_BUILD}/vendor/cpp-httplib/libcpp-httplib.a
    ${LLAMA_BUILD}/src/libllama.a
    ${LLAMA_BUILD}/ggml/src/libggml.a
    ${LLAMA_BUILD}/ggml/src/libggml-cpu.a
    ${LLAMA_BUILD}/ggml/src/libggml-base.a
)

set(LLAMA_ABI_ARGS)
if(ANDROID_ABI STREQUAL "armeabi-v7a")
    # The optional llamafile kernels use FP16 NEON instructions outside the armv7 baseline.
    list(APPEND LLAMA_ABI_ARGS -DGGML_LLAMAFILE=OFF)
endif()

set(LLAMA_CMAKE_ARGS
    -DCMAKE_TOOLCHAIN_FILE=${CMAKE_TOOLCHAIN_FILE}
    -DANDROID_ABI=${ANDROID_ABI}
    -DANDROID_PLATFORM=${ANDROID_PLATFORM}
    -DANDROID_STL=${ANDROID_STL}
    -DANDROID_NDK=${ANDROID_NDK}
    -DCMAKE_MAKE_PROGRAM=${CMAKE_MAKE_PROGRAM}
    -DCMAKE_BUILD_TYPE=Release
    -DCMAKE_POSITION_INDEPENDENT_CODE=ON
    -DCMAKE_C_VISIBILITY_PRESET=hidden
    -DCMAKE_CXX_VISIBILITY_PRESET=hidden
    -DCMAKE_VISIBILITY_INLINES_HIDDEN=ON
    -DBUILD_SHARED_LIBS=OFF
    -DLLAMA_BUILD_COMMON=ON
    -DLLAMA_BUILD_TESTS=OFF
    -DLLAMA_BUILD_TOOLS=OFF
    -DLLAMA_BUILD_EXAMPLES=OFF
    -DLLAMA_BUILD_SERVER=OFF
    -DLLAMA_BUILD_APP=OFF
    -DLLAMA_BUILD_UI=OFF
    -DLLAMA_BUILD_MTMD=OFF
    -DLLAMA_OPENSSL=OFF
    -DLLAMA_SUBPROCESS=OFF
    -DLLAMA_ALL_WARNINGS=OFF
    -DGGML_STATIC=ON
    -DGGML_BACKEND_DL=OFF
    -DGGML_OPENMP=OFF
    -DGGML_NATIVE=OFF
    -DGGML_CCACHE=OFF
    -DGGML_AVX=OFF
    -DGGML_AVX2=OFF
    -DGGML_BMI2=OFF
    -DGGML_FMA=OFF
    -DGGML_F16C=OFF
    ${LLAMA_ABI_ARGS}
)

ExternalProject_Add(llama_cpp
    GIT_REPOSITORY https://github.com/ggml-org/llama.cpp.git
    GIT_TAG bdda03620c7355b4779afa8f78cb86129e9bf408
    PREFIX ${LLAMA_PREFIX}
    BINARY_DIR ${LLAMA_BUILD}
    CMAKE_ARGS ${LLAMA_CMAKE_ARGS}
    BUILD_COMMAND ${CMAKE_COMMAND} --build <BINARY_DIR> --target llama-common
    INSTALL_COMMAND ""
    BUILD_BYPRODUCTS ${LLAMA_LIBRARIES}
)

# add_llama_library(<target> <sub-build> <static libraries>...)
function(add_llama_library TARGET SUB_BUILD)
    add_library(${TARGET} SHARED llama_engine_jni.cpp)
    add_dependencies(${TARGET} ${SUB_BUILD})
    target_include_directories(${TARGET} PRIVATE
        ${LLAMA_SOURCE}/include ${LLAMA_SOURCE}/common ${LLAMA_SOURCE}/ggml/include
        ${LLAMA_SOURCE}/vendor ${STILLWATER_CPP_DIR}/jni
    )
    target_link_libraries(${TARGET} PRIVATE ${ARGN} log)
    target_compile_options(${TARGET} PRIVATE -fvisibility=hidden)
    target_link_options(${TARGET} PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
endfunction()

add_llama_library(stillwater_llama llama_cpp ${LLAMA_LIBRARIES})

# ggml applies GGML_CPU_ARM_ARCH to its ggml-cpu target only, so a faster build compiles just that
# library again and links it with the baseline build's other libraries.
set(LLAMA_ARM_BUILDS)
if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(LLAMA_ARM_BUILDS dotprod i8mm)
endif()
foreach(ARM_BUILD IN LISTS LLAMA_ARM_BUILDS)
    set(ARM_BUILD_DIR ${LLAMA_PREFIX}/build-${ARM_BUILD})
    set(ARM_CPU_LIBRARY ${ARM_BUILD_DIR}/ggml/src/libggml-cpu.a)
    ExternalProject_Add(llama_cpp_${ARM_BUILD}
        DEPENDS llama_cpp
        DOWNLOAD_COMMAND ""
        UPDATE_COMMAND ""
        PREFIX ${LLAMA_PREFIX}-${ARM_BUILD}
        SOURCE_DIR ${LLAMA_SOURCE}
        BINARY_DIR ${ARM_BUILD_DIR}
        CMAKE_ARGS ${LLAMA_CMAKE_ARGS} -DGGML_CPU_ARM_ARCH=${STILLWATER_ARM_ARCH_${ARM_BUILD}}
        BUILD_COMMAND ${CMAKE_COMMAND} --build <BINARY_DIR> --target ggml-cpu
        INSTALL_COMMAND ""
        BUILD_BYPRODUCTS ${ARM_CPU_LIBRARY}
    )
    set(ARM_LIBRARIES ${LLAMA_LIBRARIES})
    list(TRANSFORM ARM_LIBRARIES REPLACE "^.*/libggml-cpu\\.a$" "${ARM_CPU_LIBRARY}")
    add_llama_library(stillwater_llama_${ARM_BUILD} llama_cpp_${ARM_BUILD} ${ARM_LIBRARIES})
endforeach()
