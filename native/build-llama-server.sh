#!/usr/bin/env bash
# Rebuilds app/src/main/jniLibs/arm64-v8a/libllamaserver.so (llama.cpp's llama-server, CPU, arm64, static).
# Requires: Android NDK r27, CMake 3.22+, Ninja.  Built from llama.cpp commit ca717f3 (see native/LLAMA_CPP_COMMIT).
set -euo pipefail
NDK=${NDK:-/opt/android-sdk/ndk/27.2.12479018}
SRC=${1:-llama.cpp}
[ -d "$SRC" ] || git clone https://github.com/ggml-org/llama.cpp "$SRC"
git -C "$SRC" checkout "$(cat "$(dirname "$0")/LLAMA_CPP_COMMIT")" 2>/dev/null || true
cmake -B "$SRC/build-android" -S "$SRC" -G Ninja \
  -DCMAKE_TOOLCHAIN_FILE=$NDK/build/cmake/android.toolchain.cmake -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-28 -DANDROID_STL=c++_static \
  -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF -DGGML_NATIVE=OFF -DGGML_OPENMP=OFF -DGGML_LLAMAFILE=OFF \
  -DLLAMA_OPENSSL=OFF -DLLAMA_CURL=OFF -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF -DLLAMA_BUILD_TOOLS=ON -DLLAMA_BUILD_SERVER=ON \
  -DLLAMA_BUILD_APP=OFF -DLLAMA_BUILD_UI=OFF -DLLAMA_USE_PREBUILT_UI=OFF -DLLAMA_BUILD_IS_DEV=OFF \
  -DCMAKE_C_FLAGS="-march=armv8.2-a+dotprod" -DCMAKE_CXX_FLAGS="-march=armv8.2-a+dotprod"
cmake --build "$SRC/build-android" --target llama-server -j"$(nproc)"
$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip -o "$(dirname "$0")/../app/src/main/jniLibs/arm64-v8a/libllamaserver.so" "$SRC/build-android/bin/llama-server"

# Compatible build for phones without the dot-product extension (older ARMv8.0 CPUs):
#   same cmake command with -march=armv8-a, output app/src/main/jniLibs/arm64-v8a/libllamaserver_base.so
# Vulkan (GPU) build -> libllamaserver_vk.so: add -DGGML_VULKAN=ON -DGGML_VULKAN_SHADERC_SOURCE_DIR=<shaderc checkout after utils/git-sync-deps>
#   -DVulkan_GLSLC_EXECUTABLE=$NDK/shader-tools/linux-x86_64/glslc -DVulkan_INCLUDE_DIR=<Vulkan-Headers>/include
#   -DVulkan_LIBRARY=$NDK/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/lib/aarch64-linux-android/28/libvulkan.so
# native/SUPPORTED_FLAGS.txt is generated from common/arg.cpp of the same commit; a unit test checks the app's server arguments against it.

# Picture AI binary -> libsd.so: stable-diffusion.cpp (commit in native/SD_CPP_COMMIT), target sd-cli, cmake flags:
#   -DSD_OPENSSL=OFF -DSD_WEBP=OFF -DSD_WEBM=OFF -DSD_BUILD_EXAMPLES=ON -DGGML_OPENMP=OFF + the same Android/NDK flags and -march=armv8.2-a+dotprod
# native/SD_SUPPORTED_FLAGS.txt lists the options of that version; a unit test checks the app's arguments against it.
