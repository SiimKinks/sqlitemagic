package com.siimkinks.sqlitemagic

import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.AndroidComponentsExtension
import com.android.build.api.variant.ComponentIdentity
import com.android.build.api.variant.Variant
import com.google.devtools.ksp.gradle.KspAATask
import com.google.devtools.ksp.gradle.KspExtension
import com.siimkinks.sqlitemagic.manager.DatabaseStructurePublication
import com.siimkinks.sqlitemagic.manager.DatabaseStructurePublication.Snapshot
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.ProjectDependency
import org.gradle.api.file.FileSystemLocation
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import org.gradle.api.tasks.PathSensitivity
import java.io.File
import java.security.MessageDigest
import java.util.Locale

private const val DB_TASK_GROUP = "db"
private const val ANDROID_APPLICATION_PLUGIN_ID = "com.android.application"
private const val ANDROID_BASE_PLUGIN_ID = "com.android.base"
private const val KSP_PLUGIN_ID = "com.google.devtools.ksp"
private const val OPTION_INCREMENTAL_STATE_DIR = "sqlitemagic.incremental.state.dir"
private const val OPTION_LIBRARIES_FINGERPRINT = "sqlitemagic.libraries.fingerprint"
private const val OPTION_STRUCTURE_INPUT_DIRS = "sqlitemagic.structure.input.dirs"
private const val OPTION_STRUCTURE_OUTPUT_DIR = "sqlitemagic.structure.output.dir"
private const val STRUCTURE_PUBLICATION_LOCK = "sqlitemagicStructurePublicationLock"

class SqliteMagicPlugin : Plugin<Project> {
  override fun apply(project: Project) {
    val variantNames = linkedSetOf<String>()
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
    configureStructurePropagation(
      currentProject = project,
      variantNames = variantNames
    )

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
              variantNames += variant.name
              project.configureKspVariantArgs(variant)
              if (project.plugins.hasPlugin(ANDROID_APPLICATION_PLUGIN_ID) && !variant.isDebug) {
                variant.addReleaseDbTasks(project)
              }
            }
          }
      }
    }
  }
}

private fun configureStructurePropagation(
  currentProject: Project,
  variantNames: Set<String>
) {
  currentProject.gradle.projectsEvaluated {
    val submoduleProjects = currentProject.structureSubmoduleProjects()
    currentProject.tasks.named("cleanSqliteMagicMetadata").configure { task ->
      task.dependsOn(submoduleProjects.map { "${it.path}:cleanSqliteMagicMetadata" })
    }
    val publicationLock = currentProject.gradle.sharedServices.registerIfAbsent(
      STRUCTURE_PUBLICATION_LOCK,
      StructurePublicationLock::class.java
    ) {
      it.maxParallelUsages.set(1)
    }
    variantNames.sorted().forEach { variantName ->
      val variantTaskName = variantName.capitalize()
      val consumerTaskName = "ksp${variantTaskName}Kotlin"
      val databaseDirectory = currentProject.projectDir.resolve("db")
      val structureChangeMarker = databaseDirectory.resolve("submodules.changed")
      val consumerTask = currentProject.tasks.findByName(consumerTaskName)
        ?: throw GradleException(
          "SqliteMagic KSP task '$consumerTaskName' was not found for variant '$variantName' " +
              "in project '${currentProject.path}'"
        )
      val (producerTasks, stagedDirectories) = submoduleProjects
        .map { submoduleProject ->
          val producerTask = submoduleProject.tasks.findByName(consumerTaskName)
            ?: throw GradleException(
              "SqliteMagic KSP cannot consume submodule '${submoduleProject.path}' for variant " +
                  "'$variantName': matching task '$consumerTaskName' was not found"
            )
          producerTask to submoduleProject.structureStagingDirectory(variantName)
        }
        .unzip()
      val publicationTask = currentProject.tasks.register(
        "publishSqliteMagic${variantTaskName}Structures",
        PublishSqliteMagicStructures::class.java
      ) { task ->
        task.doNotTrackState("Publishes current SqliteMagic structures into a shared database metadata directory")
        task.usesService(publicationLock)
        task.dependsOn(producerTasks)
        task.stagedDirectories.from(stagedDirectories)
        task.destinationDirectory.set(databaseDirectory)
      }
      consumerTask.apply {
        dependsOn(publicationTask)
        inputs
          .files(currentProject.files(stagedDirectories).builtBy(producerTasks))
          .withPathSensitivity(PathSensitivity.RELATIVE)
        inputs
          .files(currentProject.files(structureChangeMarker))
          .withPropertyName("sqlitemagicSubmoduleStructureChange")
          .withPathSensitivity(PathSensitivity.RELATIVE)
      }
      if (stagedDirectories.isNotEmpty()) {
        val structureInputDirectories = stagedDirectories.joinToString(
          separator = File.pathSeparator,
          transform = File::getAbsolutePath
        )
        val kspTask = consumerTask as KspAATask
        kspTask.kspConfig.apOptions.put(
          OPTION_STRUCTURE_INPUT_DIRS,
          structureInputDirectories
        )
        kspTask.kspConfig.processorOptions.put(
          OPTION_STRUCTURE_INPUT_DIRS,
          structureInputDirectories
        )
      }
    }
  }
}

