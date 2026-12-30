import com.android.build.api.variant.BuildConfigField
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.ksp)
  alias(libs.plugins.sqlitemagic)
}

// This runtime/compiler fixture has no published release history for migration testing.
sqlitemagic {
  migrationTesting {
    enabled = false
  }
}

val javaVersion = JavaVersion.toVersion(
  libs.versions.java.version.get()
)
val sqliteEngine = providers
  .gradleProperty("sqliteEngine")
  .getOrElse("framework")
val mockitoAgent = configurations.create("mockitoAgent")
val sqliteMagicRuntimeFriend = configurations
  .create("sqliteMagicRuntimeFriend")
  .apply {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
    attributes {
      attribute(KotlinPlatformType.attribute, KotlinPlatformType.androidJvm)
      attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_API))
      attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, "android-classes-jar")
    }
  }

android {
  namespace = "com.siimkinks.sqlitemagic"
  compileSdk = libs.versions.android.compile.sdk.get().toInt()
  buildToolsVersion = libs.versions.android.build.tools.get()

  defaultConfig {
    applicationId = "com.siimkinks.sqlitemagic"
    minSdk = libs.versions.android.min.sdk.get().toInt()
    targetSdk = libs.versions.android.target.sdk.get().toInt()
    versionCode = 1
    versionName = "1.0"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  buildTypes {
    release {
      optimization {
        enable = false
      }
    }
  }
  buildFeatures {
    buildConfig = true
  }
  sourceSets {
    getByName("debug") {
      assets.directories.add("src/migrationTest/assets")
    }
    // FTS5 models only compile into the bundled run: the framework engine has no FTS5 module.
    if (sqliteEngine == "bundled") {
      getByName("main") {
        kotlin.directories.add("src/mainBundled/kotlin")
      }
      getByName("androidTest") {
        kotlin.directories.add("src/androidTestBundled/kotlin")
      }
    }
  }
  compileOptions {
    sourceCompatibility = javaVersion
    targetCompatibility = javaVersion
  }
}

androidComponents {
  onVariants { variant ->
    variant.buildConfigFields?.putAll(
      mapOf(
        "DB_VERSION" to BuildConfigField(
          type = "int",
          value = when (variant.buildType) {
            "release" -> "2"
            else -> "3"
          },
          comment = null
        ),
        "DB_NAME" to BuildConfigField(
          type = "String",
          value = """"db.db"""",
          comment = null
        ),
        "SQLITE_ENGINE" to BuildConfigField(
          type = "String",
          value = """"$sqliteEngine"""",
          comment = null
        )
      )
    )
  }
}

dependencies {
  sqliteMagicRuntimeFriend(libs.sqlitemagic.runtime)

  implementation(project(":submodule"))
  implementation(libs.coroutines.core)
  implementation(libs.rx.java2)
  implementation(libs.rx.java3)
  implementation(libs.sqlitemagic.coroutines)
  implementation(libs.sqlitemagic.framework.driver)
  implementation(libs.android.sqlite.bundled)
  implementation(libs.sqlitemagic.rxjava2)
  implementation(libs.sqlitemagic.rxjava3)

  testImplementation(platform(libs.junit.bom))
  testImplementation(libs.junit.jupiter)
  testImplementation(libs.truth)
  testImplementation(libs.mockito.kotlin)
  testRuntimeOnly(libs.junit.platform.launcher)

  mockitoAgent(libs.mockito) {
    isTransitive = false
  }

  androidTestImplementation(libs.android.sqlite.framework)
  androidTestImplementation(libs.android.test.runner)
  androidTestImplementation(libs.junit.runner)
  androidTestImplementation(libs.truth)
  androidTestCompileOnly(libs.sqlitemagic.annotations)
  kspAndroidTest(libs.sqlitemagic.compiler)
}

tasks.withType<Test>().configureEach {
  jvmArgumentProviders.add(MockitoAgentArgumentProvider(mockitoAgent))
}

tasks
  .withType<KotlinJvmCompile>()
  .matching {
    it.name.endsWith("UnitTestKotlin") ||
        it.name.endsWith("AndroidTestKotlin")
  }
  .configureEach {
    friendPaths.from(sqliteMagicRuntimeFriend)
  }

private class MockitoAgentArgumentProvider(
  @get:Classpath val classpath: FileCollection
) : CommandLineArgumentProvider {
  override fun asArguments() = listOf("-javaagent:${classpath.singleFile.absolutePath}")
}
