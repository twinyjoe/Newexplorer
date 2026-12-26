plugins {
    alias(libs.plugins.kotlin.jvm) apply false
}

// Two builds share core/, so each keeps its own output.
subprojects { layout.buildDirectory = rootProject.file("build/$name") }
