package com.siimkinks.sqlitemagic

import com.google.devtools.ksp.gradle.KspAATask
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.attributes.Usage
import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinCompilation
import org.jetbrains.kotlin.gradle.plugin.KotlinCompilation.Companion.MAIN_COMPILATION_NAME
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import org.jetbrains.kotlin.gradle.plugin.KotlinSourceSet
import org.jetbrains.kotlin.gradle.plugin.KotlinSourceSet.Companion.COMMON_MAIN_SOURCE_SET_NAME
import org.jetbrains.kotlin.gradle.plugin.KotlinSourceSetContainer
import org.jetbrains.kotlin.gradle.plugin.KotlinTargetsContainer

internal const val SHARED_RELEASE_NAME = "release"
internal const val SHARED_SCRIPTS_PATH = "db/migrations"
private const val METADATA_KSP_TASK_NAME = "kspCommonMainKotlinMetadata"
private const val KSP_COMPILATION_NAME = "sqlitemagic"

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
    configurationName = "commonTestImplementation",
    modules = listOf("sqlitemagic-testing"),
    isEnabled = extension::configureAutomatically
  )
  project.addDependencies(
    configurationName = "kspCommonMainMetadata",
    modules = listOf("sqlitemagic-compiler"),
    isEnabled = { extension.configureAutomatically && project.kspTarget == null }
  )
  project.addGeneratedSources(
    sourceSetName = COMMON_MAIN_SOURCE_SET_NAME,
    extension = extension
  )
  project
    .extensions
    .getByType(KotlinSourceSetContainer::class.java)
    .sourceSets
    .named(COMMON_MAIN_SOURCE_SET_NAME) { it.addKspOutput(project) }
  project.afterEvaluate {
    val kspCompilation = project.createKspCompilation()
    if (kspCompilation != null) {
      project.addDependencies(
        configurationName = "ksp${kspCompilation.defaultSourceSet.name.capitalize()}",
        modules = listOf("sqlitemagic-compiler"),
        isEnabled = extension::configureAutomatically
      )
    }
    project.configureSharedDatabase(
      extension = extension,
      dependencies = when (kspCompilation) {
        null -> project.sharedDependencies()
        else -> project.configurations.getByName(kspCompilation.compileDependencyConfigurationName)
      }
    )
  }
  configureSharedMigrationTesting(
    project = project,
    extension = extension
  )
}

internal fun configureJvmModule(
  project: Project,
  extension: SqliteMagicPluginExtension
) {
  project.addDependencies(
    configurationName = "implementation",
    modules = listOf("sqlitemagic", "sqlitemagic-annotations"),
    isEnabled = extension::configureAutomatically
  )
  project.addDependencies(
    configurationName = "testImplementation",
    modules = listOf("sqlitemagic-testing"),
    isEnabled = extension::configureAutomatically
  )
  project.addDependencies(
    configurationName = "ksp",
    modules = listOf("sqlitemagic-compiler"),
    isEnabled = extension::configureAutomatically
  )
  project.addGeneratedSources(
    sourceSetName = MAIN_COMPILATION_NAME,
    extension = extension
  )
  project.afterEvaluate {
    project.configureSharedDatabase(
      extension = extension,
      dependencies = project.configurations.getByName("compileClasspath")
    )
  }
  configureSharedMigrationTesting(
    project = project,
    extension = extension
  )
}

internal val Project.jvmTargets
  get() = when (val kotlin = extensions.getByName("kotlin")) {
    is KotlinJvmExtension -> listOf(kotlin.target)
    else -> sharedTargets.filter { it.platformType == KotlinPlatformType.jvm }
  }

internal val Project.sharedKspTaskName
  get() = when (extensions.getByName("kotlin")) {
    is KotlinJvmExtension -> "kspKotlin"
    else -> findKspCompilation()
      ?.compileKotlinTaskName
      ?.replaceFirst(
        oldValue = "compile",
        newValue = "ksp"
      )
      ?: METADATA_KSP_TASK_NAME
  }

private val Project.sharedTargets
  get() = extensions
    .getByType(KotlinTargetsContainer::class.java)
    .targets

private fun Project.findKspCompilation() = sharedTargets
  .firstNotNullOfOrNull { it.compilations.findByName(KSP_COMPILATION_NAME) }

private val Project.kspTarget
  get() = when {
    sharedTargets.any { it.platformType == KotlinPlatformType.native } -> null
    else -> jvmTargets.firstOrNull()
  }

private fun Project.createKspCompilation(): KotlinCompilation<*>? = kspTarget
  ?.compilations
  ?.create(KSP_COMPILATION_NAME)
  ?.also { compilation ->
    compilation.compileTaskProvider.configure { it.enabled = false }
    val commonMain = extensions
      .getByType(KotlinSourceSetContainer::class.java)
      .sourceSets
      .getByName(COMMON_MAIN_SOURCE_SET_NAME)
    configurations
      .getByName(compilation.defaultSourceSet.implementationConfigurationName)
      .extendsFrom(
        configurations.getByName(commonMain.apiConfigurationName),
        configurations.getByName(commonMain.implementationConfigurationName),
        configurations.getByName(commonMain.compileOnlyConfigurationName)
      )
    tasks.withType(KspAATask::class.java).configureEach { task ->
      if (task.name == sharedKspTaskName) {
        task.kspConfig.sourceRoots.from(commonMain.kotlin)
      }
    }
  }

private fun Project.configureSharedDatabase(
  extension: SqliteMagicPluginExtension,
  dependencies: Configuration
) {
  configureKspArgs(extension)
  configureKspTask(
    variantName = SHARED_VARIANT_NAME,
    options = mapOf("sqlitemagic.shared" to "true"),
    dependencies = dependencies
  )
  publishSchema(SHARED_VARIANT_NAME)
  addReleaseDbTasks(
    variantName = SHARED_VARIANT_NAME,
    releaseVariant = SHARED_RELEASE_NAME,
    taskNamePart = "",
    scriptsPath = SHARED_SCRIPTS_PATH
  )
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
private fun KotlinSourceSet.addKspOutput(project: Project) {
  val outputDirectory = project.layout.buildDirectory.dir(
    project.provider {
      val sourceSetPath = project
        .findKspCompilation()
        ?.let { "${it.target.name}/${it.defaultSourceSet.name}" }
        ?: "metadata/$COMMON_MAIN_SOURCE_SET_NAME"
      "generated/ksp/$sourceSetPath/kotlin"
    }
  )
  generatedKotlin.srcDir(
    project
      .files(outputDirectory)
      .builtBy(project.kspTask(SHARED_VARIANT_NAME))
  )
}

@OptIn(ExperimentalKotlinGradlePluginApi::class)
private fun Project.addGeneratedSources(
  sourceSetName: String,
  extension: SqliteMagicPluginExtension
) {
  val embeddingTask = registerScriptEmbedding(
    taskName = "embedSqliteMagicMigrationScripts",
    variantName = SHARED_VARIANT_NAME,
    extension = extension
  )
  embeddingTask.configure { task ->
    task.releaseScripts.from(fileTree(SHARED_SCRIPTS_PATH) { it.include("*.sql") })
  }
  extensions
    .getByType(KotlinSourceSetContainer::class.java)
    .sourceSets
    .named(sourceSetName) { sourceSet ->
      sourceSet
        .generatedKotlin
        .srcDir(embeddingTask.flatMap(EmbedSqliteMagicMigrationScripts::outputDirectory))
    }
}
