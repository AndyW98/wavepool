# Build TTS.cpp and its fork of ggml in a private sub-build. Both revisions are pinned.
include(ExternalProject)
find_package(Git REQUIRED)

set(TTS_PREFIX ${CMAKE_CURRENT_BINARY_DIR}/tts.cpp)
set(TTS_SOURCE ${TTS_PREFIX}/src/tts_cpp)
set(TTS_BUILD ${TTS_PREFIX}/build)
set(TTS_LIBRARIES
    ${TTS_BUILD}/src/libtts.a
    ${TTS_BUILD}/ggml/src/libggml.a
    ${TTS_BUILD}/ggml/src/ggml-cpu/libggml-cpu.a
    ${TTS_BUILD}/ggml/src/libggml-base.a
)

# This ggml commit is the submodule recorded by TTS.cpp at the revision below.
set(TTS_GGML_SOURCE ${TTS_PREFIX}/ggml)
ExternalProject_Add(tts_ggml
    GIT_REPOSITORY https://github.com/mmwillet/ggml.git
    GIT_TAG 70ba16054447fb613d7c4fba76eeaf9ec0bfbeab
    PREFIX ${TTS_PREFIX}/ggml-download
    SOURCE_DIR ${TTS_GGML_SOURCE}
    CONFIGURE_COMMAND ""
    BUILD_COMMAND ""
    INSTALL_COMMAND ""
)

set(TTS_CMAKE_ARGS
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
    -DBUILD_SHARED_LIBS=OFF
    -DTTS_BUILD_EXAMPLES=OFF
    -DTTS_ALL_WARNINGS=OFF
    -DGGML_NATIVE=OFF
    -DGGML_OPENMP=OFF
    -DGGML_CCACHE=OFF
    -DGGML_AVX=OFF
    -DGGML_AVX2=OFF
    -DGGML_BMI2=OFF
    -DGGML_FMA=OFF
    -DGGML_F16C=OFF
)

ExternalProject_Add(tts_cpp
    GIT_REPOSITORY https://github.com/mmwillet/TTS.cpp.git
    GIT_TAG c04c77ab7575adf48c8af5a16e3bea179cba7dbb
    GIT_SUBMODULES ""
    DEPENDS tts_ggml
    PATCH_COMMAND ${CMAKE_COMMAND} -E copy_directory ${TTS_GGML_SOURCE} <SOURCE_DIR>/ggml
    COMMAND ${CMAKE_COMMAND} -E env GIT_CEILING_DIRECTORIES=${TTS_PREFIX}/src
        ${GIT_EXECUTABLE} apply ${CMAKE_CURRENT_SOURCE_DIR}/android-kokoro.patch
    PREFIX ${TTS_PREFIX}
    BINARY_DIR ${TTS_BUILD}
    UPDATE_COMMAND ""
    CONFIGURE_COMMAND ${CMAKE_COMMAND} -E env --unset=ESPEAK_INSTALL_DIR
        ${CMAKE_COMMAND} -G Ninja -S <SOURCE_DIR> -B <BINARY_DIR> ${TTS_CMAKE_ARGS}
    BUILD_COMMAND ${CMAKE_COMMAND} --build <BINARY_DIR> --target tts
    INSTALL_COMMAND ""
    BUILD_BYPRODUCTS ${TTS_LIBRARIES}
)

# add_kokoro_library(<target> <sub-build> <static libraries>...)
function(add_kokoro_library TARGET SUB_BUILD)
    add_library(${TARGET} SHARED kokoro_engine_jni.cpp)
    target_compile_features(${TARGET} PRIVATE cxx_std_20)
    add_dependencies(${TARGET} ${SUB_BUILD})
    target_include_directories(${TARGET} PRIVATE
        ${TTS_SOURCE}/include ${TTS_SOURCE}/src ${TTS_SOURCE}/ggml/include
        ${STILLWATER_CPP_DIR}/jni
    )
    target_link_libraries(${TARGET} PRIVATE ${ARGN} log)
    target_compile_options(${TARGET} PRIVATE -fvisibility=hidden)
    target_link_options(${TARGET} PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
endfunction()

add_kokoro_library(stillwater_kokoro tts_cpp ${TTS_LIBRARIES})

# As in ../llama, only ggml-cpu is compiled again. This old ggml has no GGML_CPU_ARM_ARCH option, so the
# flag goes in through CMAKE_<LANG>_FLAGS. There is no i8mm build: this ggml's mul_mat pairs rows for the
# i8mm kernels without checking that each thread's share is even, so it can write past the result.
if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(TTS_DOTPROD_BUILD ${TTS_PREFIX}/build-dotprod)
    set(TTS_DOTPROD_CPU ${TTS_DOTPROD_BUILD}/ggml/src/ggml-cpu/libggml-cpu.a)
    ExternalProject_Add(tts_cpp_dotprod
        DEPENDS tts_cpp
        DOWNLOAD_COMMAND ""
        UPDATE_COMMAND ""
        PREFIX ${TTS_PREFIX}-dotprod
        SOURCE_DIR ${TTS_SOURCE}
        BINARY_DIR ${TTS_DOTPROD_BUILD}
        CONFIGURE_COMMAND ${CMAKE_COMMAND} -E env --unset=ESPEAK_INSTALL_DIR
            ${CMAKE_COMMAND} -G Ninja -S <SOURCE_DIR> -B <BINARY_DIR> ${TTS_CMAKE_ARGS}
            -DCMAKE_C_FLAGS=-march=${STILLWATER_ARM_ARCH_dotprod}
            -DCMAKE_CXX_FLAGS=-march=${STILLWATER_ARM_ARCH_dotprod}
        BUILD_COMMAND ${CMAKE_COMMAND} --build <BINARY_DIR> --target ggml-cpu
        INSTALL_COMMAND ""
        BUILD_BYPRODUCTS ${TTS_DOTPROD_CPU}
    )
    set(TTS_DOTPROD_LIBRARIES ${TTS_LIBRARIES})
    list(TRANSFORM TTS_DOTPROD_LIBRARIES REPLACE "^.*/libggml-cpu\\.a$" "${TTS_DOTPROD_CPU}")
    add_kokoro_library(stillwater_kokoro_dotprod tts_cpp_dotprod ${TTS_DOTPROD_LIBRARIES})
endif()