private fun registerMetadataCleanup(project: Project) {
  val cleanup = project.tasks.register("cleanSqliteMagicMetadata", CleanSqliteMagicMetadata::class.java) { task ->
    task.group = DB_TASK_GROUP
    task.description = "Cleans legacy/current generated metadata and KSP caches, preserving release history and SQL"
    task.doNotTrackState("Explicitly cleans regenerable SqliteMagic and KSP metadata")
    task.databaseDirectory.set(project.layout.projectDirectory.dir("db"))
    task.buildDirectory.set(project.layout.buildDirectory)
  }
  project.tasks.withType(KspAATask::class.java).configureEach { task ->
    task.mustRunAfter(cleanup)
  }
  project.tasks.withType(PublishSqliteMagicStructures::class.java).configureEach { task ->
    task.mustRunAfter(cleanup)
  }
}

internal fun publishStagedStructures(
  stagedDirectories: List<File>,
  destination: File
) {
  val stagedFilesByName = stagedDirectories
    .flatMap(::structureFiles)
    .groupBy(File::getName)
  val duplicateNames = stagedFilesByName.filterValues { it.size > 1 }.keys
  check(duplicateNames.isEmpty()) {
    "Multiple configured SqliteMagic submodules produced the same current structure file(s): " +
        duplicateNames.sorted().joinToString()
  }
  val stagedFiles = stagedFilesByName.mapValues { (_, files) -> files.single() }
  val publishedFiles = structureFiles(destination).associateBy(File::getName)
  val stagedSnapshots = stagedFiles.mapValues { (_, file) -> DatabaseStructurePublication.load(file) }
  val publishedSnapshots = publishedFiles.mapValues { (_, file) -> DatabaseStructurePublication.load(file) }
  val changedPublishedNames = stagedSnapshots.keys
    .intersect(publishedSnapshots.keys)
    .filterTo(linkedSetOf()) { name ->
      publishedSnapshots
        .getValue(name)
        .hasPersistentChanges(stagedSnapshots.getValue(name))
    }
  val addedPersistentStructure = stagedSnapshots
    .filterKeys { it !in publishedSnapshots }
    .values
    .any(Snapshot::hasPersistentObjects)
  val removedPersistentStructure = publishedSnapshots
    .filterKeys { it !in stagedSnapshots }
    .values
    .any(Snapshot::hasPersistentObjects)
  val structuresChanged = changedPublishedNames.isNotEmpty() || addedPersistentStructure || removedPersistentStructure
  val hasMainStructureBaseline = destination.resolve("latest.struct").isFile
  val changeMarker = destination.resolve("submodules.changed")
  val previousMarkerContents = changeMarker
    .takeIf(File::isFile)
    ?.readBytes()

  check(destination.isDirectory || destination.mkdirs()) {
    "Failed to create SqliteMagic database metadata directory ${destination.absolutePath}"
  }
  try {
    if (structuresChanged && hasMainStructureBaseline) {
      check(changeMarker.createNewFile() || changeMarker.isFile) {
        "Failed to record changed SqliteMagic submodule structures in ${destination.absolutePath}"
      }
    }
    publishedFiles.values.forEach { publishedFile ->
      check(publishedFile.delete()) {
        "Failed to remove stale SqliteMagic structure ${publishedFile.absolutePath}"
      }
    }
    stagedSnapshots.forEach { (name, snapshot) ->
      snapshot.writeTo(destination.resolve(name))
    }
  } catch (exception: Exception) {
    stagedFiles.keys
      .filterNot(publishedFiles::containsKey)
      .forEach { name ->
        runCatching {
          val copiedFile = destination.resolve(name)
          if (copiedFile.isFile) {
            check(copiedFile.delete()) {
              "Failed to remove partially published SqliteMagic structure ${copiedFile.absolutePath}"
            }
          }
        }.onFailure(exception::addSuppressed)
      }
    publishedSnapshots.forEach { (name, snapshot) ->
      runCatching {
        snapshot.writeTo(destination.resolve(name))
      }.onFailure(exception::addSuppressed)
    }
    runCatching {
      when {
        previousMarkerContents != null -> changeMarker.writeBytes(previousMarkerContents)
        changeMarker.isFile -> check(changeMarker.delete()) {
          "Failed to remove partially published SqliteMagic change marker ${changeMarker.absolutePath}"
        }
      }
    }.onFailure(exception::addSuppressed)
    throw exception
  }
}

