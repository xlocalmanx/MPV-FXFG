cmake_minimum_required(VERSION 3.20)
project(fxfg_android LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

get_filename_component(FXFG_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../../../Frayxel-Android" ABSOLUTE)

find_package(Vulkan REQUIRED)

add_library(fxfg-android SHARED
    fxfg_jni.cpp
    "${FXFG_ROOT}/src/vk.cpp")

target_include_directories(fxfg-android PRIVATE
    "${FXFG_ROOT}/include"
    "${FXFG_ROOT}/generated")

target_compile_definitions(fxfg-android PRIVATE FRAYXEL_BUILD FXVK_BUILD VK_USE_PLATFORM_ANDROID_KHR)
target_compile_options(fxfg-android PRIVATE -O2 -fvisibility=hidden -Wall -Wextra -Wno-unused-parameter)
target_link_libraries(fxfg-android PRIVATE Vulkan::Vulkan android log)
