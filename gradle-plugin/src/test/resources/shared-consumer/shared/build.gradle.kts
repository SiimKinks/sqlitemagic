plugins {
  alias(libs.plugins.kotlin.multiplatform)
  alias(libs.plugins.android.multiplatform.library)
  alias(libs.plugins.ksp)
  alias(libs.plugins.sqlitemagic)
}

kotlin {
  android {
    namespace = "com.siimkinks.shared.database"
    compileSdk = libs.versions.android.compile.sdk.get().toInt()
    minSdk = libs.versions.android.min.sdk.get().toInt()
    withHostTest {}
  }
  iosArm64()
  iosSimulatorArm64()

  sourceSets {
    commonMain.dependencies {
      api(project(":feature"))
    }
    getByName("androidHostTest").dependencies {
      implementation(project.dependencies.platform(libs.junit.bom))
      implementation(libs.android.sqlite.bundled.jvm)
      implementation(libs.junit.jupiter)
      implementation(libs.truth)
      runtimeOnly(libs.junit.platform.launcher)
    }
  }
}

tasks.withType<Test>().configureEach {
  useJUnitPlatform()
}
