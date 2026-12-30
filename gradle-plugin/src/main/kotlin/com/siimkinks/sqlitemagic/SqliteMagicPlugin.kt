package com.siimkinks.sqlitemagic

import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.attributes.BuildTypeAttr
import com.android.build.api.attributes.ProductFlavorAttr
import com.android.build.api.variant.AndroidComponentsExtension
import com.android.build.api.variant.ComponentIdentity
import com.android.build.api.variant.Variant
import com.google.devtools.ksp.gradle.KspAATask
import com.google.devtools.ksp.gradle.KspExtension
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.UnknownTaskException
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.attributes.AttributeContainer
import org.gradle.api.attributes.Usage
import org.gradle.api.file.Directory
import org.gradle.api.file.FileCollection
import org.gradle.api.file.FileSystemLocation
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.PathSensitivity
import org.jetbrains.kotlin.gradle.tasks.KotlinCompileTool
import java.io.File
import java.security.MessageDigest
import java.util.Locale

internal const val SHARED_VARIANT_NAME = "shared"
private const val DB_TASK_GROUP = "db"
private const val ANDROID_APPLICATION_PLUGIN_ID = "com.android.application"
private const val ANDROID_BASE_PLUGIN_ID = "com.android.base"
private const val KOTLIN_JVM_PLUGIN_ID = "org.jetbrains.kotlin.jvm"
private const val KOTLIN_MULTIPLATFORM_PLUGIN_ID = "org.jetbrains.kotlin.multiplatform"
private const val KSP_PLUGIN_ID = "com.google.devtools.ksp"
private const val SCHEMA_USAGE = "sqlitemagic-schema"
private const val OPTION_INCREMENTAL_STATE_DIR = "sqlitemagic.incremental.state.dir"
private const val OPTION_LIBRARIES_FINGERPRINT = "sqlitemagic.libraries.fingerprint"
private const val OPTION_STRUCTURE_INPUT_DIRS = "sqlitemagic.structure.input.dirs"
private const val OPTION_STRUCTURE_OUTPUT_DIR = "sqlitemagic.structure.output.dir"

class SqliteMagicPlugin : Plugin<Project> {
  override fun apply(project: Project) {
    val sqlitemagic = project.extensions.create(
      "sqlitemagic",
      SqliteMagicPluginExtension::class.java
    )
    registerMetadataCleanup(project)
    project.afterEvaluate {
      check(project.plugins.hasPlugin(KSP_PLUGIN_ID)) {
        "SqliteMagic KSP plugin requires '$KSP_PLUGIN_ID' in project '${project.path}'. " +
            "Apply it in that module's plugins block."
      }
    }
    project.plugins.withId(KSP_PLUGIN_ID) {
      project.plugins.withId(ANDROID_BASE_PLUGIN_ID) {
        project
          .extensions
          .getByType(AndroidComponentsExtension::class.java)
          .apply {
            project.plugins.withId(ANDROID_APPLICATION_PLUGIN_ID) {
              configureMigrationTesting(
                project = project,
                extension = sqlitemagic,
                components = this
              )
            }
            finalizeDsl {
              project.configureDependencies(sqlitemagic)
            }
            onVariants { variant ->
              val isApplication = project.plugins.hasPlugin(ANDROID_APPLICATION_PLUGIN_ID)
              project.configureKspTask(
                variantName = variant.name,
                options = mapOf("sqlitemagic.variant.debug" to variant.isDebug.toString()),
                dependencies = variant.compileConfiguration
              )
              project.publishSchema(variant.name) { attributes ->
                variant.addAttributes(
                  attributes = attributes,
                  objects = project.objects
                )
              }
              when {
                variant.isDebug -> variant.embedDebugMigrations(
                  project = project,
                  extension = sqlitemagic
                )
                isApplication -> variant.addReleaseDbTasks(project)
              }
            }
          }
      }
      project.plugins.withId(KOTLIN_MULTIPLATFORM_PLUGIN_ID) {
        configureSharedModule(
          project = project,
          extension = sqlitemagic
        )
      }
      project.plugins.withId(KOTLIN_JVM_PLUGIN_ID) {
        configureJvmModule(
          project = project,
          extension = sqlitemagic
        )
      }
    }
  }
}

internal fun Project.publishSchema(
  variantName: String,
  configureAttributes: (AttributeContainer) -> Unit = {}
) = configurations.consumable("sqlitemagic${variantName.capitalize()}Schema") { configuration ->
  configuration.attributes { attributes ->
    attributes.attribute(
      Usage.USAGE_ATTRIBUTE,
      objects.named(Usage::class.java, SCHEMA_USAGE)
    )
    configureAttributes(attributes)
  }
  configuration.outgoing.artifact(structureStagingDirectory(variantName)) { it.builtBy(kspTask(variantName)) }
}

private fun Project.submoduleSchemas(dependencies: Configuration): FileCollection = dependencies
  .incoming
  .artifactView { view ->
    view.withVariantReselection()
    view.lenient(true)
    view.componentFilter { it is ProjectComponentIdentifier }
    view.attributes.addAllLater(dependencies.attributes)
    view.attributes.attribute(
      Usage.USAGE_ATTRIBUTE,
      objects.named(Usage::class.java, SCHEMA_USAGE)
    )
  }
  .files

