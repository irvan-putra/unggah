plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    jacoco
}

import java.io.ByteArrayOutputStream

fun gitCommitMessage(): String {
    return try {
        val out = ByteArrayOutputStream()
        exec {
            commandLine("git", "log", "-1", "--pretty=%s")
            standardOutput = out
        }
        out.toString().trim()
    } catch (_: Exception) {
        "unknown"
    }
}

fun escapeForBuildConfig(value: String): String =
    value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").trim()

android {
    namespace = "com.vanipy.unggah"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.vanipy.unggah"
        minSdk = 24
        targetSdk = 34
        versionCode = 6
        versionName = "1.1.4"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField(
            "String",
            "LATEST_COMMIT_MSG",
            "\"" + escapeForBuildConfig(gitCommitMessage()) + "\""
        )
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        debug {
            // The unit-test run has to record coverage at all, or the report is skipped and the
            // gate verifies nothing.
            enableUnitTestCoverage = true
        }
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            // Robolectric defines the app's classes in its own sandbox classloader, which reports no
            // source location; without this every class a Robolectric test exercises is measured as
            // if it never ran. jdk.internal.* is out because the JDK's loader is not this app's code.
            all {
                it.extensions.configure<org.gradle.testing.jacoco.plugins.JacocoTaskExtension> {
                    setIncludeNoLocationClasses(true)
                    setExcludes(listOf("jdk.internal.*"))
                }
                // Robolectric fetches framework jars at test time; use Google's mirror and
                // support an offline bundle built from artifacts this build resolved.
                it.systemProperty("robolectric.dependency.repo.id", "central-mirror")
                it.systemProperty(
                    "robolectric.dependency.repo.url",
                    "https://maven-central.storage-download.googleapis.com/maven2",
                )
                val bundle = project.findProperty("robolectricBundleDir") as String?
                if (bundle != null) {
                    it.systemProperty(
                        "robolectric.dependency.dir",
                        rootProject.file(bundle).absolutePath,
                    )
                }
            }
        }
    }
    packaging {
        resources {
            // JGit jars contain duplicate OSGI resources; safe to exclude for Android apps.
            excludes += "OSGI-INF/l10n/plugin.properties"
            // Apache MINA sshd brings some duplicate META-INF resources.
            excludes += "META-INF/DEPENDENCIES"
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("com.airbnb.android:lottie:6.4.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.eclipse.jgit:org.eclipse.jgit:6.10.0.202406032230-r")
    implementation("org.eclipse.jgit:org.eclipse.jgit.ssh.jsch:6.10.0.202406032230-r") {
        // We'll use the modern mwiede fork instead (same package names, newer algorithms).
        exclude(group = "com.jcraft", module = "jsch")
    }
    // Modern JSch fork with rsa-sha2 support, but avoid Java-24 multi-release classes that break Android tooling.
    implementation("com.github.mwiede:jsch:0.2.24")

    testImplementation("junit:junit:4.13.2")
    // Local-only JVM tests (Robolectric); never shipped in the APK.
    testImplementation("org.robolectric:robolectric:4.14.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
}

// ---- unit-test runtime ----------------------------------------------------------------------
// The tests export a backup through a real file:// URI, and the JDK needs java.io opened for the
// content resolver to reach the file descriptor. Without it the write fails on a module boundary,
// which looks like an app failure and is not one.
tasks.withType<Test>().configureEach {
    jvmArgs("--add-opens=java.base/java.io=ALL-UNNAMED")
}

// ---- coverage ------------------------------------------------------------------------------
// The measured classes are the ones the build actually writes, read from the directories rather
// than a guessed single path: Kotlin puts its output under tmp/kotlin-classes, Java under
// intermediates/javac. R and BuildConfig are generated from the manifest and resources, not
// written in this repo, so they are the only classes left out.
jacoco { toolVersion = "0.8.16" }

// The tooling comes from cacah, our fork of JaCoCo, pinned to the tag v0.8.17-cacah.9 so the
// version a measurement came from can be read back later. It differs from upstream only in three
// filters for bytecode the Kotlin and Compose compilers write and no call site can reach; nothing
// of ours is excluded. https://github.com/irvan-putra/cacah
//
// The agent stays on upstream. Filtering happens when the report is built, in core and report; the
// agent only records probes and applies no filter. The agent cacah publishes on JitPack does not
// instrument this app's own classes - the exec comes back with the library classes and none of
// com.vanipy - so pinning it empties the measurement while the build stays green.
configurations.configureEach {
    if (name.startsWith("jacoco")) {
        resolutionStrategy.eachDependency {
            if (requested.group == "org.jacoco" && requested.name != "org.jacoco.agent") {
                useTarget("com.github.irvan-putra.cacah:${requested.name}:v0.8.17-cacah.9")
            }
        }
    }
}

val appClasses = files(
    fileTree(layout.buildDirectory.dir("tmp/kotlin-classes/debug")) {
        include("com/vanipy/unggah/**")
        exclude("**/R.class", "**/R\$*.class", "**/BuildConfig.class")
    },
    fileTree(layout.buildDirectory.dir("intermediates/javac/debug/compileDebugJavaWithJavac/classes")) {
        include("com/vanipy/unggah/**")
        exclude("**/R.class", "**/R\$*.class", "**/BuildConfig.class")
    }
)

// Both layouts AGP has used for the unit-test execution data, listed together: an empty
// executionData set makes the report task skip silently, which reads as "nothing to report".
val unitData = fileTree(layout.buildDirectory) {
    include("outputs/unit_test_code_coverage/debugUnitTest/**/*.exec")
    include("jacoco/testDebugUnitTest.exec")
}

tasks.register<JacocoReport>("jacocoTestReport") {
    dependsOn("testDebugUnitTest")
    classDirectories.setFrom(appClasses)
    sourceDirectories.setFrom(files("src/main/java"))
    executionData.setFrom(unitData)
    reports {
        xml.required.set(true)
        html.required.set(true)
        csv.required.set(true)
    }
}
