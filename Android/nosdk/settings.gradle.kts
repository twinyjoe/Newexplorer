// Builds and tests the app on a computer without the Android SDK. See ../README.md.
pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories { mavenCentral() }
    versionCatalogs { create("libs") { from(files("../gradle/libs.versions.toml")) } }
}
rootProject.name = "newexplorer-nosdk"
include(":core", ":apk", ":desugar")
project(":core").projectDir = file("../core")
project(":apk").projectDir = file("apk")
