import java.util.Properties
import org.gradle.api.GradleException

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

val localReleaseSigningPropertiesFile = rootProject.file("keystore.properties")
val localReleaseSigningProperties = localReleaseSigningPropertiesFile.takeIf { it.isFile }?.let { file ->
    runCatching {
        Properties().apply {
            file.inputStream().use { input -> load(input) }
        }
    }.getOrNull()
}
val localReleaseSigning = localReleaseSigningProperties?.let { properties ->
    val keystoreFile = properties.getProperty("storeFile")
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { rootProject.file(it) }
    val requiredProperties = listOf("storeFile", "storePassword", "keyAlias", "keyPassword")
    if (
        requiredProperties.all { propertyName -> properties.getProperty(propertyName)?.isNotBlank() == true } &&
        keystoreFile?.isFile == true
    ) {
        properties to keystoreFile
    } else {
        null
    }
}

val elymbotReleaseChannel = providers.gradleProperty("elymbotReleaseChannel")
    .orElse("stable")
    .get()
    .trim()
    .lowercase()
if (elymbotReleaseChannel !in setOf("stable", "alpha")) {
    throw GradleException("elymbotReleaseChannel must be stable or alpha.")
}
val elymbotStableBaseVersionName = providers.gradleProperty("elymbotStableBaseVersionName")
    .orElse("0.4.0")
    .get()
    .trim()
val stableVersionNamePattern = Regex("(?:0|[1-9][0-9]*)\\.(?:0|[1-9][0-9]*)\\.(?:0|[1-9][0-9]*)")
if (!stableVersionNamePattern.matches(elymbotStableBaseVersionName)) {
    throw GradleException("elymbotStableBaseVersionName must be a pure x.y.z version.")
}
val stableVersionCode = providers.gradleProperty("elymbotStableVersionCode").orElse("14").get().trim().let { value ->
    value.toIntOrNull()?.takeIf { it > 0 }
        ?: throw GradleException("elymbotStableVersionCode must be a positive integer.")
}
val stableVersionPropertiesWereSupplied = listOf(
    "elymbotStableBaseVersionName",
    "elymbotStableVersionCode",
).any { providers.gradleProperty(it).isPresent }
val elymbotAlphaBaseVersionName = providers.gradleProperty("elymbotAlphaBaseVersionName")
    .orElse("0.4.0")
    .get()
    .trim()
    .takeIf { it.isNotEmpty() && it.none(Char::isISOControl) }
    ?: throw GradleException("elymbotAlphaBaseVersionName must be non-empty and contain no control characters.")
if (!stableVersionNamePattern.matches(elymbotAlphaBaseVersionName)) {
    throw GradleException("elymbotAlphaBaseVersionName must be a pure x.y.z version.")
}
val elymbotAlphaSequence = providers.gradleProperty("elymbotAlphaSequence").orElse("5").get().trim().let { value ->
    value.toIntOrNull()?.takeIf { it > 0 }
        ?: throw GradleException("elymbotAlphaSequence must be a positive integer.")
}
val elymbotAlphaVersionCode = providers.gradleProperty("elymbotAlphaVersionCode").orElse("13").get().trim().let { value ->
    value.toIntOrNull()?.takeIf { it > 0 }
        ?: throw GradleException("elymbotAlphaVersionCode must be a positive integer.")
}
val elymbotAlphaVersionName = providers.gradleProperty("elymbotAlphaVersionName").orNull?.trim()?.let { value ->
    value.takeIf { it.isNotEmpty() && it.none(Char::isISOControl) }
        ?: throw GradleException("elymbotAlphaVersionName must be non-empty and contain no control characters.")
}
val alphaVersionPropertiesWereSupplied = listOf(
    "elymbotAlphaBaseVersionName",
    "elymbotAlphaSequence",
    "elymbotAlphaVersionCode",
    "elymbotAlphaVersionName",
).any { providers.gradleProperty(it).isPresent }
if (elymbotReleaseChannel != "alpha" && alphaVersionPropertiesWereSupplied) {
    throw GradleException("Alpha version properties require -PelymbotReleaseChannel=alpha.")
}
if (elymbotReleaseChannel != "stable" && stableVersionPropertiesWereSupplied) {
    throw GradleException("Stable version properties require -PelymbotReleaseChannel=stable.")
}

android {
    namespace = "com.elymbot.android"
    compileSdk = libs.versions.android.compileSdk.get().toInt()
    buildToolsVersion = libs.versions.android.buildTools.get()

    defaultConfig {
        applicationId = if (elymbotReleaseChannel == "alpha") {
            "com.elymbot.android.alpha"
        } else {
            "com.elymbot.android"
        }
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = libs.versions.android.targetSdk.get().toInt()
        versionCode = stableVersionCode
        versionName = elymbotStableBaseVersionName
        if (elymbotReleaseChannel == "alpha") {
            versionCode = elymbotAlphaVersionCode
            versionName = elymbotAlphaVersionName ?: "$elymbotAlphaBaseVersionName-alpha.$elymbotAlphaSequence"
            resValue("string", "app_name_alpha", "ElymBot-α")
        }
        buildConfigField("String", "RELEASE_CHANNEL", "\"$elymbotReleaseChannel\"")
        manifestPlaceholders["releaseChannel"] = elymbotReleaseChannel
        manifestPlaceholders["appLabel"] = if (elymbotReleaseChannel == "alpha") {
            "@string/app_name_alpha"
        } else {
            "@string/app_name"
        }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures {
        buildConfig = true
        compose = true
        resValues = true
    }

    signingConfigs {
        localReleaseSigning?.let { (properties, keystoreFile) ->
            create("localRelease") {
                storeFile = keystoreFile
                storePassword = properties.getProperty("storePassword")
                keyAlias = properties.getProperty("keyAlias")
                keyPassword = properties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        if (localReleaseSigning != null) {
            getByName("release") {
                signingConfig = signingConfigs.getByName("localRelease")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.toVersion(libs.versions.jdk.get())
        targetCompatibility = JavaVersion.toVersion(libs.versions.jdk.get())
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

if (localReleaseSigningPropertiesFile.isFile) {
    tasks.matching { it.name == "preReleaseBuild" }.configureEach {
        if (localReleaseSigning == null) {
            doFirst {
                throw GradleException(
                    "Release signing configuration is incomplete or its keystore file is unavailable. " +
                        "Check local keystore.properties; credential values are not shown."
                )
            }
        }
    }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.commonmark)
    implementation(libs.commonmark.gfm.tables)
    implementation(libs.commonmark.gfm.strikethrough)
    testImplementation(libs.junit)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.compose.foundation.layout)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.room.runtime)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.work.runtime.ktx)
    ksp(libs.androidx.room.compiler)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.room.testing)
    androidTestImplementation(libs.okhttp.mockwebserver3)
}
