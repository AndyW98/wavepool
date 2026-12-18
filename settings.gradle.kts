pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // sherpa-onnx publishes its Android AAR only as a GitHub release asset (#72).
        ivy("https://github.com/k2-fsa/sherpa-onnx/releases/download/") {
            name = "sherpaOnnxReleases"
            patternLayout { artifact("v[revision]/[module]-[revision].[ext]") }
            metadataSources { artifact() }
            content { includeModule("com.k2fsa.sherpa.onnx", "sherpa-onnx") }
        }
    }
}

rootProject.name = "stillwater"
include(":app")
