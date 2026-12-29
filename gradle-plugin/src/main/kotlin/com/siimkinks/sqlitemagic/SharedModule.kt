package com.siimkinks.sqlitemagic

import org.gradle.api.Project
import org.gradle.api.attributes.Usage
import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import org.jetbrains.kotlin.gradle.plugin.KotlinSourceSet.Companion.COMMON_MAIN_SOURCE_SET_NAME
import org.jetbrains.kotlin.gradle.plugin.KotlinSourceSetContainer

internal const val SHARED_RELEASE_NAME = "release"
internal const val SHARED_SCRIPTS_PATH = "db/migrations"
private const val ANDROID_MULTIPLATFORM_LIBRARY_PLUGIN_ID = "com.android.kotlin.multiplatform.library"
private const val SHARED_DEBUG_SCRIPTS_PATH = "db/debug"

internal fun configureSharedModule(
  project: Project,
  extension: SqliteMagicPluginExtension
) {
  project.addDependencies(
    configurationName = "commonMainImplementation",
    modules = listOf("sqlitemagic", "sqlitemagic-annotations"),
    isEnabled = extension::configureAutomatically
  )
  project.addDependencies(
    configurationName = "kspCommonMainMetadata",
    modules = listOf("sqlitemagic-compiler"),
    isEnabled = extension::configureAutomatically
  )
  project.configureKspTask(
    variantName = SHARED_VARIANT_NAME,
    hasDebugHistory = true,
    options = mapOf("sqlitemagic.shared" to "true"),
    dependencies = project.sharedDependencies()
  )
  project.publishSchema(SHARED_VARIANT_NAME)
  project.addGeneratedSources()
  project.plugins.withId(ANDROID_MULTIPLATFORM_LIBRARY_PLUGIN_ID) {
    configureSharedMigrationTesting(
      project = project,
      extension = extension
    )
  }
  project.afterEvaluate {
    project.configureKspArgs(extension)
    project.addReleaseDbTasks(
      variantName = SHARED_VARIANT_NAME,
      releaseVariant = SHARED_RELEASE_NAME,
      taskNamePart = "",
      scriptsPath = SHARED_SCRIPTS_PATH
    )
  }
}

private fun Project.sharedDependencies() = configurations
  .resolvable("sqlitemagicSharedDependencies") { configuration ->
    configuration.extendsFrom(
      configurations.getByName("commonMainApi"),
      configurations.getByName("commonMainImplementation")
    )
    configuration.attributes { attributes ->
      attributes.attribute(
        Usage.USAGE_ATTRIBUTE,
        objects.named(Usage::class.java, "kotlin-metadata")
      )
      attributes.attribute(
        KotlinPlatformType.attribute,
        KotlinPlatformType.common
      )
    }
  }
  .get()

internal fun Project.addDependencies(
  configurationName: String,
  modules: List<String>,
  isEnabled: () -> Boolean
) = configurations
  .matching { it.name == configurationName }
  .configureEach { configuration ->
    configuration.dependencies.addAllLater(
      provider {
        when {
          isEnabled() -> modules.map { dependencies.create("com.siimkinks.sqlitemagic:$it:$PLUGIN_VERSION") }
          else -> emptyList()
        }
      }
    )
  }

@OptIn(ExperimentalKotlinGradlePluginApi::class)
private fun Project.addGeneratedSources() {
  val kspOutput = layout.buildDirectory.dir("generated/ksp/metadata/$COMMON_MAIN_SOURCE_SET_NAME/kotlin")
  val kspTask = kspTask(SHARED_VARIANT_NAME)
  val embeddingTask = tasks.register(
    "embedSqliteMagicMigrationScripts",
    EmbedSqliteMagicMigrationScripts::class.java
  ) { task ->
    task.description = "Generates the Kotlin sources that hold the migration scripts of the shared database"
    val managers = fileTree(kspOutput) { tree ->
      tree.include("com/siimkinks/sqlitemagic/SqliteMagicDatabase.kt")
    }
    task.dependsOn(kspTask)
    task.generatedDatabases.set(
      managers.elements.map { files ->
        files.map { it.asFile.nameWithoutExtension }
          .sorted()
      }
    )
    task.debugScripts.from(migrationScripts(SHARED_DEBUG_SCRIPTS_PATH).builtBy(kspTask))
    task.releaseScripts.from(migrationScripts(SHARED_SCRIPTS_PATH))
    task.outputDirectory.set(layout.buildDirectory.dir("generated/sqlitemagic/$COMMON_MAIN_SOURCE_SET_NAME/kotlin"))
  }
  val kotlin = extensions.getByName("kotlin") as KotlinSourceSetContainer
  kotlin
    .sourceSets
    .named(COMMON_MAIN_SOURCE_SET_NAME) { sourceSet ->
      sourceSet.generatedKotlin.srcDir(files(kspOutput).builtBy(kspTask))
      sourceSet.generatedKotlin.srcDir(embeddingTask.flatMap(EmbedSqliteMagicMigrationScripts::outputDirectory))
    }
}

private fun Project.migrationScripts(path: String) = fileTree(path) { it.include("*.sql") }
