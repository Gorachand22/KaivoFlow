plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    // Android-free on purpose: every RPA decision (values, %expressions%, what each action does, how a run is
    // stepped and debugged) lives here and is unit-tested on the JVM. feature:rpa only draws it and drives it.
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.zip4j)
    // Run JavaScript: the same embedded QuickJS engine as the Flow Code step. The app ships its Android build;
    // tests load the desktop build so scripts really run in unit tests.
    compileOnly(files("$rootDir/libs/quickjs-jvm-1.0.18.jar"))
    testImplementation(files("$rootDir/libs/quickjs-jvm-1.0.18.jar"))
    testImplementation(libs.junit)
}

tasks.withType<Test> { useJUnit() }
