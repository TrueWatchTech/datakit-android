buildscript {
    providers.gradleProperty("ftPluginJar").orNull?.let { jar ->
        dependencies { classpath(files(jar)) }
    }
}

plugins {
    id("com.android.application") version "9.2.1"
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.20"
}

val testImages = providers.gradleProperty("ftPluginJar").isPresent &&
    providers.gradleProperty("instrumentComposeImages").orNull != "false"
val testSemantics = providers.gradleProperty("ftPluginJar").isPresent &&
    providers.gradleProperty("instrumentComposeSemantics").orNull == "true"
if (providers.gradleProperty("ftPluginJar").isPresent) {
    apply(plugin = "ft-plugin")
    extensions.getByName("FTExt").withGroovyBuilder {
        // This isolated consumer has no Agent. Exclude network libraries from the unrelated
        // OkHttp and URLConnection hooks without keeping the whole SDK through Agent rules.
        setProperty("ignorePackages", listOf("coil.**", "coil3.**", "okio.**", "okhttp3.**"))
        if (testImages) setProperty("instrumentComposeImages", true)
        if (testSemantics) setProperty("instrumentComposeSemantics", true)
    }
}

android {
    namespace = "com.ft.replay.r8test"
    compileSdk = 37
    defaultConfig {
        minSdk = 24
        targetSdk = 37
        buildConfigField("boolean", "INSTRUMENT_IMAGES", testImages.toString())
        buildConfigField("boolean", "INSTRUMENT_SEMANTICS", testSemantics.toString())
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName("debug")
        }
    }
}

dependencies {
    for (module in listOf("ft-session-replay-compose", "ft-session-replay", "ft-diagnostics-api")) {
        implementation(files("../../$module/build/outputs/aar/$module-release.aar"))
    }
    implementation(platform("androidx.compose:compose-bom:2026.04.01"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.core:core-ktx:1.18.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-core:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material")
    implementation("androidx.compose.material:material-icons-core")
    implementation("io.coil-kt:coil-compose-base:2.4.0")
    implementation("io.coil-kt.coil3:coil-compose-core:3.0.4")
    implementation("com.google.code.gson:gson:2.10.1")
}
