// Which optional Arm instructions this processor has, for EngineLibrary.kt.
#include <jni.h>
#include <sys/auxv.h>

#if defined(__aarch64__)
#include <asm/hwcap.h>
#endif

// The bits are CpuFeature's ordinals in EngineLibrary.kt.
enum { FEATURE_DOTPROD = 1, FEATURE_I8MM = 2 };

JNIEXPORT jint JNICALL
Java_app_stillwater_ai_CpuFeatures_nativeArmFeatures(JNIEnv* env, jclass clazz) {
    (void) env;
    (void) clazz;
#if defined(__aarch64__)
    const unsigned long hwcap = getauxval(AT_HWCAP);
    const unsigned long hwcap2 = getauxval(AT_HWCAP2);
    // The faster builds use -march=armv8.2-a+..., so the compiler may also emit the atomic (LSE), CRC32
    // and rounding multiply (RDM) instructions that armv8.2-a includes.
    const unsigned long base = HWCAP_ASIMD | HWCAP_ATOMICS | HWCAP_CRC32 | HWCAP_ASIMDRDM;
    if ((hwcap & base) != base) return 0;
    jint features = 0;
    if (hwcap & HWCAP_ASIMDDP) features |= FEATURE_DOTPROD;
    if (hwcap2 & HWCAP2_I8MM) features |= FEATURE_I8MM;
    return features;
#else
    return 0;
#endif
}
