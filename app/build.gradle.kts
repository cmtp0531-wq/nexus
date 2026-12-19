import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.gms.google-services")
}

// 서명 키: GitHub Actions 가 환경변수로 넘겨준다.
// 값이 없으면(로컬 빌드 등) 디버그 키로 서명해서 그대로 설치할 수 있게 한다.
val releaseStoreFile = System.getenv("NEXUS_KEYSTORE")?.takeIf { it.isNotBlank() && file(it).exists() }
// 버전은 저장소 루트의 version.properties 한 곳에서 정한다 (예: versionCode=14 -> 1.0.14).
// 이 파일이 있으면 그 값이 항상 우선이다 (CI 가 넘기는 NEXUS_VERSION_CODE 보다 앞선다).
// 파일이 없을 때만 환경변수, 그것도 없으면 14 를 쓴다.
val versionProps = Properties().apply {
    val f = rootProject.file("version.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val fileVersionCode = versionProps.getProperty("versionCode")?.trim()?.toIntOrNull()
val buildVersionCode = fileVersionCode
    ?: System.getenv("NEXUS_VERSION_CODE")?.toIntOrNull()
    ?: 14

android {
    namespace = "com.nexus.agent"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.nexus.agent"
        minSdk = 30          // AccessibilityService.takeScreenshot() 이 API 30 부터
        targetSdk = 35
        versionCode = buildVersionCode
        versionName = "1.0.$buildVersionCode"
    }

    signingConfigs {
        if (releaseStoreFile != null) {
            create("release") {
                storeFile = file(releaseStoreFile)
                storePassword = System.getenv("NEXUS_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("NEXUS_KEY_ALIAS")
                keyPassword = System.getenv("NEXUS_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (releaseStoreFile != null) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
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

    lint {
        // 개인용 사이드로드 앱이라 MANAGE_EXTERNAL_STORAGE 등 스토어 정책 경고로 빌드를 멈추지 않는다.
        checkReleaseBuilds = false
        abortOnError = false
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        resources.excludes += setOf("META-INF/AL2.0", "META-INF/LGPL2.1", "META-INF/*.kotlin_module")
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        freeCompilerArgs.addAll(
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=androidx.compose.foundation.layout.ExperimentalLayoutApi",
        )
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.08.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // 구글 로그인 + 설정·키 동기화 + 기기 간 원격 제어 (Firebase remix-nexus-personal)
    implementation(platform("com.google.firebase:firebase-bom:33.7.0"))
    implementation("com.google.firebase:firebase-auth-ktx")
    implementation("com.google.firebase:firebase-firestore-ktx")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.10.2")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
