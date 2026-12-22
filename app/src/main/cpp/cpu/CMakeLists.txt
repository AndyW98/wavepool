# Processor features, asked before any engine is loaded. Plain ABI baseline and no C++ runtime, so it
# is safe to load on every processor.
add_library(stillwater_cpu SHARED cpu_features_jni.c)
target_compile_options(stillwater_cpu PRIVATE -fvisibility=hidden)
