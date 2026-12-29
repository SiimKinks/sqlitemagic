plugins {
  alias(libs.plugins.kotlin.multiplatform)
  alias(libs.plugins.android.multiplatform.library)
  alias(libs.plugins.ksp)
  alias(libs.plugins.sqlitemagic)
}

kotlin {
  android {
    namespace = "com.siimkinks.shared.catalog"
    compileSdk = libs.versions.android.compile.sdk.get().toInt()
    minSdk = libs.versions.android.min.sdk.get().toInt()
  }
  iosArm64()
  iosSimulatorArm64()
}

sqlitemagic {
  publicKotlinExtensionFunctions = true
}
