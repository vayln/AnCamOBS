cmake_minimum_required(VERSION 3.16)
project(ancam-obs VERSION 1.0.0 LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

option(ENABLE_GUI "Enable Qt GUI support (obs-frontend-api)" OFF)
option(ENABLE_IMOBILEDEVICE "Enable iOS usbmuxd/libimobiledevice support" OFF)

# Paths to OBS Studio SDK / FFmpeg / libjpeg-turbo (override via -D... on command line)
set(OBS_INCLUDE_DIR "" CACHE PATH "Path to libobs include directory")
set(OBS_GEN_INCLUDE_DIR "" CACHE PATH "Path to generated obsconfig.h directory")
set(OBS_PTHREADS_INCLUDE_DIR "" CACHE PATH "Path to w32-pthreads include directory")
set(OBS_LIB_DIR "" CACHE PATH "Path to libobs library directory")
set(FFMPEG_INCLUDE_DIR "" CACHE PATH "Path to FFmpeg include directory")
set(FFMPEG_LIB_DIR "" CACHE PATH "Path to FFmpeg library directory")
set(TURBOJPEG_INCLUDE_DIR "" CACHE PATH "Path to libjpeg-turbo include directory")
set(TURBOJPEG_LIB_DIR "" CACHE PATH "Path to libjpeg-turbo library directory")
set(TURBOJPEG_LIB_NAME "turbojpeg-static" CACHE STRING "TurboJPEG library name")

set(ANCAM_SOURCES
    src/plugin.cc
    src/source.cc
    src/net.cc
    src/device_discovery.cc
    src/mdns_discovery.cc
    src/ffmpeg_decode.cc
    src/mjpeg_decode.cc
    src/proxy.cc
)

if(WIN32)
    list(APPEND ANCAM_SOURCES
        src/sys/win/cmd.cc
        src/sys/win/util.cc
        src/ancam.rc
    )
else()
    list(APPEND ANCAM_SOURCES
        src/sys/unix/cmd.cc
        src/sys/unix/util.cc
    )
endif()

add_library(ancam-obs MODULE ${ANCAM_SOURCES})

target_include_directories(ancam-obs PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/src
    ${OBS_INCLUDE_DIR}
    ${OBS_GEN_INCLUDE_DIR}
    ${OBS_PTHREADS_INCLUDE_DIR}
    ${FFMPEG_INCLUDE_DIR}
    ${TURBOJPEG_INCLUDE_DIR}
)

if(OBS_LIB_DIR)
    target_link_directories(ancam-obs PRIVATE ${OBS_LIB_DIR})
endif()
if(FFMPEG_LIB_DIR)
    target_link_directories(ancam-obs PRIVATE ${FFMPEG_LIB_DIR})
endif()
if(TURBOJPEG_LIB_DIR)
    target_link_directories(ancam-obs PRIVATE ${TURBOJPEG_LIB_DIR})
endif()

if(ENABLE_GUI)
    target_compile_definitions(ancam-obs PRIVATE ENABLE_GUI=1)
endif()

if(NOT ENABLE_IMOBILEDEVICE)
    target_compile_definitions(ancam-obs PRIVATE NO_IMOBILEDEVICE=1)
endif()

if(WIN32)
    target_compile_definitions(ancam-obs PRIVATE
        _CRT_SECURE_NO_WARNINGS
        _WINSOCK_DEPRECATED_NO_WARNINGS
        WIN32_LEAN_AND_MEAN
        NOMINMAX
    )
    target_link_libraries(ancam-obs PRIVATE
        obs
        w32-pthreads
        avcodec
        avutil
        ${TURBOJPEG_LIB_NAME}
        ws2_32
        iphlpapi
    )
    set_target_properties(ancam-obs PROPERTIES
        PREFIX ""
        OUTPUT_NAME "ancam-obs"
    )
else()
    find_package(PkgConfig REQUIRED)
    pkg_check_modules(LIBOBS REQUIRED libobs)
    pkg_check_modules(LIBAV REQUIRED libavcodec libavutil)
    pkg_check_modules(TURBOJPEG REQUIRED libturbojpeg)

    target_include_directories(ancam-obs PRIVATE
        ${LIBOBS_INCLUDE_DIRS}
        ${LIBAV_INCLUDE_DIRS}
        ${TURBOJPEG_INCLUDE_DIRS}
    )
    target_link_libraries(ancam-obs PRIVATE
        ${LIBOBS_LIBRARIES}
        ${LIBAV_LIBRARIES}
        ${TURBOJPEG_LIBRARIES}
        pthread
    )
    set_target_properties(ancam-obs PROPERTIES
        PREFIX ""
        OUTPUT_NAME "ancam-obs"
    )
endif()
