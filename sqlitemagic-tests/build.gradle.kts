plugins {
  alias(libs.plugins.android.application) apply false
  alias(libs.plugins.android.library) apply false
  alias(libs.plugins.android.multiplatform.library) apply false
  alias(libs.plugins.kotlin.android) apply false
  alias(libs.plugins.kotlin.multiplatform) apply false
  alias(libs.plugins.kotlinformat)
  alias(libs.plugins.ksp) apply false
  alias(libs.plugins.sqlitemagic) apply false
}

allprojects {
  repositories {
    mavenLocal()
    mavenCentral()
    google()
  }
}

subprojects {
  tasks.withType<Test>().configureEach {
    useJUnitPlatform()
  }
}

tasks.named<Wrapper>("wrapper") {
  gradleVersion = "9.9.4"
  distributionUrl = "https://services.gradle.org/distributions/gradle-$gradleVersion-all.zip"
}
