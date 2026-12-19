@file:Suppress("UnstableApiUsage")

plugins {
    id("com.android.application")
    id("kotlin-android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
    id("kotlin-parcelize")
}

setupApp()

android {
    ndkVersion = "25.0.8775105"
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/warp_dpi/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    defaultConfig {
        // Keep only supported UI languages, including dependency resources.
        resourceConfigurations += listOf("en", "ru")
        val nativeNaive = providers.gradleProperty("nativeNaive").orNull == "true"
        buildConfigField("boolean", "NATIVE_NAIVE", nativeNaive.toString())
        if (nativeNaive) {
            minSdk = 24
            // APK builds use splits.abi; only the bundle build uses ndk filters.
            if (providers.gradleProperty("nativeBundle").orNull == "true") {
                ndk {
                    abiFilters += setOf("arm64-v8a", "armeabi-v7a", "x86_64")
                }
            }
        }
        providers.gradleProperty("appVersionName").orNull?.let { versionName = it }
    }
    compileOptions {
        isCoreLibraryDesugaringEnabled = true
    }
    ksp {
        arg("room.incremental", "true")
        arg("room.schemaLocation", "$projectDir/schemas")
    }
    bundle {
        language {
            enableSplit = false
        }
    }
    buildFeatures {
        buildConfig = true
        viewBinding = true
        compose = true
        aidl = true
    }
    namespace = "com.niefigger.hub"
    packaging {
        jniLibs {
            useLegacyPackaging = true
            // NF-Core binaries are already stripped by the pinned Go build.
            // Preserve exact verified bytes and avoid a second strip by AGP's older NDK.
            keepDebugSymbols += setOf("**/libsingbox.so", "**/libgojni.so")
        }
    }
    // Robolectric resolves Android runtime jars outside Gradle's repository resolver.
    // Use the official Maven Central endpoint and retain full failure diagnostics.
    testOptions {
        // Exercise real merged Android resources in Robolectric preference regressions.
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
            // Explicit CI cache only; developer machines retain the standard resolver.
            System.getenv("NF_ROBOLECTRIC_MAVEN_REPO")?.takeIf { path -> path.isNotBlank() }?.let { path ->
                it.systemProperty("maven.repo.local", path)
            }
            it.testLogging {
                exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
            }
        }
    }
    sourceSets.getByName("test").resources.srcDir("src/main/assets")
}

dependencies {
    implementation("com.caverock:androidsvg-aar:1.4")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("org.json:json:20240303")

    implementation(fileTree("libs"))

    implementation(platform("androidx.compose:compose-bom:2024.09.03"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.core:core-ktx:1.9.0")
    implementation("androidx.recyclerview:recyclerview:1.3.0")
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.fragment:fragment-ktx:1.5.6")
    implementation("androidx.browser:browser:1.5.0")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.preference:preference-ktx:1.2.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("androidx.work:work-runtime-ktx:2.8.1")
    implementation("androidx.work:work-multiprocess:2.8.1")

    implementation("com.google.android.material:material:1.8.0")
    implementation("com.google.code.gson:gson:2.14.0")
    implementation("com.google.re2j:re2j:1.8")
    implementation("com.github.topjohnwu.libsu:core:6.0.0")

    implementation("com.github.jenly1314:zxing-lite:2.1.1")
    // QR mask selection requires the modern ZXing Core API; keep CameraScan wrapper unchanged.
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.blacksquircle.ui:editorkit:2.9.0")
    implementation("com.blacksquircle.ui:language-base:2.9.0")
    implementation("com.blacksquircle.ui:language-json:2.9.0")

    // OkHttp 5.1.0 uses Kotlin 2.2 metadata, incompatible with the current Kotlin/KSP toolchain.
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // This distribution supports Jetifier without multi-release Java 25 classes.
    implementation("org.bouncycastle:bcprov-jdk15to18:1.87")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("org.yaml:snakeyaml:1.30")
    implementation("com.github.daniel-stoneuk:material-about-library:3.2.0-rc01")
    implementation("com.jakewharton:process-phoenix:2.1.2")
    implementation("com.esotericsoftware:kryo:5.2.1")

    implementation("com.simplecityapps:recyclerview-fastscroll:2.0.1") {
        exclude(group = "androidx.recyclerview")
        exclude(group = "androidx.appcompat")
    }

    implementation("androidx.room:room-runtime:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    implementation("com.github.MatrixDev.Roomigrant:RoomigrantLib:0.3.4")
    ksp("com.github.MatrixDev.Roomigrant:RoomigrantCompiler:0.3.4")

    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.0.3")
}
