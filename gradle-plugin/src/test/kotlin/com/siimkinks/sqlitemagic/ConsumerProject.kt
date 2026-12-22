package com.siimkinks.sqlitemagic

import java.io.File
import java.util.Properties

internal fun findRepository() = generateSequence(
  seed = File(System.getProperty("user.dir")),
  nextFunction = File::getParentFile
)
  .first { it.resolve("sqlitemagic-tests/settings.gradle.kts").isFile }

internal fun copyConsumer(
  source: File,
  destination: File
) {
  check(destination.mkdirs())
  source.walkTopDown()
    .onEnter { it.name !in setOf("build", ".gradle", ".kotlin", "db", "migration-testing") }
    .filter(File::isFile)
    .filterNot { it.name == "local.properties" }
    .forEach { file ->
      val target = destination.resolve(file.relativeTo(source).path)
      check(target.parentFile.isDirectory || target.parentFile.mkdirs())
      file.copyTo(target)
    }
}

internal fun configureSdk(
  repository: File,
  original: File,
  project: File
) {
  val environmentLocations = listOf("ANDROID_HOME", "ANDROID_SDK_ROOT")
    .mapNotNull(System::getenv)
    .map(::File)
  val configuredLocations = listOf(original.resolve("local.properties"), repository.resolve("local.properties"))
    .filter(File::isFile)
    .mapNotNull { file ->
      val properties = Properties().apply {
        file.inputStream()
          .use(::load)
      }
      properties
        .getProperty("sdk.dir")
        ?.let { value -> File(value).takeIf(File::isAbsolute) ?: file.parentFile.resolve(value) }
    }
  val sdk = (environmentLocations + configuredLocations).firstOrNull(File::isDirectory)
    ?: error(
      "The real consumer integration fixture requires the configured Android SDK. Set ANDROID_HOME or " +
          "ANDROID_SDK_ROOT, or sdk.dir in sqlitemagic-tests/local.properties or repository/local.properties."
    )
  val properties = Properties().apply { setProperty("sdk.dir", sdk.canonicalPath) }
  project
    .resolve("local.properties")
    .outputStream()
    .use { properties.store(it, "SDK location for the isolated consumer integration fixture") }
}
