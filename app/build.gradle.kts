plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "pt.ul.fc.ppc.parallelbench"
    compileSdk = 36

    defaultConfig {
        applicationId = "pt.ul.fc.ppc.parallelbench"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1-checkin"
    }

    buildTypes {
        // Medições finais: usar a variante "release" (não debuggable).
        // É assinada com a chave de debug só para poder ser instalada diretamente pelo Android Studio.
        release {
            isMinifyEnabled = false
            isDebuggable = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions {
        jvmTarget = "11"
    }
}

dependencies {
    implementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit)
}
