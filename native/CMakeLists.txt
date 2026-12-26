cmake_minimum_required(VERSION 3.22.1)
project(kirilua LANGUAGES C)

find_package(Corrosion REQUIRED NO_CMAKE_FIND_ROOT_PATH)
corrosion_import_crate(MANIFEST_PATH Cargo.toml CRATES lua NO_STD)
corrosion_set_env_vars(lua "ANDROID_NDK_ROOT=${ANDROID_NDK}")

file(WRITE "${CMAKE_CURRENT_BINARY_DIR}/empty.c" "")
set(LUA_EXPORTS "${CMAKE_CURRENT_LIST_DIR}/lua/libkirilua.map")
add_library(kirilua SHARED "${CMAKE_CURRENT_BINARY_DIR}/empty.c")
set_target_properties(kirilua PROPERTIES LINK_DEPENDS "${LUA_EXPORTS}")
target_link_libraries(kirilua PRIVATE lua m log)
target_link_options(kirilua PRIVATE
    -Wl,--undefined=JNI_OnLoad
    "-Wl,--version-script=${LUA_EXPORTS}"
    -Wl,--gc-sections
    -Wl,--as-needed
)
