plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.elymbot.android.plugins.qq"
    compileSdk = libs.versions.android.compileSdk.get().toInt()
    buildToolsVersion = libs.versions.android.buildTools.get()

    defaultConfig {
        minSdk = libs.versions.android.minSdk.get().toInt()
    }

    compileOptions {
        sourceCompatibility = JavaVersion.toVersion(libs.versions.jdk.get())
        targetCompatibility = JavaVersion.toVersion(libs.versions.jdk.get())
    }
}

dependencies {
    // The host owns Core and coroutine classes at runtime; a signed plugin must not bundle them.
    compileOnly(project(":core"))
    compileOnly(libs.kotlinx.coroutines.core)
    compileOnly(libs.kotlinx.serialization.json)

    // Match the ON-04 rootfs extractor; these runtime classes must be merged into the signed plugin DEX.
    implementation(libs.commons.compress)
    implementation(libs.xz)
    implementation(libs.zxing.core)

    testImplementation(project(":core"))
    testImplementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
}

apply(from = rootProject.file("gradle/plugin-dex.gradle.kts"))
