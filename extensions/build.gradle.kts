import org.gradle.process.ExecOperations

plugins {
    id("com.android.library")
}

android {
    namespace = "moe.shizuku.extensions"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }
    buildToolsVersion = "36.0.0"
    ndkVersion = "29.0.14206865"

    defaultConfig {
        minSdk = 24
        consumerProguardFiles("consumer-rules.pro")
        externalNativeBuild {
            cmake {
                arguments("-DANDROID_STL=none")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("../native/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    lint {
        lintConfig = file("lint.xml")
        warningsAsErrors = true
        abortOnError = true
        checkAllWarnings = true
        checkReleaseBuilds = true
        explainIssues = true
        disable += listOf("AndroidGradlePluginVersion", "GradleDependency", "NewerVersionAvailable")
    }
}

kotlin {
    compilerOptions {
        allWarningsAsErrors.set(true)
        progressiveMode.set(true)
        freeCompilerArgs.add("-Xcontext-sensitive-resolution")
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.addAll(listOf("-Xlint:all", "-Werror"))
}

val buildHostKirilua = tasks.register("buildHostKirilua") {
    val rustDir = rootProject.file("native")
    val ndkDir = File(androidComponents.sdkComponents.sdkDirectory.get().asFile, "ndk/${android.ndkVersion}").absolutePath
    val outDir = layout.buildDirectory.dir("host-native")
    val outLibrary = outDir.map { it.file(System.mapLibraryName("kirilua")) }
    val isMac = System.getProperty("os.name").startsWith("Mac")
    val linkFlags =
        if (isMac) {
            listOf(
                "-dynamiclib",
                "-Wl,-force_load,target/debug/liblua.a",
                "-Wl,-exported_symbol,_JNI_OnLoad",
                "-Wl,-dead_strip",
            )
        } else {
            listOf(
                "-shared",
                "-Wl,--whole-archive", "target/debug/liblua.a", "-Wl,--no-whole-archive",
                "-Wl,--undefined=JNI_OnLoad",
                "-Wl,--version-script=lua/libkirilua.map",
                "-Wl,--gc-sections", "-Wl,--as-needed",
                "-lm", "-lc", "-ldl",
            )
        }
    val execOps = objects.newInstance<ExecOpsProvider>().execOps
    inputs.dir(File(rustDir, "lua/src"))
    inputs.dir(File(rustDir, "lua/cshim"))
    inputs.dir(File(rustDir, "lua/vendor"))
    inputs.file(File(rustDir, "lua/CMakeLists.txt"))
    inputs.file(File(rustDir, "lua/libkirilua.map"))
    outputs.dir(outDir)
    doLast {
        val targetDir = outDir.get().asFile
        targetDir.mkdirs()
        execOps.exec {
            workingDir = rustDir
            environment("ANDROID_NDK_ROOT", ndkDir)
            commandLine("cargo", "build", "-p", "lua", "--lib")
        }
        execOps.exec {
            workingDir = rustDir
            commandLine(listOf("clang", "-o", outLibrary.get().asFile.absolutePath) + linkFlags)
        }
    }
}

abstract class ExecOpsProvider @javax.inject.Inject constructor(val execOps: ExecOperations)

tasks.withType<Test>().configureEach {
    dependsOn(buildHostKirilua)
    val hostNativeDir = buildHostKirilua.map { it.outputs.files.singleFile }
    doFirst {
        systemProperty("java.library.path", hostNativeDir.get().path)
    }
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    implementation("androidx.annotation:annotation:1.11.0")
    implementation("androidx.core:core-ktx:1.20.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20231013")
}
