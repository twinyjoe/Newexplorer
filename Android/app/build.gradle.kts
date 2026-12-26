import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

// nosdk/ reads the same file, so both builds carry one version.
val versions = file("version.properties").readLines().filter { "=" in it }
    .associate { it.substringBefore("=").trim() to it.substringAfter("=").trim() }

android {
    namespace = "com.newexplorer.android"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.newexplorer.android"
        minSdk = 26
        // The tests run on Android 14's own framework. Raise this only together with them.
        targetSdk = 34
        versionCode = versions.getValue("versionCode").toInt()
        versionName = versions.getValue("versionName")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
    packaging {
        resources {
            excludes += setOf("META-INF/versions/**", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/DEPENDENCIES", "META-INF/*.kotlin_module")
        }
    }
    sourceSets["test"].kotlin.srcDir("../core/src/partners/kotlin")
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.maxHeapSize = "3g"
                it.environment("LC_ALL", "C.UTF-8")
                it.systemProperty("nx.screens", layout.buildDirectory.dir("screens").get().asFile.path)
            }
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_1_8)
        allWarningsAsErrors.set(true)
    }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.zxing)

    testImplementation(libs.junit)
    testImplementation(libs.mockwebserver)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
