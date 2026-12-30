plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
}

android {
  namespace = "com.siimkinks.sqlitemagic.sample"
  compileSdk {
    version = release(37) {
      minorApiLevel = 2
    }
  }
  buildToolsVersion = "37.0.0"

  defaultConfig {
    applicationId = "com.siimkinks.sqlitemagic.sample"
    minSdk = 24
    targetSdk = 37
    versionCode = 1
    versionName = "1.0"
  }
  buildFeatures {
    compose = true
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
  }
  testOptions {
    unitTests.all { it.useJUnitPlatform() }
  }
}

kotlin {
  jvmToolchain(21)
}

dependencies {
  implementation(project(":shared"))
  implementation(platform(libs.compose.bom))
  implementation(libs.compose.ui)
  implementation(libs.compose.ui.tooling.preview)
  implementation(libs.compose.material3)
  implementation(libs.activity.compose)
  implementation(libs.coroutines.core)

  debugImplementation(libs.compose.ui.tooling)

  testImplementation(platform(libs.junit.bom))
  testImplementation(libs.junit.jupiter)
  testRuntimeOnly(libs.junit.platform.launcher)
}
