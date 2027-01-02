import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}
// The upload key and ad IDs live outside this public repo, in ../tally-receipts-keys or wherever
// TALLY_KEYSTORE_PROPERTIES points. Without them, release builds are unsigned and use test ads.
val keys = Properties().apply {
    val f = file(System.getenv("TALLY_KEYSTORE_PROPERTIES") ?: "${rootDir.parentFile}/tally-receipts-keys/keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
android {
    namespace = "app.tally.receipts"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.smartspherical.tally"
        minSdk = 26
        targetSdk = 36
        versionCode = 8
        versionName = "1.6.2"
        // Google's public test ads. Every build uses these except a store (release) build.
        manifestPlaceholders["admobAppId"] = "ca-app-pub-3940256099942544~3347511713"
        buildConfigField("String", "AD_BANNER", "\"ca-app-pub-3940256099942544/9214589741\"")
        buildConfigField("String", "AD_INTERSTITIAL", "\"ca-app-pub-3940256099942544/1033173712\"")
    }
    signingConfigs {
        if (keys.isNotEmpty()) create("upload") {
            storeFile = file(keys.getProperty("storeFile"))
            storePassword = keys.getProperty("storePassword")
            keyAlias = keys.getProperty("keyAlias")
            keyPassword = keys.getProperty("keyPassword")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("upload")
            // Real ad IDs sit beside the upload key, so only store builds ever show live ads.
            keys.getProperty("admobAppId")?.let { manifestPlaceholders["admobAppId"] = it }
            keys.getProperty("admobBanner")?.let { buildConfigField("String", "AD_BANNER", "\"$it\"") }
            keys.getProperty("admobInterstitial")?.let { buildConfigField("String", "AD_INTERSTITIAL", "\"$it\"") }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true; buildConfig = true }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.12.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.work:work-runtime:2.10.0")
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.google.android.gms:play-services-mlkit-document-scanner:16.0.0")
    implementation("com.google.android.gms:play-services-auth:21.6.0")
    implementation("com.google.android.gms:play-services-ads:25.5.0")
    implementation("com.android.billingclient:billing:9.1.0")
    implementation("com.google.android.ump:user-messaging-platform:4.0.0")
    testImplementation("junit:junit:4.13.2")
}

// Publishing test ads breaks AdMob's rules, so a store bundle refuses to build without the real IDs.
tasks.matching { it.name == "bundleRelease" }.configureEach {
    val missing = listOf("admobAppId", "admobBanner", "admobInterstitial").filter { keys.getProperty(it).isNullOrBlank() }
    doFirst { if (missing.isNotEmpty()) throw GradleException("Add the upload key and these AdMob IDs to keystore.properties first: $missing") }
}
