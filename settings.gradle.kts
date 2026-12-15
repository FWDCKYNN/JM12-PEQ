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
    }
}
rootProject.name = "JM12-PEQ"
include(":app")

// Tulis error build ke ringkasan Actions agar terlihat tanpa login (sementara).
gradle.buildFinished {
    val failure = this.failure
    val summaryPath = System.getenv("GITHUB_STEP_SUMMARY")
    if (failure != null && summaryPath != null) {
        val text = buildString {
            appendLine("## Build failure")
            appendLine("```")
            var e: Throwable? = failure
            var depth = 0
            while (e != null && depth < 6) {
                appendLine("${e.javaClass.name}: ${e.message}")
                e = e.cause
                depth++
            }
            appendLine("```")
        }
        java.io.File(summaryPath).appendText(text)
        val flat = text.replace("%", "%25").replace("\n", "%0A").replace("\r", "%0D")
        println("::error title=BuildFailure::$flat")
    }
}
