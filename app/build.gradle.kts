import java.io.File

plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

val defaultAppVersionCode = 1
val requestedAppVersionCode = System.getenv("APP_VERSION_CODE")
    ?.toIntOrNull()
    ?.takeIf { it > 0 }
val resolvedAppVersionCode = requestedAppVersionCode
    ?.coerceAtLeast(defaultAppVersionCode)
    ?: defaultAppVersionCode
val resolvedAppVersionName = System.getenv("APP_VERSION_NAME")
    ?.takeIf { it.isNotBlank() }
    ?: "1.0"

val signingKeystorePath = System.getenv("SIGNING_KEYSTORE_PATH")
val signingKeystorePassword = System.getenv("SIGNING_KEYSTORE_PASSWORD")
val signingKeyAlias = System.getenv("SIGNING_KEY_ALIAS")
val signingKeyPassword = System.getenv("SIGNING_KEY_PASSWORD")
val stableKeystoreFile = signingKeystorePath?.takeIf { it.isNotBlank() }?.let(::File)
val hasStableDebugSigning = !signingKeystorePassword.isNullOrBlank()
    && !signingKeyAlias.isNullOrBlank()
    && !signingKeyPassword.isNullOrBlank()
    && stableKeystoreFile?.isFile == true

android {
 namespace = "com.krwifi.auto"; compileSdk = 35
 defaultConfig {
  applicationId = "com.krwifi.auto"; minSdk = 33; targetSdk = 35
  versionCode = resolvedAppVersionCode
  versionName = resolvedAppVersionName
 }
 buildFeatures { aidl = true }
 compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
 kotlinOptions { jvmTarget = "17" }

 if (hasStableDebugSigning) {
  signingConfigs.create("stableDebug") {
   storeFile = stableKeystoreFile
   storePassword = signingKeystorePassword
   keyAlias = signingKeyAlias
   keyPassword = signingKeyPassword
  }
  buildTypes.getByName("debug").signingConfig = signingConfigs.getByName("stableDebug")
 }
}
dependencies {
 implementation("dev.rikka.shizuku:api:13.1.5")
 implementation("dev.rikka.shizuku:provider:13.1.5")
}