# The Windows media-controls helper (tt_smtc.dll): C++/WinRT over the System Media Transport Controls, called by the
# desktop app through JNA. Built on Windows only (Visual Studio 2022 with "Desktop development with C++" and a
# Windows 10/11 SDK, which has the C++/WinRT headers); see README.md and build.ps1.
cmake_minimum_required(VERSION 3.20)
project(tt_smtc LANGUAGES CXX)

if(NOT WIN32)
  message(FATAL_ERROR "tt_smtc is a Windows library; build it on Windows (README.md).")
endif()

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
# The static C runtime, so the DLL needs no Visual C++ redistributable next to the app.
set(CMAKE_MSVC_RUNTIME_LIBRARY "MultiThreaded$<$<CONFIG:Debug>:Debug>")

add_library(tt_smtc SHARED src/tt_smtc.cpp src/tt_smtc.h)
target_compile_definitions(tt_smtc PRIVATE TT_SMTC_BUILD WIN32_LEAN_AND_MEAN NOMINMAX UNICODE _UNICODE)
target_compile_options(tt_smtc PRIVATE /EHsc /permissive- /W4 /utf-8 /bigobj)
target_link_libraries(tt_smtc PRIVATE windowsapp)
