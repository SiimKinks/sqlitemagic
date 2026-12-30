plugins {
  alias(libs.plugins.android.library)
  alias(libs.plugins.ksp)
  alias(libs.plugins.sqlitemagic)
}

val javaVersion = JavaVersion.toVersion(
  libs.versions.java.version.get()
)

android {
  namespace = "com.siimkinks.sqlitemagic.runtime.fixture.submodule"
  compileSdk = libs.versions.android.compile.sdk.get().toInt()
  buildToolsVersion = libs.versions.android.build.tools.get()

  defaultConfig {
    minSdk = libs.versions.android.min.sdk.get().toInt()
  }

  compileOptions {
    sourceCompatibility = javaVersion
    targetCompatibility = javaVersion
  }
}

sqlitemagic {
  publicKotlinExtensionFunctions = true
}

dependencies {
  testCompileOnly(libs.sqlitemagic.annotations)
  testImplementation(libs.android.sqlite.bundled.jvm)
  testImplementation(platform(libs.junit.bom))
  testImplementation(libs.junit.jupiter)
  testImplementation(libs.truth)
  testRuntimeOnly(libs.junit.platform.launcher)
  kspTest(libs.sqlitemagic.compiler)
}
