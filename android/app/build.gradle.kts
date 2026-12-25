plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.google.devtools.ksp)
}

// Release signing comes from the environment, or from ~/.gradle/gradle.properties, which is
// outside this repository. Never put these values in the project's own gradle.properties.
fun signingValue(env: String, property: String): String? =
  System.getenv(env)?.takeIf { it.isNotBlank() }
    ?: providers.gradleProperty(property).orNull?.takeIf { it.isNotBlank() }

val releaseKeystorePath = signingValue("KEYSTORE_PATH", "rafiq.signing.keystore")?.trim()
val releaseStorePassword = signingValue("STORE_PASSWORD", "rafiq.signing.storePassword")
val releaseKeyPassword = signingValue("KEY_PASSWORD", "rafiq.signing.keyPassword")
val missingReleaseSigningVars = buildList {
  if (releaseKeystorePath == null) add("KEYSTORE_PATH")
  if (releaseStorePassword == null) add("STORE_PASSWORD")
  if (releaseKeyPassword == null) add("KEY_PASSWORD")
}

android {
  // The code keeps its first package name; people never see it.
  namespace = "app.rafiq"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    // Android knows the app by this ID. It can't change after 1.0 without everyone reinstalling.
    applicationId = "app.rafiqsham"
    minSdk = 29
    targetSdk = 36
    // Same version as the server (server/tests/test_version.py checks it).
    // versionCode = major * 10000 + minor * 100 + patch
    versionCode = 900
    versionName = "0.9.0"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  signingConfigs {
    if (missingReleaseSigningVars.isEmpty()) {
      create("release") {
        storeFile = file(releaseKeystorePath!!)
        storePassword = releaseStorePassword
        keyAlias = "upload"
        keyPassword = releaseKeyPassword
      }
    }
  }

  buildTypes {
    release {
      isCrunchPngs = false
      isMinifyEnabled = false
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      if (missingReleaseSigningVars.isEmpty()) {
        signingConfig = signingConfigs.getByName("release")
      }
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  sourceSets {
    // ContractFixturesTest reads the server's own fixture files, so there is no copy to go stale.
    getByName("test") { resources.directories.add(rootProject.file("../contracts/fixtures").path) }
  }
  testOptions {
    unitTests {
      isIncludeAndroidResources = true
      all { testTask ->
        val cachedM2 = file("/home/appuser/.m2/repository")
        if (cachedM2.exists()) {
          testTask.systemProperty("robolectric.offline", "true")
          testTask.systemProperty(
            "robolectric.dependency.dir",
            file("/home/appuser/.m2/repository/org/robolectric/android-all-instrumented/16-robolectric-13921718-i7").absolutePath,
          )
        }
        // Local Windows workaround: Robolectric 4.16.1 URL-encodes user.home when locating the
        // android-all jar if the path contains spaces. Point it at a flat dir of jars instead.
        // scripts/robolectric-deps.ps1 populates android/.robolectric-deps from the Maven cache.
        val offlineDeps = System.getenv("ROBOLECTRIC_DEPS_DIR")?.takeIf { it.isNotBlank() }?.let(::file)
          ?: rootProject.file(".robolectric-deps").takeIf { it.isDirectory }
        if (offlineDeps != null && offlineDeps.isDirectory) {
          testTask.systemProperty("robolectric.offline", "true")
          testTask.systemProperty("robolectric.dependency.dir", offlineDeps.absolutePath)
        }
      }
    }
  }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
}

if (missingReleaseSigningVars.isNotEmpty()) {
  logger.lifecycle(
    "RafiqSham release signing skipped: set " + missingReleaseSigningVars.joinToString(", ") +
      " to sign release builds (debug builds and tests are unaffected).",
  )
}

ksp {
  arg("room.schemaLocation", "$projectDir/schemas")
}

// Some unused dependencies are commented out below instead of being removed.
// This makes it easy to add them back in the future if needed.
dependencies {
  implementation(platform(libs.androidx.compose.bom))
  // implementation(libs.accompanist.permissions)
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.camera.camera2)
  implementation(libs.androidx.camera.core)
  implementation(libs.androidx.camera.lifecycle)
  implementation(libs.androidx.camera.view)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.appcompat)
  implementation(libs.androidx.biometric)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.process)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.navigation.compose)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  implementation(libs.androidx.work.runtime.ktx)
  // implementation(libs.coil.compose)
  // implementation(libs.converter.moshi)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.kotlinx.serialization.json)
  // implementation(libs.logging.interceptor)
  // implementation(libs.moshi.kotlin)
  implementation(libs.okhttp)
  implementation(libs.unifiedpush.connector)
    implementation(libs.unifiedpush.embedded.fcm)
  implementation(libs.zxing.core)
  // implementation(libs.play.services.location)
  // implementation(libs.retrofit)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.okhttp.mockwebserver)
  testImplementation(libs.robolectric)
  testImplementation(libs.androidx.work.testing)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
  "ksp"(libs.androidx.room.compiler)
  // "ksp"(libs.moshi.kotlin.codegen)
}
