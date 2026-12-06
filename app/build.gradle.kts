plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
}

// Passwords for the release key my-upload-key.jks (both files stay outside git).
// Without keystore.env debug builds use the standard Android debug key.
val keystoreEnv: Map<String, String> = rootProject.file("keystore.env").takeIf { it.exists() }
  ?.readLines()
  ?.mapNotNull { line -> line.split("=", limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }
  ?.toMap() ?: emptyMap()

android {
  namespace = "com.vecolam.dngcamera"
  compileSdk { version = release(37) }

  defaultConfig {
    applicationId = "com.vecolam.dngcamera"
    minSdk = 24
    targetSdk = 36
    // The version is changed only here (major.minor.patch); versionCode is computed from it: 1.2.3 -> 10203.
    // On release: raise versionName, fill in CHANGELOG.md, run scripts\Release.bat.
    versionName = "0.12.0"
    versionCode = versionName!!.split(".").map { it.toInt() }.let { (major, minor, patch) -> major * 10000 + minor * 100 + patch }
  }

  signingConfigs {
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
      storeFile = file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD") ?: keystoreEnv["STORE_PASSWORD"]
      keyAlias = "upload"
      keyPassword = System.getenv("KEY_PASSWORD") ?: keystoreEnv["KEY_PASSWORD"]
    }
  }

  buildTypes {
    release {
      isCrunchPngs = false
      isMinifyEnabled = false
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      signingConfig = signingConfigs.getByName("release")
    }
    debug {
      // With our own key a debug build installs over a published release and keeps the settings
      if (keystoreEnv.isNotEmpty()) signingConfig = signingConfigs.getByName("release")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures {
    compose = true
  }
  testOptions { unitTests { isIncludeAndroidResources = true } }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
}

dependencies {
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  testImplementation(libs.junit)
  testImplementation(libs.androidx.test.core)
  testImplementation(libs.robolectric)
  debugImplementation(libs.androidx.compose.ui.tooling)
}
