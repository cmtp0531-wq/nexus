import java.io.File
import java.net.URI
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
// 버전은 저장소 루트의 version.properties 한 곳에서 정한다 (예: versionCode=19 -> 1.0.19).
// 이 파일이 있으면 그 값이 항상 우선이다 (CI 가 넘기는 NEXUS_VERSION_CODE 보다 앞선다).
// 파일이 없을 때만 환경변수, 그것도 없으면 16 를 쓴다.
val versionProps = Properties().apply {
    val f = rootProject.file("version.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val fileVersionCode = versionProps.getProperty("versionCode")?.trim()?.toIntOrNull()
val buildVersionCode = fileVersionCode
    ?: System.getenv("NEXUS_VERSION_CODE")?.toIntOrNull()
    ?: 17

android {
    namespace = "com.nexus.agent"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.nexus.agent"
        minSdk = 30          // AccessibilityService.takeScreenshot() 이 API 30 부터
        targetSdk = 35
        versionCode = buildVersionCode
        versionName = "1.0.$buildVersionCode"
        // 1.0.25 — APK 용량 슬림화: 에뮬레이터용 x86/x86_64 네이티브 라이브러리를 제외하고 실제 태블릿·폰용 ABI만 넣는다
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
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

    // 1.0.69 — MobileFaceNet TFLite 모델(assets/mobilefacenet.tflite, 5.2MB)을 압축 없이 APK 에 그대로 넣는다.
    //  (압축되면 AssetManager.openFd 로 바로 mmap 할 수 없다 · Interpreter 가 파일을 직접 매핑)
    // 1.0.85 — MediaPipe FaceLandmarker 모델(assets/face_landmarker.task, 3.7MB · 블렌드셰이프+홍채 468~477)도
    //  압축 없이 그대로 넣어 mmap 으로 바로 읽게 한다.
    androidResources {
        noCompress += listOf("tflite", "task")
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

// 1.0.94 — 정적 분석(Android Lint): CI 의 'NEXUS APK 빌드' 는 assembleRelease 만 실행하므로
// 릴리스 APK 빌드에 :app:lintDebug 를 연결해 GitHub Actions 가 워크플로 수정 없이도 Lint 를 돌린다.
tasks.matching { it.name == "assembleRelease" }.configureEach {
    dependsOn("lintDebug")
}

tasks.named("preBuild") {
    dependsOn(downloadSherpaOnnxAar)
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

// 1.0.42 — 오프라인 한국어 신경망 TTS (Sherpa-ONNX v2.0.4 · Supertonic-3 다중 화자)
//  공식 GitHub Release 의 Android AAR(58MB)에는 arm64-v8a·armeabi-v7a 용 onnxruntime·sherpa-onnx JNI 가 들어 있다.
//  저장소에 바이너리를 커밋하지 않고, 빌드할 때 한 번만 내려받아 app/build/sherpa/ 에 캐시한다.
//  (JitPack 의 com.github.k2-fsa:sherpa-onnx 는 데스크톱 JVM 용이라 Android AAR 가 없다 — 실측 확인 후 GitHub Release 직받기로 연결)
val sherpaOnnxAar = layout.buildDirectory.file("sherpa/sherpa-onnx-2.0.4.aar")
val sherpaOnnxUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/sherpa-onnx-2.0.4.aar"
val downloadSherpaOnnxAar = tasks.register("downloadSherpaOnnxAar") {
    description = "Sherpa-ONNX Android AAR(오프라인 신경망 TTS 엔진) 준비"
    outputs.file(sherpaOnnxAar)
    doLast {
        val f = sherpaOnnxAar.get().asFile
        val minBytes = 50L * 1024L * 1024L
        if (!f.isFile || f.length() < minBytes) {
            f.parentFile.mkdirs()
            val part = File(f.parentFile, f.name + ".part")
            println("Downloading sherpa-onnx AAR from $sherpaOnnxUrl")
            URI(sherpaOnnxUrl).toURL().openConnection().apply {
                connectTimeout = 30_000
                readTimeout = 120_000
                setRequestProperty("User-Agent", "NOX-Android-Build")
            }.getInputStream().use { input ->
                part.outputStream().use { out -> input.copyTo(out, 256 * 1024) }
            }
            if (part.length() < minBytes) throw GradleException("sherpa-onnx AAR download failed (${part.length()} bytes)")
            if (f.exists()) f.delete()
            if (!part.renameTo(f)) throw GradleException("sherpa-onnx AAR 저장 실패")
        }
    }
}

// 1.0.94 — Android Lint(:app:lintDebug)가 androidTest classpath 를 해석할 때 오프라인 캐시에 없는
// androidx.exifinterface:exifinterface:1.0.0 (mlkit 전이 의존)을 찾다가 실패하지 않도록,
// 메인 클래스패스가 이미 버전 충돌 해소로 쓰고 있는 캐시된 1.3.2 로 고정한다.
configurations.configureEach {
    resolutionStrategy {
        force("androidx.exifinterface:exifinterface:1.3.2")
    }
}

dependencies {
    // 1.0.42 — 오프라인 신경망 TTS 엔진 (Sherpa-ONNX Android AAR)
    implementation(files(sherpaOnnxAar).builtBy(downloadSherpaOnnxAar))
    // 1.0.42 — 모델 .tar.bz2 압축 해제 (BZip2CompressorInputStream · TarArchiveInputStream)
    implementation("org.apache.commons:commons-compress:1.27.1")

    implementation(platform("androidx.compose:compose-bom:2025.08.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.2")
    implementation("androidx.camera:camera-core:1.4.2")
    implementation("androidx.camera:camera-camera2:1.4.2")
    implementation("androidx.camera:camera-lifecycle:1.4.2")
    implementation("androidx.camera:camera-view:1.4.2")
    implementation("com.google.mlkit:image-labeling:17.0.9")
    implementation("com.google.mlkit:face-detection:16.1.7")
    // 1.0.122 — 진짜 온디바이스 한글·영어 OCR (ML Kit · 모델 내장 · 오프라인 · Play Services 불필요)
    implementation("com.google.mlkit:text-recognition-korean:16.0.1")
    // 1.0.69 — 온디바이스 딥러닝 얼굴 임베딩(MobileFaceNet TFLite · 112×112 RGB → 192차원)
    implementation("org.tensorflow:tensorflow-lite:2.16.1")
    // CameraX ProcessCameraProvider 가 돌려주는 ListenableFuture 를 Kotlin 컴파일 시점에 읽기 위해 필요
    // (런타임에는 이미 grpc-android 를 통해 같은 버전 32.1.3-android 가 들어온다)
    implementation("com.google.guava:guava:32.1.3-android")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // 1.0.41 — 얼굴인식 · 생체인증 앱 잠금 (BiometricPrompt · FragmentActivity)
    implementation("androidx.biometric:biometric:1.1.0")

    // 1.0.40 — 온디바이스 로컬 AI (MediaPipe LLM Inference · .task 모델을 API 키·인터넷 없이 실행)
    implementation("com.google.mediapipe:tasks-genai:0.10.35")
    // 1.0.85 — 시선 마우스: MediaPipe FaceLandmarker (얼굴 478 랜드마크 + 홍채 468~477 + eyeBlink 블렌드셰이프)
    implementation("com.google.mediapipe:tasks-vision:0.10.35")
    // 1.0.52 — .litertlm 모델(Gemma 4 등)은 전용 엔진으로 실행한다.
    //  2026-12-14 에 바뀐 Gemma 4 파일은 0.18 이하에서 열리지 않고, 0.20 부터는 JDK 25 클래스라 0.19.1 을 쓴다
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.19.1")

    // 구글 로그인 + 설정·키 동기화 + 기기 간 원격 제어 (Firebase remix-nexus-personal)
    implementation(platform("com.google.firebase:firebase-bom:33.7.0"))
    implementation("com.google.firebase:firebase-auth-ktx")
    implementation("com.google.firebase:firebase-firestore-ktx")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.10.2")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
