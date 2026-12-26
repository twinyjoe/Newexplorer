import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

// Plain Kotlin with no Android classes, so the file engine is tested on any computer.
java {
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
}
kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_1_8)
        allWarningsAsErrors.set(true)
    }
}

// Companion's own program as a partner, for the tests of the app too.
sourceSets.test { kotlin.srcDir("src/partners/kotlin") }

// Android 8 has Java 8's classes. Anything newer has to fail here and not on a phone.
tasks.compileKotlin { compilerOptions.freeCompilerArgs.add("-Xjdk-release=1.8") }

dependencies {
    implementation(libs.okhttp)
    implementation(libs.smbj)
    implementation(libs.smbj.rpc)
    implementation(libs.sshj)
    implementation(libs.bcprov)
    implementation(libs.bcpkix)
    implementation(libs.compress)
    implementation(libs.xz)
    implementation(libs.zip4j)
    implementation(libs.junrar)
    runtimeOnly(libs.slf4j.nop)

    testImplementation(libs.junit)
    testImplementation(libs.mockwebserver)
    testImplementation(libs.sshd.core)
    testImplementation(libs.sshd.sftp)
}

tasks.test {
    testLogging { events("failed", "skipped") }
    // Java names files in the system's language, and the tests use names with accents.
    environment("LC_ALL", "C.UTF-8")
    // The iPhone app's and Companion's own sample files.
    systemProperty("nx.repo", rootProject.file("../..").takeIf { it.resolve("Companion").isDirectory }?.path
        ?: rootProject.file("..").path)
    for (name in listOf("NX_COMPANION", "NX_COMPANION_71")) providers.environmentVariable(name).orNull?.let { environment(name, it) }
}
