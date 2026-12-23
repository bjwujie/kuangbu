plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.wujie.runtrack"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.wujie.runtrack"
        minSdk = 26
        targetSdk = 35
        versionCode = 14
        versionName = "2.3"
        multiDexEnabled = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // 用 debug 密钥签名，这样 release 包能直接安装，且不带 testOnly 标记
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.amap.api:3dmap:10.0.600")
}
