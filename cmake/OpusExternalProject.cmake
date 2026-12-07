include(FetchContent)

set(OPUS_BUILD_SHARED_LIBRARY OFF CACHE BOOL "" FORCE)
set(OPUS_BUILD_TESTING OFF CACHE BOOL "" FORCE)
set(OPUS_BUILD_PROGRAMS OFF CACHE BOOL "" FORCE)
set(OPUS_INSTALL_PKG_CONFIG_MODULE OFF CACHE BOOL "" FORCE)
set(OPUS_INSTALL_CMAKE_CONFIG_MODULE OFF CACHE BOOL "" FORCE)
set(OPUS_USE_ALLOCA ON CACHE BOOL "" FORCE)
set(OPUS_DISABLE_INTRINSICS OFF CACHE BOOL "" FORCE)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(BUILD_TESTING OFF CACHE BOOL "" FORCE)

FetchContent_Declare(opus
	URL https://github.com/xiph/opus/releases/download/v1.5.2/opus-1.5.2.tar.gz
)
FetchContent_MakeAvailable(opus)
if(TARGET opus)
	target_compile_options(opus PRIVATE $<$<CONFIG:Release,RelWithDebInfo>:-O3>)
endif()

# Chiaki includes headers as <opus/opus.h> while opus CMake places them under include/.
set(OPUS_PREFIX_INCLUDE_DIR "${CMAKE_BINARY_DIR}/_deps/opus-prefix-include")
file(MAKE_DIRECTORY "${OPUS_PREFIX_INCLUDE_DIR}")
if(NOT EXISTS "${OPUS_PREFIX_INCLUDE_DIR}/opus")
	file(CREATE_LINK "${opus_SOURCE_DIR}/include" "${OPUS_PREFIX_INCLUDE_DIR}/opus" SYMBOLIC)
endif()
