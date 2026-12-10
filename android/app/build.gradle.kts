plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

fun env(name: String, def: String = "") = System.getenv(name)?.takeIf { it.isNotBlank() } ?: def
val appVersion = env("IFBBB_VERSION", "0.0.0-dev")
val vParts = appVersion.substringBefore("-").split(".").map { it.toIntOrNull() ?: 0 } + listOf(0, 0, 0)
val appVersionCode = maxOf(1, vParts[0] * 10000 + vParts[1] * 100 + vParts[2])

android {
    namespace = "com.ibfix.ifbbb"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.ibfix.ifbbb"
        minSdk = 29
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersion
        buildConfigField("String", "IFBBB_KEY", "\"${env("IFBBB_KEY")}\"")
        buildConfigField("String", "RULES_TOPIC", "\"${env("IFBBB_RULES_TOPIC")}\"")
        buildConfigField("String", "EVENTS_TOPIC", "\"${env("IFBBB_EVENTS_TOPIC")}\"")
        buildConfigField("String", "GITHUB_REPO", "\"israelb014/ifbbb\"")
    }
    signingConfigs {
        create("release") {
            val ks = env("ANDROID_KEYSTORE_PATH")
            if (ks.isNotEmpty()) {
                storeFile = file(ks)
                storePassword = env("ANDROID_KEYSTORE_PASSWORD")
                keyAlias = env("ANDROID_KEY_ALIAS", "ifbbb")
                keyPassword = env("ANDROID_KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            if (env("ANDROID_KEYSTORE_PATH").isNotEmpty()) signingConfig = signingConfigs.getByName("release")
            else signingConfig = signingConfigs.getByName("debug")
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    sourceSets["main"].assets.srcDirs("src/main/assets", "../../shared-assets-gen")
    packaging { resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" } }
}

// Copy the shared catalog/icons/templates/font into generated assets + font res.
val syncShared by tasks.registering(Copy::class) {
    from("../../shared") { include("catalog.json", "icons.json", "templates.json") }
    into("../../shared-assets-gen")
}
val syncFont by tasks.registering(Copy::class) {
    from("../../shared/fonts/Heebo-Variable.ttf")
    rename { "heebo.ttf" }
    into("src/main/res/font")
}
tasks.named("preBuild") { dependsOn(syncShared, syncFont) }

dependencies {
    val bom = platform("androidx.compose:compose-bom:2025.12.01")
    implementation(bom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.animation:animation")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-service:2.9.4")
    implementation("androidx.navigation:navigation-compose:2.9.5")
    implementation("androidx.room:room-runtime:2.8.3")
    implementation("androidx.room:room-ktx:2.8.3")
    ksp("androidx.room:room-compiler:2.8.3")
    implementation("androidx.work:work-runtime-ktx:2.10.5")
    implementation("androidx.glance:glance-appwidget:1.1.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.osmdroid:osmdroid-android:6.1.20")
    implementation("com.google.zxing:core:3.5.3")
    testImplementation("junit:junit:4.13.2")
}
