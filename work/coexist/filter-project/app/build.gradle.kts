plugins {
    id("com.android.application")
    kotlin("android")
}
android {
    namespace = "dev.tongyu.bilifilter"
    compileSdk = 35
    buildFeatures { buildConfig = true }
    defaultConfig {
        applicationId = "dev.tongyu.bilifilter.coexist.settings"
        minSdk = 26
        targetSdk = 35
        versionCode = 8
        versionName = "0.2.6"
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    packaging { jniLibs.useLegacyPackaging = true }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation(project(":engine"))
    implementation("org.luckypray:dexkit:2.0.6")
    compileOnly("de.robv.android.xposed:api:82")
    testImplementation("junit:junit:4.13.2")
}