private fun Variant.addAttributes(attributes: AttributeContainer, objects: ObjectFactory) {
  buildType?.let { name ->
    attributes.attribute(
      BuildTypeAttr.ATTRIBUTE,
      objects.named(BuildTypeAttr::class.java, name)
    )
  }
  productFlavors.forEach { (dimension, name) ->
    attributes.attribute(
      ProductFlavorAttr.of(dimension),
      objects.named(ProductFlavorAttr::class.java, name)
    )
  }
}

internal fun Project.kspTask(variantName: String) = provider {
  val taskName = kspTaskName(variantName)
  try {
    tasks.named(taskName, KspAATask::class.java).get()
  } catch (exception: UnknownTaskException) {
    throw GradleException(
      when {
        isShared -> "SqliteMagic KSP task '$taskName' was not found in project '$path'. " +
            "A shared module needs a JVM target, or an Android target next to its iOS or macOS targets."
        else -> "SqliteMagic KSP task '$taskName' was not found for variant '$variantName' in project '$path'"
      },
      exception
    )
  }
}

private fun registerMetadataCleanup(project: Project) {
  val cleanup = project.tasks.register("cleanSqliteMagicMetadata", CleanSqliteMagicMetadata::class.java) { task ->
    task.group = DB_TASK_GROUP
    task.description = "Cleans generated metadata and KSP caches, preserving the release history"
    task.doNotTrackState("Explicitly cleans regenerable SqliteMagic and KSP metadata")
    task.databaseDirectory.set(project.layout.projectDirectory.dir("db"))
    task.buildDirectory.set(project.layout.buildDirectory)
    task.mustRunAfter(project.tasks.named("clean"))
  }
  project.tasks.withType(KspAATask::class.java).configureEach { task ->
    task.mustRunAfter(cleanup)
  }
}

private fun Project.configureDependencies(sqlitemagic: SqliteMagicPluginExtension) {
  configureKspArgs(sqlitemagic)
  if (sqlitemagic.configureAutomatically) {
    with(dependencies) {
      add("compileOnly", "com.siimkinks.sqlitemagic:sqlitemagic-annotations:$PLUGIN_VERSION")
      add("implementation", "com.siimkinks.sqlitemagic:sqlitemagic:$PLUGIN_VERSION")
      add("ksp", "com.siimkinks.sqlitemagic:sqlitemagic-compiler:$PLUGIN_VERSION")
      add("testImplementation", "com.siimkinks.sqlitemagic:sqlitemagic-testing:$PLUGIN_VERSION")
      if (plugins.hasPlugin(ANDROID_APPLICATION_PLUGIN_ID) && sqlitemagic.migrationTesting.enabled) {
        add("testImplementation", "com.siimkinks.sqlitemagic:sqlitemagic-migration-testing:$PLUGIN_VERSION")
      }
    }
  }
}

internal fun Project.configureKspArgs(sqlitemagic: SqliteMagicPluginExtension) {
  val ksp = extensions.getByType(KspExtension::class.java)
  ksp.arg("sqlitemagic.kotlin.public.extensions", sqlitemagic.publicKotlinExtensionFunctions.toString())
  if (sqlitemagic.debug) {
    ksp.arg("sqlitemagic.ksp.debug", "true")
  }
}

internal fun Project.configureKspTask(
  variantName: String,
  options: Map<String, String>,
  dependencies: Configuration
) {
  val submoduleSchemas = submoduleSchemas(dependencies)
  tasks.withType(KspAATask::class.java).configureEach { task ->
    if (task.name != kspTaskName(variantName)) return@configureEach
    val structureOutputDirectory = structureStagingDirectory(variantName)
    val cacheKeyOptions = options + ("sqlitemagic.variant.name" to variantName)
    task.kspConfig.apOptions.putAll(cacheKeyOptions)
    task.kspConfig.processorOptions.putAll(
      cacheKeyOptions + (OPTION_STRUCTURE_OUTPUT_DIR to structureOutputDirectory.absolutePath)
    )
    task.inputs
      .files(submoduleSchemas)
      .withPathSensitivity(PathSensitivity.RELATIVE)
    task.kspConfig.processorOptions.put(
      OPTION_STRUCTURE_INPUT_DIRS,
      submoduleSchemas.elements.map { directories ->
        directories.joinToString(File.pathSeparator) { it.asFile.absolutePath }
      }
    )
    task.outputs.dir(structureOutputDirectory)
    task.kspConfig.processorOptions.put(
      OPTION_INCREMENTAL_STATE_DIR,
      task.kspConfig.cachesDir.map { it.dir("sqlitemagic").asFile.absolutePath }
    )
    task.kspConfig.processorOptions.put(
      OPTION_LIBRARIES_FINGERPRINT,
      task.kspConfig.libraries.elements.map(::librariesFingerprint)
    )
  }
}

