import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}
evaluationDependsOn(":core")

// The tools are Ubuntu's own builds: apt install aapt dalvik-exchange zipalign apksigner dexdump.
// The framework is Robolectric's build of Android 14 from Maven Central.
val app = file("../../app/src")
val framework: Configuration by configurations.creating { isTransitive = false }
val out = layout.buildDirectory
val versions = file("../../app/version.properties").readLines().filter { "=" in it }
    .associate { it.substringBefore("=").trim() to it.substringAfter("=").trim() }

java {
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
}
kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_1_8)
        allWarningsAsErrors.set(true)
        // dx has no desugaring for lambdas made with invokedynamic.
        freeCompilerArgs.addAll("-Xlambdas=class", "-Xsam-conversions=class")
    }
}
// Without this, a call such as ByteBuffer.position is written down in the way of a newer Java, which older phones don't have.
tasks.compileKotlin { compilerOptions.freeCompilerArgs.add("-Xjdk-release=1.8") }
sourceSets {
    main {
        java.srcDir(out.dir("generated/r"))
        kotlin.srcDir(app.resolve("main/kotlin"))
    }
    test {
        java.srcDir("../androidx-test-stubs")
        kotlin.srcDir(app.resolve("test/kotlin"))
        kotlin.srcDir(app.resolve("../../core/src/partners/kotlin"))
        resources.srcDir(app.resolve("test/resources"))
    }
}

dependencies {
    framework("org.robolectric:android-all:14-robolectric-10818077")
    compileOnly(files(framework))
    implementation(project(":core"))
    implementation(libs.zxing)
    testImplementation(files(framework))
    testImplementation(libs.junit)
    testImplementation(libs.mockwebserver)
    testImplementation(libs.robolectric) {
        exclude(group = "androidx.test")
        exclude(group = "androidx.test.espresso")
    }
}

val compileResources by tasks.registering(Exec::class) {
    inputs.dir(app.resolve("main/res"))
    outputs.file(out.file("res/compiled.zip"))
    commandLine("aapt2", "compile", "--dir", app.resolve("main/res").path, "-o", out.file("res/compiled.zip").get().asFile.path)
}

// aapt2 maps the framework's resource table straight from the file, so it has to be stored, not compressed.
val frameworkResources by tasks.registering(Zip::class) {
    from({ zipTree(framework.singleFile).matching { include("resources.arsc", "AndroidManifest.xml") } })
    entryCompression = ZipEntryCompression.STORED
    archiveFileName.set("framework-res.apk")
    destinationDirectory.set(out.dir("res"))
}

val linkResources by tasks.registering(Exec::class) {
    dependsOn(compileResources)
    val manifest = out.file("res/AndroidManifest.xml")
    inputs.file(app.resolve("main/AndroidManifest.xml"))
    inputs.file("../../app/version.properties")
    inputs.files(frameworkResources, compileResources)
    outputs.dir(out.dir("generated/r"))
    outputs.file(out.file("res/resources.apk"))
    outputs.file(manifest)
    doFirst {
        manifest.get().asFile.writeText(
            app.resolve("main/AndroidManifest.xml").readText()
                .replaceFirst("<manifest ", "<manifest package=\"com.newexplorer.android\" "),
        )
    }
    commandLine(
        "aapt2", "link", "-I", out.file("res/framework-res.apk").get().asFile.path,
        "--manifest", manifest.get().asFile.path,
        "--java", out.dir("generated/r").get().asFile.path,
        "--min-sdk-version", "26", "--target-sdk-version", "34",
        "--version-code", versions.getValue("versionCode"), "--version-name", versions.getValue("versionName"),
        "-o", out.file("res/resources.apk").get().asFile.path,
        out.file("res/compiled.zip").get().asFile.path,
    )
}

tasks.compileKotlin { dependsOn(linkResources) }
tasks.compileJava { dependsOn(linkResources) }

// Robolectric reads the app's manifest and resources through this file, as the Android plugin does.
val testConfig by tasks.registering {
    val file = out.file("testconfig/com/android/tools/test_config.properties")
    dependsOn(linkResources)
    outputs.file(file)
    doLast {
        file.get().asFile.writeText(
            """
            android_merged_manifest=${out.file("res/AndroidManifest.xml").get().asFile}
            android_resource_apk=${out.file("res/resources.apk").get().asFile}
            android_merged_assets=${out.dir("assets").get().asFile}
            android_custom_package=com.newexplorer.android
            """.trimIndent(),
        )
    }
}
val testFrameworkFolder by tasks.registering(Sync::class) {
    from(framework)
    into(out.dir("framework"))
}
tasks.test {
    dependsOn(testConfig, testFrameworkFolder)
    // The tests use the framework that is here already, so Robolectric downloads nothing by itself.
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.usePreinstrumentedJars", "false")
    systemProperty("robolectric.dependency.dir", out.dir("framework").get().asFile.path)
    classpath += files(out.dir("testconfig"))
    maxHeapSize = "3g"
    systemProperty("nx.screens", out.dir("screens").get().asFile.path)
    testLogging { events("failed", "skipped") }
    // Java names files in the system's language, and the tests use names with accents.
    environment("LC_ALL", "C.UTF-8")
}

