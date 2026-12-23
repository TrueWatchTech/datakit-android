cmake_minimum_required(VERSION 3.10)
project(native_crash_fixture C)
add_library(fixture_crash SHARED crash.c)
set_target_properties(fixture_crash PROPERTIES LINK_FLAGS "-Wl,-z,max-page-size=16384")
