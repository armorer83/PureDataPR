plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "ru.puredata.tonedetector"
    compileSdk = 34

    defaultConfig {
        applicationId = "ru.puredata.tonedetector"
        minSdk = 33
        targetSdk = 33
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        jniLibs {
            // libpd грузит extra (fiddle~) через dlopen с файловой системы, не из APK.
            useLegacyPackaging = true
        }
    }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("androidx.core:core-ktx:1.12.0")
    // Правило проекта указывает org.puredata.android:pd-core.
    // На Maven Central этот groupId недоступен; используется актуальная публикация той же библиотеки.
    implementation("io.github.libpd.android:pd-core:1.2.1-rc6")
}
