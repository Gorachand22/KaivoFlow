plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    // Android-free on purpose: every browser decision (what a URL means, what is media, what is an ad,
    // how tabs change) lives here and is unit-tested on the JVM. The Android side only adapts.
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
}

tasks.withType<Test> { useJUnit() }
