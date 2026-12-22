package app.stillwater.ai.models

/**
 * [ModelPreparation.SHERPA_VOICE]: a sherpa-onnx voice release and the files that go with it, in the folder of the
 * installed file. Only the top-level files are kept: sherpa-onnx 2 doesn't read the releases' `espeak-ng-data`, and
 * their test clips aren't used.
 */
object SherpaVoiceArchive {
    /** Archive entry name (after the top folder) → installed name; any other entry is skipped. */
    internal fun installedName(entry: String, first: Boolean): String? {
        val name = entry.substringAfter('/', "")
        return when {
            name.isEmpty() || '/' in name || '\\' in name || name.startsWith(".") -> null
            name == "README.md" || name.endsWith(".onnx.json") -> null
            // Each archive has its own LICENSE; the model's keeps the name.
            !first && name == "LICENSE" -> "LICENSE-${entry.substringBefore('/')}"
            else -> name
        }
    }

    /** The [ModelPreparer] for [ModelPreparation.SHERPA_VOICE]. */
    val preparer = ModelPreparer { downloads, out, onProgress, isCancelled ->
        SherpaArchive.installFolder(out) { staging ->
            downloads.forEachIndexed { i, file ->
                if (file.name.endsWith(".tar.bz2")) {
                    file.inputStream().use { archive ->
                        // The first archive is nearly all of the work, so only it reports progress.
                        SherpaArchive.unpack(archive, file.length(), staging, if (i == 0) onProgress else { _ -> }, isCancelled) {
                            installedName(it, first = i == 0)
                        }
                    }
                } else {
                    file.copyTo(java.io.File(staging, file.name))
                }
            }
        }
    }
}
