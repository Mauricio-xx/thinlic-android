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

rootProject.name = "thinlic-android"

// Pure wire codecs: plain JVM, no Android imports, instant test loop.
include(":protocol")
// SSH, XML-RPC session negotiation and the RFB connection. Plain JVM too, so it
// runs against a real server from a terminal.
include(":transport")
// The Compose app. Paints what the two modules above already do.
include(":app")
// Command-line probe against a real server. Not part of the app.
include(":probe")
// Multi-finger gesture injector for testing on a device. Not part of the app.
include(":touch")
