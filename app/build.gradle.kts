import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlinx.kover") version "0.9.11"
}

// `cz bump` updates this line (see pyproject.toml). versionCode is derived so every
// semantic version bump is automatically monotonic for Android installs.
val appVersionName = "2.0.2"
val appVersionCode = appVersionName.split(".").let { parts ->
    require(parts.size >= 3) { "appVersionName must be major.minor.patch" }
    parts[0].toInt() * 10_000 + parts[1].toInt() * 100 + parts[2].toInt()
}

// Release signing: env vars (CI) take precedence over a gitignored keystore.properties
// at the repo root (local release builds). Without complete signing config the release
// APK stays unsigned; never silently fall back to the debug signing key.
val releaseSigningProperties = Properties().apply {
    val propertiesFile = rootProject.file("keystore.properties")
    if (propertiesFile.isFile) {
        propertiesFile.inputStream().use(::load)
    }
}

fun releaseSigningValue(envName: String, propertyName: String): String =
    System.getenv(envName)?.takeIf { it.isNotBlank() }
        ?: releaseSigningProperties.getProperty(propertyName).orEmpty()

val releaseKeystorePath = releaseSigningValue("ANDROID_KEYSTORE_FILE", "storeFile")
val releaseKeystorePassword = releaseSigningValue("ANDROID_KEYSTORE_PASSWORD", "storePassword")
val releaseKeyAlias = releaseSigningValue("ANDROID_KEY_ALIAS", "keyAlias")
val releaseKeyPassword = releaseSigningValue("ANDROID_KEY_PASSWORD", "keyPassword")
val releaseSigningValues = listOf(
    releaseKeystorePath,
    releaseKeystorePassword,
    releaseKeyAlias,
    releaseKeyPassword,
)
val hasAnyReleaseSigning = releaseSigningValues.any { it.isNotBlank() }
val hasReleaseSigning = releaseSigningValues.all { it.isNotBlank() } &&
    file(releaseKeystorePath).isFile
if (hasAnyReleaseSigning && !hasReleaseSigning) {
    error(
        "Release signing is incomplete or the keystore file is missing. Set " +
            "ANDROID_KEYSTORE_FILE, ANDROID_KEYSTORE_PASSWORD, ANDROID_KEY_ALIAS, and " +
            "ANDROID_KEY_PASSWORD, or all keys in keystore.properties.",
    )
}

android {
    namespace = "net.cheeseverse.shutterlink"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "net.cheeseverse.shutterlink"
        minSdk = 33
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseKeystorePath)
                storePassword = releaseKeystorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")

    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.1")
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    implementation("androidx.exifinterface:exifinterface:1.4.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.1")
    testImplementation("org.json:json:20240303")

    androidTestImplementation(platform("androidx.compose:compose-bom:2026.12.00"))
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

// JVM coverage gate for the pure protocol / client / parser layer. Android UI, foreground
// services, MediaStore and SQLite code are exercised by the emulator smoke flow instead.
kover {
    reports {
        filters {
            includes {
                classes(
                    "net.cheeseverse.shutterlink.data.camera.CaptureDateParser",
                    "net.cheeseverse.shutterlink.data.camera.LumixClient",
                    "net.cheeseverse.shutterlink.data.camera.LumixProtocol",
                    "net.cheeseverse.shutterlink.data.camera.TransferValidator",
                    "net.cheeseverse.shutterlink.data.camera.PageWindow",
                    "net.cheeseverse.shutterlink.data.camera.CameraHttpException",
                    "net.cheeseverse.shutterlink.data.camera.ProtocolException",
                    "net.cheeseverse.shutterlink.data.immich.ImmichClient*",
                    "net.cheeseverse.shutterlink.data.immich.UploadSource",
                    "net.cheeseverse.shutterlink.data.immich.ImmichAuthException",
                    "net.cheeseverse.shutterlink.data.immich.ImmichPermanentException",
                    "net.cheeseverse.shutterlink.data.immich.ImmichValidationException",
                    "net.cheeseverse.shutterlink.data.live.LiveHttpCodec*",
                    "net.cheeseverse.shutterlink.data.live.LiveProtocol*",
                )
            }
        }
        verify {
            rule {
                minBound(90)
            }
        }
    }
}
