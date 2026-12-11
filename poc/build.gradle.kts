plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.simrelay.poc"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.simrelay.poc"
        minSdk = 30
        targetSdk = 36
        versionCode = 4
        versionName = "0.2.2-poc"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // SOLO PER TEST: firmata con la chiave di debug. Per la distribuzione creare un
            // keystore dedicato (vedi README) e non committarlo.
            signingConfig = signingConfigs.getByName("debug")
        }
        // Build di collaudo: identica alla release (R8, risorse ridotte) + ricevitore dei comandi
        // di test via ADB. Usata dagli script E2E. Mai da distribuire.
        create("e2e") {
            initWith(getByName("release"))
            matchingFallbacks += listOf("release")
            proguardFile("proguard-e2e.pro")
            isDebuggable = true // consente run-as per leggere il registro eventi dagli script
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    sourceSets {
        getByName("e2e") {
            java.srcDir("src/debug/java")
            manifest.srcFile("src/debug/AndroidManifest.xml")
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
        unitTests.all { test ->
            test.maxHeapSize = "3g"
            test.systemProperty("robolectric.logging", "stdout")
            test.systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2")
            test.systemProperty("robolectric.dependency.repo.id", "google-maven-central-mirror")
        }
    }
    lint { abortOnError = false }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":privileged"))
    implementation(libs.shizuku.provider)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit)
    testImplementation(libs.json)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.test.espresso.core)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
}