private fun Project.configureDependencies(sqlitemagic: SqliteMagicPluginExtension) {
  configureKspArgs(sqlitemagic)
  if (sqlitemagic.configureAutomatically) {
    with(dependencies) {
      add("compileOnly", "com.siimkinks.sqlitemagic:sqlitemagic-annotations:$PLUGIN_VERSION")
      add("implementation", "com.siimkinks.sqlitemagic:sqlitemagic:$PLUGIN_VERSION")
      add("ksp", "com.siimkinks.sqlitemagic:sqlitemagic-compiler:$PLUGIN_VERSION")
      if (plugins.hasPlugin(ANDROID_APPLICATION_PLUGIN_ID) && sqlitemagic.migrationTesting.enabled) {
        add("testImplementation", "com.siimkinks.sqlitemagic:sqlitemagic-migration-testing:$PLUGIN_VERSION")
      }
    }
  }
}

private fun Project.configureKspArgs(sqlitemagic: SqliteMagicPluginExtension) {
  val ksp = extensions.getByType(KspExtension::class.java)
  ksp.arg("sqlitemagic.kotlin.public.extensions", sqlitemagic.publicKotlinExtensionFunctions.toString())
  ksp.arg("sqlitemagic.migrate.debug", sqlitemagic.migrateDebugDatabase.toString())
  ksp.arg("sqlitemagic.project.dir", projectDir.absolutePath)
  sqlitemagic.mainModulePath?.let { mainModulePath ->
    ksp.arg(
      "sqlitemagic.main.module.path",
      File(rootDir, mainModulePath).absolutePath
    )
  }
  if (sqlitemagic.debug) {
    ksp.arg("sqlitemagic.ksp.debug", "true")
  }
}

