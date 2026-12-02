import java.io.StringReader
import java.util.Properties

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
  alias(libs.plugins.kotlin.serialization)
}

// Priority: CLI/Gradle property (-P) -> android/local.properties (untracked) -> default.
val localSignInProperties = Properties().apply {
  providers.fileContents(rootProject.layout.projectDirectory.file("local.properties")).asText.orNull
    ?.let { text -> load(StringReader(text)) }
}
fun signInProperty(name: String): String? =
  providers.gradleProperty(name).orNull ?: localSignInProperties.getProperty(name)?.trim()
val googleSignInRequested = signInProperty("googleSignInConfigured")
  ?.let { value -> value.toBooleanStrictOrNull() ?: error("googleSignInConfigured must be true or false") }
  ?: false
val googleWebClientId = signInProperty("googleWebClientId").orEmpty().trim().let { raw ->
  val suffix = ".apps.googleusercontent.com"
  val doubled = suffix + suffix
  var cleaned = raw
  while (cleaned.endsWith(doubled, ignoreCase = true)) {
    cleaned = cleaned.dropLast(suffix.length)
  }
  cleaned
}
val googleSignInConfigured = googleSignInRequested && googleWebClientId.isNotBlank()

android {
  namespace = "com.lowtube.android"
  compileSdk = 36
  ndkVersion = "28.2.13676358"
  defaultConfig {
    applicationId = "com.lowtube.android"
    minSdk = 23
    targetSdk = 36
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86_64") }
    versionCode = 138
    versionName = "0.1.137-android-dev"
    resValue("bool", "google_sign_in_configured", googleSignInConfigured.toString())
    resValue("string", "google_web_client_id", googleWebClientId)
  }

  val releaseStoreFile = signInProperty("releaseStoreFile")?.takeIf { it.isNotBlank() }
  val releaseStorePassword = signInProperty("releaseStorePassword")?.takeIf { it.isNotBlank() }
  val releaseKeyAlias = signInProperty("releaseKeyAlias")?.takeIf { it.isNotBlank() }
  val releaseKeyPassword = signInProperty("releaseKeyPassword")?.takeIf { it.isNotBlank() }
  val hasReleaseSigning = releaseStoreFile != null &&
    releaseStorePassword != null &&
    releaseKeyAlias != null &&
    releaseKeyPassword != null

  if (hasReleaseSigning) {
    signingConfigs {
      create("release") {
        storeFile = file(releaseStoreFile!!)
        storePassword = releaseStorePassword
        keyAlias = releaseKeyAlias
        keyPassword = releaseKeyPassword
      }
    }
  }

  buildTypes {
    release {
      isMinifyEnabled = true
      isShrinkResources = true
      if (hasReleaseSigning) {
        signingConfig = signingConfigs.getByName("release")
      }
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    }
  }
  compileOptions {
    isCoreLibraryDesugaringEnabled = true
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
  }
  buildFeatures {
    compose = true
    aidl = false
    buildConfig = false
    resValues = true
    shaders = false
  }

  packaging {
    resources {
      excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
  }
  externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }
}

kotlin {
  jvmToolchain(21)
}

dependencies {
  coreLibraryDesugaring(libs.desugar.jdk.libs)
  val composeBom = platform(libs.androidx.compose.bom)
  implementation(composeBom)
  androidTestImplementation(composeBom)

  // Core Android dependencies
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.activity.compose)

  // Arch Components
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)

  // Compose
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.compose.material3)
  // Tooling
  debugImplementation(libs.androidx.compose.ui.tooling)
  // Instrumented tests
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  debugImplementation(libs.androidx.compose.ui.test.manifest)

  // Local tests: jUnit, coroutines, Android runner
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)

  // Instrumented tests: jUnit rules and runners
  androidTestImplementation(libs.androidx.test.core)
  androidTestImplementation(libs.androidx.test.ext.junit)
  androidTestImplementation(libs.androidx.test.runner)
  androidTestImplementation(libs.androidx.test.espresso.core)

  // Navigation
  implementation(libs.androidx.navigation3.ui)
  implementation(libs.androidx.navigation3.runtime)
  implementation(libs.androidx.lifecycle.viewmodel.navigation3)

  // Native Android playback; HLS support is needed for common adaptive streams.
  implementation(libs.androidx.media3.exoplayer)
  implementation(libs.androidx.media3.exoplayer.hls)
  implementation(libs.androidx.media3.exoplayer.dash)
  implementation(libs.androidx.media3.ui)
  implementation(libs.androidx.media3.session)
  implementation(libs.androidx.media3.muxer)

  implementation(libs.coil.compose)
  implementation(libs.coil.network.okhttp)
  implementation(libs.okhttp)
  implementation(libs.quickjs.kt.android)
  implementation(libs.androidx.work.runtime.ktx)
  implementation(libs.play.services.auth)
  implementation(libs.androidx.credentials)
  implementation(libs.androidx.credentials.play.services.auth)
  implementation(libs.googleid)
}
