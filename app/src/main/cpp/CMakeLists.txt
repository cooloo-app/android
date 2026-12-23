cmake_minimum_required(VERSION 3.22.1)
project(cooloo_noise C)

add_library(cooloo_noise SHARED
    monocypher.c
    noise_xx.c
    noise_jni.c
)

target_include_directories(cooloo_noise PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}
)

target_compile_options(cooloo_noise PRIVATE
    -std=c11
    -O2
    -Wall
    -Wextra
)

find_library(log-lib log)
if(log-lib)
    target_link_libraries(cooloo_noise ${log-lib})
endif()