private fun Variant.embedDebugMigrations(
  project: Project,
  extension: SqliteMagicPluginExtension
) {
  val embeddingTask = project.registerScriptEmbedding(
    taskName = "embed${name.capitalize()}SqliteMagicMigrationScripts",
    variantName = name,
    extension = extension
  )
  // The variant's source sets would also feed KSP, whose output this task needs.
  val compilationTaskName = "compile${name.capitalize()}Kotlin"
  project
    .tasks
    .withType(KotlinCompileTool::class.java)
    .configureEach { task ->
      if (task.name == compilationTaskName) {
        task.source(embeddingTask.flatMap(EmbedSqliteMagicMigrationScripts::outputDirectory))
      }
    }
}

internal fun Project.registerScriptEmbedding(
  taskName: String,
  variantName: String,
  extension: SqliteMagicPluginExtension
) = tasks.register(taskName, EmbedSqliteMagicMigrationScripts::class.java) { task ->
  task.description = "Updates the debug migrations and generates the Kotlin sources with the migration scripts"
  task.dependsOn(kspTask(variantName))
  task.currentStructure.set(structureStagingDirectory(variantName).resolve("latest.struct"))
  task.variantName.set(variantName)
  task.migrateDebugDatabase.set(provider(extension::migrateDebugDatabase))
  task.databaseDirectory.set(layout.projectDirectory.dir("db"))
  task.outputDirectory.set(layout.buildDirectory.dir("generated/sqlitemagic/$variantName/kotlin"))
}

private fun librariesFingerprint(libraries: Set<FileSystemLocation>): String {
  val digest = MessageDigest.getInstance("SHA-256")
  libraries
    .flatMap { it.asFile.walk() }
    .filter(File::isFile)
    .map { "${it.path}:${it.length()}:${it.lastModified()}\n" }
    .sorted()
    .forEach { digest.update(it.toByteArray()) }
  return digest
    .digest()
    .toHexString()
}

private fun Variant.addReleaseDbTasks(project: Project) = project.addReleaseDbTasks(
  variantName = name,
  releaseVariant = name,
  taskNamePart = name.capitalize(),
  scriptsPath = "src/${checkNotNull(buildType)}/assets",
  assetsDirectory = artifacts.get(SingleArtifact.ASSETS)
)

internal fun Project.addReleaseDbTasks(
  variantName: String,
  releaseVariant: String,
  taskNamePart: String,
  scriptsPath: String,
  assetsDirectory: Provider<Directory>? = null
) {
  val structureStagingDirectory = structureStagingDirectory(variantName)
  val configureReleaseInputs = { task: SqliteMagicReleaseTask ->
    task.group = DB_TASK_GROUP
    task.dependsOn(kspTaskName(variantName))
    task.skipInSubmodule(structureStagingDirectory)
    task.scriptsDirectory.set(layout.projectDirectory.dir(scriptsPath))
    assetsDirectory?.let { assets ->
      task.dependsOn(assets)
      task.assetsDirectory.set(assets)
    }
    task.projectDirectory.set(layout.projectDirectory)
    task.databaseDirectory.set(layout.projectDirectory.dir("db"))
    task.releaseVariant.set(releaseVariant)
    task.currentStructures.from(structureStagingDirectory.resolve("latest.struct"))
    task.databaseVersionFile.set(structureStagingDirectory.resolve("latest.version"))
  }
  tasks.register("migrate${taskNamePart}Db", PublishSqliteMagicRelease::class.java) { task ->
    configureReleaseInputs(task)
    task.mustRunAfter(tasks.withType(PreviewSqliteMagicReleaseMigration::class.java))
    task.description = "Publishes the release schema to db/releases and its migration SQL to $scriptsPath"
    task.doNotTrackState("Explicitly publishes reviewed release evidence")
  }
  tasks.register(
    "preview${taskNamePart}DbMigration",
    PreviewSqliteMagicReleaseMigration::class.java
  ) { task ->
    configureReleaseInputs(task)
    task.description = "Previews the schema changes, warnings and migration SQL of the next release " +
        "without publishing it"
    task.doNotTrackState("Previews the next release from mutable release evidence and source assets")
    task.outputDirectory.set(layout.buildDirectory.dir("sqlitemagic/${variantName.lowerFirst()}/migration-preview"))
  }
}

internal fun Project.structureStagingDirectory(variantName: String): File {
  val directoryName = when {
    isShared -> SHARED_VARIANT_NAME
    else -> variantName.lowerFirst()
  }
  return layout.buildDirectory
    .dir("sqlitemagic/$directoryName/structures")
    .get()
    .asFile
}

private fun Project.kspTaskName(variantName: String) = when {
  isShared -> sharedKspTaskName
  else -> "ksp${variantName.capitalize()}Kotlin"
}

internal fun String.capitalize() = replaceFirstChar { it.titlecase(Locale.ROOT) }

private fun String.lowerFirst() = replaceFirstChar { character ->
  character.lowercase(Locale.ROOT)
}

private val Project.isShared
  get() = plugins.hasPlugin(KOTLIN_MULTIPLATFORM_PLUGIN_ID) || plugins.hasPlugin(KOTLIN_JVM_PLUGIN_ID)

private val ComponentIdentity.isDebug: Boolean
  get() = buildType == "debug"
