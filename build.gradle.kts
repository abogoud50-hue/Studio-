plugins {
    id("com.android.application") version "8.7.3"
    id("org.jetbrains.kotlin.android") version "2.0.21"
}
file("room.json").copyTo(file("src/main/resources/room.json"), overwrite = true)
file("room.glb").copyTo(file("src/main/assets/room.glb"), overwrite = true)
file("anim.bin").copyTo(file("src/main/assets/anim.bin"), overwrite = true)

android {
    namespace = "com.studio.virtual"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.studio.virtual"
        minSdk = 29
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }
    androidResources { noCompress += listOf("task", "glb") }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("com.google.android.filament:filament-android:1.56.0")
    implementation("com.google.android.filament:gltfio-android:1.56.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.camera:camera-camera2:1.4.1")
    implementation("androidx.camera:camera-lifecycle:1.4.1")
    implementation("com.google.mediapipe:tasks-vision:0.10.29")
}

val poseModel = file("src/main/assets/pose_landmarker_full.task")
if (!poseModel.exists()) {
    poseModel.parentFile.mkdirs()
    uri("https://storage.googleapis.com/mediapipe-models/pose_landmarker/pose_landmarker_full/float16/1/pose_landmarker_full.task")
        .toURL().openStream().use { input -> poseModel.outputStream().use { input.copyTo(it) } }
}
