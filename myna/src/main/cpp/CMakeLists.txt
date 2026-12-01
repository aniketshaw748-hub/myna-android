# SPDX-License-Identifier: GPL-3.0-only
cmake_minimum_required(VERSION 3.22)
project(voicebubble C CXX)

# The speech engine (transcribe.cpp, same one Handy uses), CPU only.
set(TRANSCRIBE_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(TRANSCRIBE_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(TRANSCRIBE_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(TRANSCRIBE_INSTALL OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
if(ANDROID_ABI STREQUAL "arm64-v8a")
    # Tuned for the phone's Cortex-A76/A55 cores (dot-product + fp16 instructions).
    set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "" FORCE)
else()
    # x86_64 is only built for the Android emulator: plain instructions that every emulator CPU has.
    set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
endif()

set(TRANSCRIBE_DIR ${CMAKE_CURRENT_SOURCE_DIR}/../../../../../transcribe.cpp)
# Upstream's src/CMakeLists.txt finds its public header via CMAKE_SOURCE_DIR, which is this
# project when it is embedded; add the header folder for every target instead of patching it.
include_directories(${TRANSCRIBE_DIR}/include)
add_subdirectory(${TRANSCRIBE_DIR} transcribe-build)

add_library(voicebubble SHARED engine_jni.cpp)
target_link_libraries(voicebubble PRIVATE transcribe log)
target_link_options(voicebubble PRIVATE -Wl,--gc-sections -s)
