plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "com.kaivoflow.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.kaivoflow.app"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"
        resourceConfigurations += listOf("en")
        vectorDrawables.useSupportLibrary = true
    }

    // Distribution flavours (docs/specs/P2-always-on-engine.md 3.12 and 9). Build-time switch, not a runtime toggle.
    // sideload: owner's APK, declares USE_EXACT_ALARM and SCHEDULE_EXACT_ALARM.
    // play: store-bound build, declares only SCHEDULE_EXACT_ALARM (the user grants it).
    flavorDimensions += "distribution"
    productFlavors {
        create("sideload") { dimension = "distribution" }
        create("play") { dimension = "distribution" }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // Real phones are ARM; the x86 builds of native libraries (QuickJS) only serve emulators, which use debug.
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        // Pillar 1: 16 KB page-size devices. Uncompressed native libs are required so the loader
        // can mmap them at 16 KB-aligned offsets. (Not valid inside a buildType block.)
        jniLibs { useLegacyPackaging = false }
        resources.excludes += setOf(
            "/META-INF/{AL2.0,LGPL2.1}",
            "/META-INF/DEPENDENCIES",
            "META-INF/*.kotlin_module",
        )
    }

    androidResources {
        // Keeps release builds small; every string still ships in values/strings.xml.
        generateLocaleConfig = false
    }

    testOptions {
        unitTests.isIncludeAndroidResources = false
    }
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        freeCompilerArgs.addAll(
            "-opt-in=kotlin.RequiresOptIn",
            "-opt-in=androidx.compose.foundation.ExperimentalFoundationApi",
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
        )
    }
}

dependencies {
    implementation(project(":core:design"))
    implementation(project(":core:model"))
    implementation(project(":core:engine"))
    implementation(project(":core:expressions"))
    implementation(project(":core:ai"))
    implementation(project(":core:nodes"))
    implementation(project(":core:data"))
    implementation(project(":core:network"))
    implementation(project(":core:work"))
    implementation(project(":feature:canvas"))
    implementation(project(":feature:flows"))
    implementation(project(":feature:settings"))
    implementation(project(":feature:permissions"))
    implementation(project(":feature:browser"))
    implementation(project(":feature:rpa"))
    // RpaBrowserBridge: connects the RPA's Browser automation to the browser engine (the two features stay apart).
    implementation(project(":core:rpa"))
    implementation(project(":core:browser"))

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.ktor.client.okhttp)
    implementation(files("$rootDir/libs/quickjs-android-1.0.18.aar"))

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
