cmake_minimum_required(VERSION 3.22.1)
project(xxmi_vk LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

if(ANDROID)
    if(NOT ANDROID_ABI STREQUAL "arm64-v8a")
        message(FATAL_ERROR "XXMI-Droid targets arm64-v8a only (got ANDROID_ABI=${ANDROID_ABI})")
    endif()

    include(FetchContent)
    FetchContent_Declare(
        shadowhook
        GIT_REPOSITORY https://github.com/bytedance/android-inline-hook.git
        GIT_TAG        v1.1.1
        GIT_SHALLOW    TRUE
    )
    # Root of android-inline-hook has no CMakeLists.txt, so MakeAvailable
    # fetches the sources without polluting our C++20 flags.
    FetchContent_MakeAvailable(shadowhook)

    set(SH_CPP_DIR "${shadowhook_SOURCE_DIR}/shadowhook/src/main/cpp")
    file(GLOB SH_SOURCES
        "${SH_CPP_DIR}/*.c"
        "${SH_CPP_DIR}/arch/arm64/*.c"
        "${SH_CPP_DIR}/common/*.c"
        "${SH_CPP_DIR}/third_party/*/*.c"
    )

    add_library(shadowhook STATIC ${SH_SOURCES})
    target_compile_features(shadowhook PRIVATE c_std_17)
    target_compile_options(shadowhook PRIVATE
        -Os
        -ffunction-sections
        -fdata-sections
        -fPIC
        -Wall
        -Wextra
    )
    target_include_directories(shadowhook
        PUBLIC
            "${SH_CPP_DIR}/include"
        PRIVATE
            "${SH_CPP_DIR}"
            "${SH_CPP_DIR}/arch/arm64"
            "${SH_CPP_DIR}/common"
            "${SH_CPP_DIR}/third_party/xdl"
            "${SH_CPP_DIR}/third_party/bsd"
            "${SH_CPP_DIR}/third_party/lss"
    )
    target_link_libraries(shadowhook PRIVATE log)

    add_library(xxmi_vk SHARED
        src/vk_hook_bootstrap.cpp
        src/xxmivk_runtime.cpp
        src/xxmi_converter.cpp
        src/ipc_server.cpp
        src/jni_bridge.cpp
    )
    target_include_directories(xxmi_vk PRIVATE
        "${CMAKE_CURRENT_SOURCE_DIR}/include"
        "${CMAKE_CURRENT_SOURCE_DIR}/third_party"
    )
    target_compile_options(xxmi_vk PRIVATE
        -O2
        -Wall
        -Wextra
        -Werror
    )
    # Android 15+ 16 KB page-size alignment requirement
    target_link_options(xxmi_vk PRIVATE
        -Wl,-z,max-page-size=16384
        -Wl,--gc-sections
    )
    target_link_libraries(xxmi_vk PRIVATE
        shadowhook
        dl
        log
    )

    add_library(shadowhook_nothing SHARED
        "${SH_CPP_DIR}/nothing/sh_nothing.c"
    )
    target_compile_options(shadowhook_nothing PRIVATE
        -Oz
        -fno-ident
        -fno-unwind-tables
        -fno-asynchronous-unwind-tables
    )
    target_link_options(shadowhook_nothing PRIVATE
        -Wl,-z,max-page-size=16384
        -Wl,--strip-all
        -Wl,--as-needed
        -Wl,--hash-style=sysv
        -Wl,--build-id=none
        -Wl,-nostdlib
        -nostartfiles
        -nodefaultlibs
    )

    add_library(xxmi_zygisk SHARED
        zygisk/xxmi_zygisk.cpp
    )
    target_include_directories(xxmi_zygisk PRIVATE
        "${CMAKE_CURRENT_SOURCE_DIR}/zygisk"
    )
    target_compile_options(xxmi_zygisk PRIVATE
        -O2
        -Wall
        -Wextra
        -Werror
    )
    target_link_options(xxmi_zygisk PRIVATE
        -Wl,-z,max-page-size=16384
        -Wl,--gc-sections
    )
    target_link_libraries(xxmi_zygisk PRIVATE
        dl
        log
    )

    add_library(ooz_kraken STATIC
        third_party/ooz/kraken.cpp
        third_party/ooz/bitknit.cpp
        third_party/ooz/lzna.cpp
    )
    target_include_directories(ooz_kraken PRIVATE
        "${CMAKE_CURRENT_SOURCE_DIR}/third_party/ooz"
    )
    target_compile_definitions(ooz_kraken PRIVATE OOZ_NO_MAIN)
    target_compile_options(ooz_kraken PRIVATE
        -O2
        -fPIC
        -Wno-unused-parameter
        -Wno-sign-compare
        -Wno-unused-variable
        -Wno-unused-function
    )

    add_library(xxmi_blk SHARED
        blk/src/xxmi_blk.cpp
        blk/src/jni_blk_bridge.cpp
    )
    target_include_directories(xxmi_blk PRIVATE
        "${CMAKE_CURRENT_SOURCE_DIR}/blk/include"
    )
    target_compile_options(xxmi_blk PRIVATE
        -O2
        -Wall
        -Wextra
        -Werror
    )
    target_link_options(xxmi_blk PRIVATE
        -Wl,-z,max-page-size=16384
        -Wl,--gc-sections
    )
    target_link_libraries(xxmi_blk PRIVATE
        ooz_kraken
        log
    )
else()
    add_executable(test_xxmivk_reader
        tests/test_xxmivk_reader.cpp
    )
    target_include_directories(test_xxmivk_reader PRIVATE
        "${CMAKE_CURRENT_SOURCE_DIR}/include"
    )
    target_compile_options(test_xxmivk_reader PRIVATE
        -Wall
        -Wextra
        -Werror
    )

    add_library(ooz_kraken_host STATIC
        third_party/ooz/kraken.cpp
        third_party/ooz/bitknit.cpp
        third_party/ooz/lzna.cpp
    )
    target_include_directories(ooz_kraken_host PRIVATE
        "${CMAKE_CURRENT_SOURCE_DIR}/third_party/ooz"
    )
    target_compile_definitions(ooz_kraken_host PRIVATE OOZ_NO_MAIN)
    target_compile_options(ooz_kraken_host PRIVATE
        -O2
        -Wno-unused-parameter
        -Wno-sign-compare
        -Wno-unused-variable
        -Wno-unused-function
    )

    add_executable(test_xxmi_blk
        tests/test_xxmi_blk.cpp
        blk/src/xxmi_blk.cpp
    )
    target_include_directories(test_xxmi_blk PRIVATE
        "${CMAKE_CURRENT_SOURCE_DIR}/blk/include"
    )
    target_compile_options(test_xxmi_blk PRIVATE
        -Wall
        -Wextra
        -Werror
    )
    target_link_libraries(test_xxmi_blk PRIVATE
        ooz_kraken_host
    )
endif()

