add_library(llama_jni SHARED llama_jni.cpp)
target_compile_features(llama_jni PRIVATE cxx_std_17)
target_include_directories(llama_jni PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/../llama.cpp/include
    ${CMAKE_CURRENT_SOURCE_DIR}/../llama.cpp/ggml/include)
target_link_libraries(llama_jni
    llama
    android
    log)