private fun Project.configureKspVariantArgs(variant: Variant) {
  val variantNameArg = variant.name
  val variantDebugArg = variant.isDebug.toString()
  tasks.withType(KspAATask::class.java).configureEach { task ->
    if (task.name == variant.kspTaskName()) {
      task.kspConfig.apOptions.put("sqlitemagic.variant.name", variantNameArg)
      task.kspConfig.apOptions.put("sqlitemagic.variant.debug", variantDebugArg)
      task.kspConfig.processorOptions.put("sqlitemagic.variant.name", variantNameArg)
      task.kspConfig.processorOptions.put("sqlitemagic.variant.debug", variantDebugArg)
      val structureOutputDirectory = structureStagingDirectory(variant.name)
      task.kspConfig.apOptions.put(
        OPTION_STRUCTURE_OUTPUT_DIR,
        structureOutputDirectory.absolutePath
      )
      task.kspConfig.processorOptions.put(
        OPTION_STRUCTURE_OUTPUT_DIR,
        structureOutputDirectory.absolutePath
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

private fun Variant.addReleaseDbTasks(project: Project) {
  val variantName = name
  val variantTaskName = variantName.capitalize()
  val releaseAssets = artifacts.get(SingleArtifact.ASSETS)
  val assetsBuildType = checkNotNull(buildType)
  val structureStagingDirectory = project.structureStagingDirectory(variantName)
  val configureReleaseInputs = { task: SqliteMagicReleaseTask ->
    task.group = DB_TASK_GROUP
    task.dependsOn(kspTaskName(), releaseAssets)
    task.assetsDirectory.set(releaseAssets)
    task.projectDirectory.set(project.layout.projectDirectory)
    task.databaseDirectory.set(project.layout.projectDirectory.dir("db"))
    task.releaseVariant.set(variantName)
    task.assetsBuildType.set(assetsBuildType)
    task.currentStructures.from(structureStagingDirectory.resolve("latest.struct"))
    task.databaseVersionFile.set(structureStagingDirectory.resolve("latest.version"))
  }
  val migrationTask = project.tasks.register(
    "migrate${variantTaskName}Db",
    PublishSqliteMagicRelease::class.java
  ) { task ->
    configureReleaseInputs(task)
    task.description = "Publishes the release schema to db/releases and its migration SQL to the release assets"
    task.doNotTrackState("Explicitly publishes reviewed release evidence")
  }
  val previewTask = project.tasks.register(
    "preview${variantTaskName}DbMigration",
    PreviewSqliteMagicReleaseMigration::class.java
  ) { task ->
    configureReleaseInputs(task)
    task.description = "Previews the schema changes, warnings and migration SQL of the next release " +
        "without publishing it"
    task.doNotTrackState("Previews the next release from mutable release evidence and source assets")
    task.outputDirectory.set(
      project.layout.buildDirectory.dir("sqlitemagic/${variantName.lowerFirst()}/migration-preview")
    )
  }
  project.gradle.projectsEvaluated {
    val submodules = project.structureSubmoduleProjects().map { submodule ->
      project.fileTree(submodule.structureStagingDirectory(variantName)) { tree ->
        tree.include("latest_*.struct")
      }
    }
    migrationTask.configure { it.currentStructures.from(submodules) }
    previewTask.configure { it.currentStructures.from(submodules) }
  }
}

private fun Project.structureSubmoduleProjects() = projectDir.canonicalFile
  .let { canonicalProjectDir ->
    configurations
      .asSequence()
      .filter { configuration ->
        configuration.name == "implementation" || configuration.name.endsWith("Implementation")
      }
      .flatMap { it.dependencies.withType(ProjectDependency::class.java) }
      .map { rootProject.project(it.path) }
      .distinct()
      .filter { dependencyProject ->
        dependencyProject
          .sqlitemagicMainModulePath
          ?.let { mainModulePath ->
            File(dependencyProject.rootDir, mainModulePath).canonicalFile == canonicalProjectDir
          }
          ?: false
      }
      .toList()
  }

private fun Project.structureStagingDirectory(variantName: String) =
  layout.buildDirectory
    .dir("sqlitemagic/${variantName.lowerFirst()}/structures")
    .get()
    .asFile

private fun structureFiles(directory: File) = directory
  .listFiles()
  .orEmpty()
  .filter { file ->
    file.isFile && file.name.startsWith("latest_") && file.name.endsWith(".struct")
  }

private fun Variant.kspTaskName(): String = "ksp${name.capitalize()}Kotlin"

private fun String.capitalize() = replaceFirstChar {
  when {
    it.isLowerCase() -> it.titlecase(Locale.getDefault())
    else -> it.toString()
  }
}

private fun String.lowerFirst() = replaceFirstChar { character ->
  character.lowercase(Locale.ROOT)
}

private val Project.sqlitemagicMainModulePath
  get() = extensions
    .findByType(SqliteMagicPluginExtension::class.java)
    ?.mainModulePath

private val ComponentIdentity.isDebug: Boolean
  get() = buildType == "debug"

private abstract class StructurePublicationLock : BuildService<BuildServiceParameters.None>
