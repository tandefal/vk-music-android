plugins {
    id("com.android.application") version "8.13.2"
    id("org.jetbrains.kotlin.android") version "2.2.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.21"
}

val releaseRepository = providers.gradleProperty("vkReleaseRepository").orElse("tandefal/vk-music-android").get()
require(releaseRepository.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")))

android {
    namespace = "local.vkprototype"
    compileSdk = 36

    defaultConfig {
        applicationId = "local.vkprototype"
        minSdk = 26
        targetSdk = 36
        versionCode = 26
        versionName = "0.7.0"
        testInstrumentationRunner = "local.vkprototype.YouTubeInstrumentation"
        buildConfigField("String", "RELEASE_REPOSITORY", "\"$releaseRepository\"")
    }

    signingConfigs {
        getByName("debug") {
            // A container build starts with an empty home and a new random key; a local key keeps test builds installable over each other.
            file("debug.keystore").takeIf { it.isFile }?.let { storeFile = it }
        }
    }

    buildTypes {
        debug {
            // Lets a test build sit next to the signed release on the same phone.
            applicationIdSuffix = ".debug"
        }
    }

    packaging { jniLibs { useLegacyPackaging = true; keepDebugSymbols += "**/libbyedpi.so" } }
    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp-android:5.3.2")
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    // Tracks VK gives only as HLS or a DASH stream in parts: the player picks these up by the link's type.
    implementation("androidx.media3:media3-exoplayer-hls:1.8.0")
    implementation("androidx.media3:media3-exoplayer-dash:1.8.0")
    // The media browser of Android Auto: the platform one has no search, which the car asks through this library.
    implementation("androidx.media:media:1.7.0")
    implementation(platform("androidx.compose:compose-bom:2025.12.00"))
    implementation("androidx.activity:activity-compose:1.12.2")
    implementation("androidx.webkit:webkit:1.16.0")
    implementation("androidx.datastore:datastore-preferences:1.2.0")
    implementation("androidx.compose.material3:material3")
    // Background blur of the glass panes: Compose has no blur of what lies behind a layout. Haze 2 needs Compose 1.12.
    implementation("dev.chrisbanes.haze:haze:1.7.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
