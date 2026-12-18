cmake_minimum_required(VERSION 3.24)
project(nyx_menu C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
if(NOT CMAKE_BUILD_TYPE AND NOT CMAKE_CONFIGURATION_TYPES)
  set(CMAKE_BUILD_TYPE Release)
endif()

include(FetchContent)

# Dear ImGui has no CMake project of its own; it's fetched and compiled below.
FetchContent_Declare(imgui
  GIT_REPOSITORY https://github.com/ocornut/imgui.git
  GIT_TAG        v1.93.1
  GIT_SHALLOW    TRUE)

FetchContent_Declare(glfw
  URL      https://github.com/glfw/glfw/releases/download/3.4/glfw-3.4.zip
  URL_HASH SHA256=b5ec004b2712fd08e8861dc271428f048775200a2df719ccf575143ba749a3e9
  DOWNLOAD_EXTRACT_TIMESTAMP TRUE)

set(GLFW_BUILD_DOCS     OFF CACHE BOOL "" FORCE)
set(GLFW_BUILD_TESTS    OFF CACHE BOOL "" FORCE)
set(GLFW_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(GLFW_INSTALL        OFF CACHE BOOL "" FORCE)
set(GLFW_BUILD_WAYLAND  OFF CACHE BOOL "" FORCE) # Linux: X11 only, fewer packages to install

FetchContent_MakeAvailable(imgui glfw)
find_package(OpenGL REQUIRED)

add_library(imgui STATIC
  ${imgui_SOURCE_DIR}/imgui.cpp
  ${imgui_SOURCE_DIR}/imgui_draw.cpp
  ${imgui_SOURCE_DIR}/imgui_tables.cpp
  ${imgui_SOURCE_DIR}/imgui_widgets.cpp
  ${imgui_SOURCE_DIR}/backends/imgui_impl_glfw.cpp
  ${imgui_SOURCE_DIR}/backends/imgui_impl_opengl3.cpp)
target_include_directories(imgui PUBLIC ${imgui_SOURCE_DIR} ${imgui_SOURCE_DIR}/backends)
target_link_libraries(imgui PUBLIC glfw OpenGL::GL)
if(APPLE)
  target_compile_definitions(imgui PUBLIC GL_SILENCE_DEPRECATION)
endif()

# The menu itself, shared with the Android app (android/).
add_library(menu_core STATIC
  core/menu.cpp
  core/widgets.cpp
  core/config.cpp
  core/game.cpp)
target_include_directories(menu_core PUBLIC core)
target_link_libraries(menu_core PUBLIC imgui)

# Desktop preview: a phone-sized window, mouse as touch.
add_executable(menu desktop/main.cpp)
target_link_libraries(menu PRIVATE menu_core)
foreach(t menu_core menu)
  if(MSVC)
    target_compile_options(${t} PRIVATE /W4 /utf-8)
  else()
    target_compile_options(${t} PRIVATE -Wall -Wextra)
  endif()
endforeach()
