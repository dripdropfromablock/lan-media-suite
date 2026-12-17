import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val releaseKeystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}

android {
    namespace = "com.local.mediaplayer"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.local.mediaplayer"
        minSdk = 24
        targetSdk = 37
        versionCode = 4
        versionName = "0.3.0-alpha"
    }

    signingConfigs {
        create("release") {
            val storePath = System.getenv("ANDROID_KEYSTORE_PATH")
                ?: releaseKeystoreProps.getProperty("storeFile")
            if (!storePath.isNullOrBlank() && rootProject.file(storePath).isFile) {
                storeFile = rootProject.file(storePath)
                storePassword = System.getenv("ANDROID_KEYSTORE_PASS")
                    ?: releaseKeystoreProps.getProperty("storePassword")
                keyAlias = System.getenv("ANDROID_KEY_ALIAS")
                    ?: releaseKeystoreProps.getProperty("keyAlias")
                keyPassword = System.getenv("ANDROID_KEY_PASS")
                    ?: releaseKeystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            val relCfg = signingConfigs.getByName("release")
            signingConfig = if (relCfg.storeFile != null) relCfg else signingConfigs.getByName("debug")
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**", "com.local.**")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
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

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.ui)
    implementation("com.google.zxing:core:3.5.3")
    testImplementation(libs.junit)
    testImplementation("org.json:json:20240303")
}
