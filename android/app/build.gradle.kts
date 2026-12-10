plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.cfmoto.carwithin"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.cfmoto.carwithin"
        minSdk = 26
        targetSdk = 36
        versionCode = 8
        versionName = "1.3.1-samsung"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // 使用项目自带的固定 debug keystore（CI 由 debug.keystore.b64 解码生成），
    // 使每次构建签名一致、可覆盖安装。文件不存在时回退到 AGP 默认调试签名。
    signingConfigs {
        getByName("debug") {
            val ks = file("debug.keystore")
            if (ks.exists()) {
                storeFile = ks
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        debug {
            // 春风专用版：开启 R8 代码压缩与资源精简，显著减小安装包体积。
            optimization { enable = true }
            isShrinkResources = true
        }
        release {
            optimization {
                enable = true
            }
            isShrinkResources = true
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
}

dependencies {
    // MapLibre Native Android
    implementation("org.maplibre.gl:android-sdk:11.13.5")

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material:material-icons-core:1.7.8")
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
