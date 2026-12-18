plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "com.kaivoflow.feature.browser"
    compileSdk = 34
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    buildFeatures { compose = true }
}

kotlin { jvmToolchain(21) }

dependencies {
    // Self-contained on purpose: the browser only borrows the design system and its own pure rules.
    // Nothing here depends on the engine, nodes, AI or data modules, so a browser bug cannot reach them.
    implementation(project(":core:design"))
    implementation(project(":core:browser"))

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.androidx.webkit)
    implementation(libs.androidx.security.crypto)
    implementation(libs.zxing.core)
    // Converting downloads (AV1/VP9 to H.264, smaller sizes, sound only) on the phone's own encoders.
    implementation(libs.media3.transformer)
    implementation(libs.media3.effect)
    implementation(libs.media3.common)
    implementation(libs.okhttp)
    // Page monitor: background checks of watched pages.
    implementation(libs.androidx.work.runtime.ktx)
    // Optional network engine: Chrome's Cronet (HTTP/3, QUIC) from Google Play services, used through OkHttp.
    implementation(libs.cronet.play)
    implementation(libs.cronet.okhttp)
    // Torrent plugin: only the Java side is in the app; the engine (.so) is downloaded when the plugin is installed.
    implementation(libs.libtorrent4j)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    // History lives in its own small database (one insert per visit instead of rewriting a JSON file).
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    testImplementation(libs.junit)
}
