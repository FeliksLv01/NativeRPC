cmake_minimum_required(VERSION 3.18)
project(native_rpc_ffi LANGUAGES CXX)

add_library(native_rpc_ffi SHARED native_rpc_ffi.cpp)
target_compile_features(native_rpc_ffi PRIVATE cxx_std_17)
set_target_properties(native_rpc_ffi PROPERTIES CXX_VISIBILITY_PRESET hidden)
