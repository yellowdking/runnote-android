plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

val appVersionName: String = rootProject.file("VERSION")
    .takeIf { it.isFile }
    ?.readText()
    ?.trim()
    ?.ifEmpty { "4.9.11" }
    ?: "4.9.11"

android {
    namespace = "com.yellowdking.runnote"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.yellowdking.runnote"
        minSdk = 26
        targetSdk = 35
        versionCode = 52
        versionName = "4.9.11"

        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    val signingKeyPath = System.getenv("SIGNING_KEY_FILE")?.trim().orEmpty()
    val signingStorePassword = System.getenv("SIGNING_STORE_PASSWORD").orEmpty()
    val signingKeyAlias = System.getenv("SIGNING_KEY_ALIAS").orEmpty()
    val signingKeyPassword = System.getenv("SIGNING_KEY_PASSWORD").orEmpty()
    val resolvedKeyFile = if (signingKeyPath.isNotEmpty()) {
        rootProject.file(signingKeyPath).takeIf { it.isFile } ?: file(signingKeyPath)
    } else {
        null
    }
    val hasReleaseSigning = resolvedKeyFile != null &&
        resolvedKeyFile.isFile &&
        signingStorePassword.isNotEmpty() &&
        signingKeyAlias.isNotEmpty() &&
        signingKeyPassword.isNotEmpty()

    signingConfigs {
        create("release") {
            if (hasReleaseSigning) {
                storeFile = resolvedKeyFile
                storePassword = signingStorePassword
                keyAlias = signingKeyAlias
                keyPassword = signingKeyPassword
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    androidResources {
        noCompress += listOf("onnx", "ort", "bin", "tflite")
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        jniLibs {
            pickFirsts += setOf("**/libonnxruntime.so", "**/libonnxruntime4j_jni.so")
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/versions/9/OSGI-INF/MANIFEST.MF"
        }
    }
}

configurations.matching { it.name.contains("UnitTest", ignoreCase = true) }.configureEach {
    exclude(group = "com.microsoft.onnxruntime", module = "onnxruntime-android")
}

dependencies {
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.aar", "*.jar"))))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)

    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.okhttp)
    implementation(libs.bouncycastle.bcprov)
    implementation(libs.zxing.core)

    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)

    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")
    implementation("com.google.mlkit:image-labeling:17.0.9")
    implementation("com.google.mlkit:digital-ink-recognition:18.1.0")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")

    debugImplementation(libs.androidx.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation("com.microsoft.onnxruntime:onnxruntime:1.20.0")
}
