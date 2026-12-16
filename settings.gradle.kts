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


gradle.buildFinished {
    if (failure != null) {
        println("::error title=BuildFailure::" + failure.toString().replace("\n", " | ").take(900))
    }
}
