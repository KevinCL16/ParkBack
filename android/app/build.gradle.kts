plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "edu.utdallas.parkback"
    compileSdk = 35
    buildToolsVersion = "35.0.0"
    defaultConfig {
        applicationId = "edu.utdallas.parkback"
        minSdk = 26
        targetSdk = 35
        versionCode = 25
        versionName = "1.0.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    sourceSets.getByName("test").resources.srcDir("../../analysis/fixtures")
    testOptions.unitTests.all { test ->
        test.systemProperty("parkback.fieldRecording", project.findProperty("fieldRecording")?.toString() ?: "")
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    // Android supplies org.json at runtime; this implementation is only for local JVM tests.
    testImplementation("org.json:json:20240303")
}
