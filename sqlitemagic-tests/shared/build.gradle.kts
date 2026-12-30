import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest

plugins {
  alias(libs.plugins.kotlin.multiplatform)
  alias(libs.plugins.android.multiplatform.library)
  alias(libs.plugins.ksp)
  alias(libs.plugins.sqlitemagic)
}

val sqliteEngine = providers
  .gradleProperty("sqliteEngine")
  .getOrElse("framework")

kotlin {
  android {
    namespace = "com.siimkinks.sqlitemagic.shared"
    compileSdk = libs.versions.android.compile.sdk.get().toInt()
    buildToolsVersion = libs.versions.android.build.tools.get()
    minSdk = libs.versions.android.min.sdk.get().toInt()
    withHostTest {
      isReturnDefaultValues = true
    }
  }
  jvm()
  iosArm64()
  iosSimulatorArm64()
  macosArm64()
  targets.withType<KotlinNativeTarget>().configureEach {
    binaries.configureEach {
      if (sqliteEngine == "framework") linkerOpts("-lsqlite3")
    }
  }

  compilerOptions {
    optIn.add("kotlin.uuid.ExperimentalUuidApi")
  }

  sourceSets {
    commonTest.dependencies {
      implementation(kotlin("test"))
      implementation(libs.coroutines.core)
      implementation(libs.sqlitemagic.coroutines)
    }
    listOf(getByName("androidHostTest"), jvmTest.get()).forEach { sourceSet ->
      sourceSet.dependencies {
        implementation(project.dependencies.platform(libs.junit.bom))
        implementation(kotlin("test-junit5"))
        implementation(libs.android.sqlite.bundled.jvm)
        implementation(libs.junit.jupiter)
        runtimeOnly(libs.junit.platform.launcher)
      }
    }
    // A binary with both libraries runs every driver on the bundled SQLite.
    appleTest {
      kotlin.srcDir("src/appleTest_$sqliteEngine/kotlin")
      dependencies {
        implementation(
          when (sqliteEngine) {
            "bundled" -> libs.android.sqlite.bundled
            else -> libs.android.sqlite.framework
          }
        )
      }
    }
  }
}

tasks.withType<KotlinNativeTest>().configureEach {
  reports.junitXml.outputLocation = layout.buildDirectory.dir("test-results/$name-$sqliteEngine")
  reports.html.outputLocation = layout.buildDirectory.dir("reports/tests/$name-$sqliteEngine")
}

// The tests upgrade databases of the committed releases, which a debug binary runs only without a debug history.
sqlitemagic {
  migrateDebugDatabase = false
}