// Everything the app runs, in one place: classes for dx, other files for the APK itself.
val program = files(tasks.jar, configurations.runtimeClasspath)
val classesJar by tasks.registering(Jar::class) {
    dependsOn(program)
    from({ program.files.map { zipTree(it) } })
    include("**/*.class")
    exclude("META-INF/**", "**/module-info.class")
    archiveFileName.set("classes.jar")
    destinationDirectory.set(out.dir("dex"))
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
}
val desugarer: Configuration by configurations.creating
dependencies { desugarer(project(":desugar")) }
val desugaredJar by tasks.registering(JavaExec::class) {
    inputs.files(classesJar)
    val made = out.file("dex/desugared.jar")
    outputs.file(made)
    classpath = desugarer
    mainClass.set("com.newexplorer.desugar.Desugar")
    args(out.file("dex/classes.jar").get().asFile.path, made.get().asFile.path)
}

val extraFiles by tasks.registering(Sync::class) {
    dependsOn(program)
    from({ program.files.map { zipTree(it) } })
    exclude(
        "**/*.class", "META-INF/versions/**", "META-INF/maven/**", "META-INF/*.kotlin_module", "META-INF/MANIFEST.MF",
        "META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/LICENSE*", "META-INF/NOTICE*", "**/*.kotlin_builtins",
        "META-INF/proguard/**", "META-INF/com.android.tools/**", "DebugProbesKt.bin",
    )
    into(out.dir("extra"))
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    includeEmptyDirs = false
}

// The tests run the rewritten classes that go into the APK, not the compiler's own.
val shipped = files(desugaredJar, extraFiles)
val written = files(sourceSets.main.map { it.output }, configurations.runtimeClasspath)
tasks.test { classpath = shipped + (classpath - written) }

val engine = project(":core").extensions.getByType<SourceSetContainer>()["test"]
val engineTest by tasks.registering(Test::class) {
    group = "verification"
    description = "The file engine's tests again, with the rewritten classes and without parts of Java that Android lacks."
    testClassesDirs = engine.output.classesDirs
    classpath = shipped + (engine.runtimeClasspath - written - files(project(":core").layout.buildDirectory.dir("classes/kotlin/main")))
    val original = project(":core").tasks.named<Test>("test").get()
    environment = original.environment
    systemProperties(original.systemProperties)
    // No RMI, LDAP, Kerberos or scripting.
    jvmArgs("--limit-modules", "java.base,java.logging,java.xml,java.sql,java.management,jdk.crypto.ec,jdk.unsupported,jdk.charsets,jdk.zipfs,java.instrument")
    testLogging { events("failed", "skipped") }
}

val dex by tasks.registering(Exec::class) {
    inputs.files(desugaredJar)
    val dir = out.dir("dex/out").get().asFile
    outputs.dir(dir)
    environment("JAVA_TOOL_OPTIONS", (System.getenv("JAVA_TOOL_OPTIONS") ?: "") + " -Xmx3g")
    doFirst {
        dir.deleteRecursively()
        dir.mkdirs()
    }
    commandLine(
        "dalvik-exchange", "--dex", "--multi-dex", "--min-sdk-version=26", "--output=$dir",
        out.file("dex/desugared.jar").get().asFile.path,
    )
}

val apk by tasks.registering(Exec::class) {
    group = "build"
    description = "A debug-signed APK, made without the Android SDK."
    dependsOn(linkResources, dex, extraFiles)
    val unsigned = out.file("apk/unsigned.apk").get().asFile
    val aligned = out.file("apk/aligned.apk").get().asFile
    val key = out.file("debug.keystore").get().asFile
    val signed = out.file("apk/NewExplorer-Android-${versions.getValue("versionName")}-debug.apk").get().asFile
    inputs.files(linkResources, dex, extraFiles)
    outputs.file(signed)
    commandLine("bash", "-euc", """
        mkdir -p "${unsigned.parent}"; rm -f "${unsigned.parent}"/*
        cp "${out.file("res/resources.apk").get().asFile}" "$unsigned"
        (cd "${out.dir("dex/out").get().asFile}" && zip -q "$unsigned" classes*.dex)
        (cd "${out.dir("extra").get().asFile}" && zip -q -r "$unsigned" .)
        [ -f "$key" ] || keytool -genkeypair -keystore "$key" -storepass android -keypass android -alias debug \
            -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug" 2>/dev/null
        zipalign -f 4 "$unsigned" "$aligned"
        apksigner sign --ks "$key" --ks-pass pass:android --min-sdk-version 26 --out "$signed" "$aligned"
        apksigner verify --min-sdk-version 26 "$signed"
        # Android 14's own reader goes through the whole file.
        dexdump -c "$signed" > /dev/null
    """.trimIndent())
    finalizedBy(checkApk)
}

val signedApk = out.file("apk/NewExplorer-Android-${versions.getValue("versionName")}-debug.apk").get().asFile.path
val checkApk: TaskProvider<JavaExec> by tasks.registering(JavaExec::class) {
    group = "verification"
    description = "Stops if the finished APK needs something that Android 8 doesn't have."
    dependsOn("apk")
    classpath = desugarer
    mainClass.set("com.newexplorer.desugar.DexCheck")
    args(signedApk, file("../api/android-api.txt").path, "26")
}
tasks.register<JavaExec>("apkNeeds") {
    description = "Writes what the APK needs of Android to build/apk/needs.txt, for api/update.py."
    // Not after the check, which is what fails when this is needed.
    mustRunAfter("apk")
    classpath = desugarer
    mainClass.set("com.newexplorer.desugar.DexCheck")
    args(signedApk)
    doFirst { standardOutput = out.file("needs.txt").get().asFile.outputStream() }
}
