import java.util.Properties

plugins {
    id("com.android.application")
}

val signingProps = Properties().apply {
    val propsFile = rootProject.file("local.properties")
    if (!propsFile.exists()) error("local.properties with RELAY_STORE_* signing properties is required")
    propsFile.inputStream().use { load(it) }
}

android {
    namespace = "dev.notificationrelay"
    compileSdk = 37

    defaultConfig {
        applicationId = "dev.notificationrelay"
        minSdk = 26
        targetSdk = 34
        versionCode = 4
        versionName = "2.2"
    }

    signingConfigs {
        create("release") {
            storeFile = file(
                signingProps.getProperty("RELAY_STORE_FILE")
                    ?: error("RELAY_STORE_FILE missing in local.properties")
            )
            storePassword = signingProps.getProperty("RELAY_STORE_PASSWORD")
                ?: error("RELAY_STORE_PASSWORD missing in local.properties")
            keyAlias = signingProps.getProperty("RELAY_KEY_ALIAS")
                ?: error("RELAY_KEY_ALIAS missing in local.properties")
            keyPassword = signingProps.getProperty("RELAY_KEY_PASSWORD")
                ?: error("RELAY_KEY_PASSWORD missing in local.properties")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
}
