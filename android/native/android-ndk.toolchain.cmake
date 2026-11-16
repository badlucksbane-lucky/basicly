# android-ndk.toolchain.cmake -- basicly's native library for the APK (arm64-v8a), cross-built from the Pi.
# Used by basicly/android/build.sh. Differs from aurora-os's Termux recipe (llama-vulkan) on purpose:
# an APK must link against the NDK sysroot, never Termux's libraries.
#
#  * Compiler = the shared distcc shim (~/.cache/aurora-shims/clang: `exec distcc clang`), ccache as the
#    launcher. distcc preprocesses on the Pi with native/front/clang (official LLVM 21.1.8 + NDK sysroot
#    headers) and ships the result to a worker's Termux clang 21.1.8, which compiles it.
#  * `-target aarch64-linux-android<API>` single-dash ON PURPOSE (distcc only recognises that form; see
#    cluster-build.sh). It lives in the *_FLAGS_INIT, so never pass -DCMAKE_C_FLAGS (it would replace them).
#  * Linking runs on the Pi with the NDK's own clang++ (r29, linux-aarch64 prebuilt): it knows the NDK's
#    crt objects, compiler-rt builtins, libunwind and libc++_static. libc++ is linked STATICALLY, so the
#    .so needs nothing outside the platform (libc, libm, libdl, liblog, libandroid).
set(CMAKE_SYSTEM_NAME Linux)
set(CMAKE_SYSTEM_PROCESSOR aarch64)
set(CMAKE_CROSSCOMPILING TRUE)

if(NOT BASICLY_API)
  set(BASICLY_API 33)
endif()
# the NDK's linux-aarch64 prebuilt: BASICLY_NDK (build.sh exports it from basicly/local.env), else the default
if(DEFINED ENV{BASICLY_NDK} AND NOT "$ENV{BASICLY_NDK}" STREQUAL "")
  set(_NDK "$ENV{BASICLY_NDK}")
else()
  set(_NDK "$ENV{HOME}/toolchains/android-ndk/toolchains/llvm/prebuilt/linux-aarch64")
endif()
set(_SYSROOT "${_NDK}/sysroot")
set(_SHIMS "$ENV{HOME}/.cache/aurora-shims")

set(CMAKE_C_COMPILER   "${_SHIMS}/clang")
set(CMAKE_CXX_COMPILER "${_SHIMS}/clang++")
set(CMAKE_C_COMPILER_LAUNCHER   ccache)
set(CMAKE_CXX_COMPILER_LAUNCHER ccache)
set(CMAKE_C_COMPILER_ID Clang)
set(CMAKE_CXX_COMPILER_ID Clang)
set(CMAKE_AR     "${_NDK}/bin/llvm-ar"     CACHE FILEPATH "" FORCE)
set(CMAKE_RANLIB "${_NDK}/bin/llvm-ranlib" CACHE FILEPATH "" FORCE)
set(CMAKE_STRIP  "${_NDK}/bin/llvm-strip"  CACHE FILEPATH "" FORCE)
# compiler checks must not LINK (the link rule below is the NDK's, not the shim's)
set(CMAKE_TRY_COMPILE_TARGET_TYPE STATIC_LIBRARY)

# The NDK's own default flags (android.toolchain.cmake), minus -no-canonical-prefixes (irrelevant here).
set(_CF "-target aarch64-linux-android${BASICLY_API} --sysroot=${_SYSROOT} -DANDROID -fPIC")
set(_CF "${_CF} -fdata-sections -ffunction-sections -funwind-tables -fstack-protector-strong")
set(_CF "${_CF} -D_FORTIFY_SOURCE=2 -Wformat -Werror=format-security")
set(CMAKE_C_FLAGS_INIT   "${_CF}")
set(CMAKE_CXX_FLAGS_INIT "${_CF}")

set(_LNK "-Wl,--build-id=sha1 -Wl,--no-undefined -Wl,-z,relro -Wl,-z,now -Wl,-z,noexecstack")
set(_LNK "${_LNK} -Wl,-z,max-page-size=16384 -Wl,--gc-sections -Wl,--exclude-libs,ALL -static-libstdc++")
set(CMAKE_SHARED_LINKER_FLAGS_INIT "${_LNK}")
set(CMAKE_MODULE_LINKER_FLAGS_INIT "${_LNK}")
set(CMAKE_EXE_LINKER_FLAGS_INIT    "${_LNK}")

set(_LD "${_NDK}/bin/clang++")
foreach(_L C CXX)
  set(CMAKE_${_L}_CREATE_SHARED_LIBRARY
      "${_LD} <CMAKE_SHARED_LIBRARY_${_L}_FLAGS> <LANGUAGE_COMPILE_FLAGS> <LINK_FLAGS> <CMAKE_SHARED_LIBRARY_CREATE_${_L}_FLAGS> <SONAME_FLAG><TARGET_SONAME> -o <TARGET> <OBJECTS> <LINK_LIBRARIES>")
  set(CMAKE_${_L}_CREATE_SHARED_MODULE "${CMAKE_${_L}_CREATE_SHARED_LIBRARY}")
  set(CMAKE_${_L}_LINK_EXECUTABLE
      "${_LD} <FLAGS> <CMAKE_${_L}_LINK_FLAGS> <LINK_FLAGS> <OBJECTS> -o <TARGET> <LINK_LIBRARIES>")
endforeach()

# Bionic has pthreads in libc; FindThreads' compile-only probes would otherwise invent a -lpthreads.
set(CMAKE_HAVE_LIBC_PTHREAD TRUE CACHE BOOL "pthread is in bionic's libc" FORCE)
set(CMAKE_THREAD_LIBS_INIT "" CACHE STRING "no extra thread library on Android" FORCE)
set(CMAKE_USE_PTHREADS_INIT 1 CACHE BOOL "" FORCE)
set(THREADS_PREFER_PTHREAD_FLAG OFF CACHE BOOL "" FORCE)

set(CMAKE_FIND_ROOT_PATH "${_SYSROOT}")
set(CMAKE_FIND_ROOT_PATH_MODE_PROGRAM NEVER)
set(CMAKE_FIND_ROOT_PATH_MODE_LIBRARY ONLY)
set(CMAKE_FIND_ROOT_PATH_MODE_INCLUDE ONLY)
set(CMAKE_FIND_ROOT_PATH_MODE_PACKAGE ONLY)
