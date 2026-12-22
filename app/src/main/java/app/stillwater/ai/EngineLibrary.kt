package app.stillwater.ai

/** Optional Arm instructions the faster engine builds need. */
internal enum class CpuFeature { DOTPROD, I8MM }

/**
 * A faster arm64 build of an engine, `lib<engine>_<suffix>.so`, and what the processor must have to run
 * it. Best last. The matching compiler flags are in `app/src/main/cpp/CMakeLists.txt`.
 */
internal enum class ArmBuild(val suffix: String, val needs: Set<CpuFeature>) {
    DOTPROD("dotprod", setOf(CpuFeature.DOTPROD)),
    I8MM("i8mm", setOf(CpuFeature.DOTPROD, CpuFeature.I8MM)),
}

/** The libraries to try for [engine], best first: the [builds] a processor with [features] can run, then the baseline. */
internal fun engineLibraries(engine: String, builds: Set<ArmBuild>, features: Set<CpuFeature>): List<String> =
    builds.filter { features.containsAll(it.needs) }.sortedDescending().map { "${engine}_${it.suffix}" } + engine

/** Loads the first of [libraries] that loads. Returns null, or the last one's error if none did. */
internal fun loadFirst(libraries: List<String>, load: (String) -> Unit): Throwable? {
    var error: Throwable? = null
    for (library in libraries) {
        error = try {
            load(library)
            return null
        } catch (e: UnsatisfiedLinkError) {
            e
        } catch (e: SecurityException) {
            e
        }
    }
    return error
}

/** Loads the one build of [engine] that suits this processor. Returns the error if not even the baseline loads. */
internal fun loadEngine(engine: String, builds: Set<ArmBuild>): Throwable? =
    loadFirst(engineLibraries(engine, builds, CpuFeatures.current), System::loadLibrary)

/** This processor's [CpuFeature]s, read by `libstillwater_cpu.so`, which is built for the plain ABI baseline. */
internal object CpuFeatures {
    /** Empty on other ABIs, and when the features can't be read. */
    val current: Set<CpuFeature> by lazy {
        if (loadFirst(listOf("stillwater_cpu"), System::loadLibrary) == null) decode(nativeArmFeatures()) else emptySet()
    }

    /** [bits] as `cpu/cpu_features_jni.c` returns them: one per [CpuFeature], in order. */
    fun decode(bits: Int): Set<CpuFeature> = CpuFeature.entries.filterTo(mutableSetOf()) { bits and (1 shl it.ordinal) != 0 }

    @JvmStatic private external fun nativeArmFeatures(): Int
}
