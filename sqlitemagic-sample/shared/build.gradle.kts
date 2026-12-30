plugins {
  alias(libs.plugins.kotlin.multiplatform)
  alias(libs.plugins.android.multiplatform.library)
  alias(libs.plugins.ksp)
  alias(libs.plugins.sqlitemagic)
}

kotlin {
  jvmToolchain(21)
  android {
    namespace = "com.siimkinks.sqlitemagic.sample.shared"
    compileSdk {
      version = release(37) {
        minorApiLevel = 2
      }
    }
    buildToolsVersion = "37.0.0"
    minSdk = 24
    withHostTest {}
  }
  listOf(iosArm64(), iosSimulatorArm64()).forEach {
    it.binaries.framework {
      baseName = "Shared"
      isStatic = true
    }
  }

  sourceSets {
    commonMain.dependencies {
      implementation(libs.coroutines.core)
      implementation(libs.sqlite.bundled)
      implementation(libs.sqlitemagic.coroutines)
    }
    getByName("androidHostTest").dependencies {
      implementation(project.dependencies.platform(libs.junit.bom))
      implementation(libs.junit.jupiter)
      implementation(libs.sqlite.bundled.jvm)
      runtimeOnly(libs.junit.platform.launcher)
    }
  }
}

tasks.withType<Test>().configureEach {
  useJUnitPlatform()
}

sqlitemagic {
  migrateDebugDatabase = false
}
