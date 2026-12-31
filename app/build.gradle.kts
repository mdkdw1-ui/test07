plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
val ksFile = file(System.getenv("KEYSTORE_PATH") ?: "release.keystore")
val hasKeystore = ksFile.exists()
android {
    namespace = "com.dsa.test07"
    compileSdk = 35
    defaultConfig { applicationId = "com.dsa.test07"; minSdk = 26; targetSdk = 35; versionCode = 109; versionName = "1.09" }
    signingConfigs { if (hasKeystore) create("release") { storeFile = ksFile; storePassword = System.getenv("KEYSTORE_PASSWORD") ?: ""; storeType = "PKCS12"; keyAlias = System.getenv("KEY_ALIAS") ?: ""; keyPassword = System.getenv("KEY_PASSWORD") ?: "" } }
    buildTypes { debug { if (hasKeystore) signingConfig = signingConfigs.getByName("release") }; release { if (hasKeystore) signingConfig = signingConfigs.getByName("release") } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies { implementation("androidx.core:core-ktx:1.13.1"); implementation("androidx.appcompat:appcompat:1.7.0") }
