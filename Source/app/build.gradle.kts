plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "ru.sibsiu.meshchat"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "ru.sibsiu.meshchat"
        minSdk = 29
        targetSdk = 37
        versionCode = 1
        versionName = "0.1-mvp"
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)

    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.play.services.code.scanner)
    implementation(libs.tink)
    implementation(libs.zxing.core)

    testImplementation(libs.junit)
    testImplementation(libs.json)
}
