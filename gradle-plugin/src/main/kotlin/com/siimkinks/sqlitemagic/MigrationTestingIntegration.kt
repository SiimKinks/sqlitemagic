package com.siimkinks.sqlitemagic

import com.android.build.api.artifact.ScopedArtifact
import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.AndroidComponentsExtension
import com.android.build.api.variant.ApplicationVariant
import com.android.build.api.variant.Component
import com.android.build.api.variant.HasUnitTest
import com.android.build.api.variant.KotlinMultiplatformAndroidComponentsExtension
import com.android.build.api.variant.ScopedArtifacts
import com.android.build.api.variant.Variant
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.artifacts.type.ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE
import org.gradle.api.file.FileCollection
import org.gradle.api.tasks.TaskProvider
import java.util.Locale

internal fun configureMigrationTesting(
  project: Project,
  extension: SqliteMagicPluginExtension,
  components: AndroidComponentsExtension<*, *, *>
) {
  val releases = linkedMapOf<String, ReleaseExport>()
  val generateManifest = project.registerManifestTask()
  val prepare by lazy(project::registerPreparationTask)
  components.onVariants { component ->
    val variant = component as ApplicationVariant
    if (extension.migrationTesting.enabled) {
      addMigrationTestSources(
        tests = variant.hostTests.values + listOfNotNull((variant as HasUnitTest).unitTest),
        prepare = prepare
      )
    }
    if (variant.buildType == "debug") return@onVariants
    val export = project.registerSchemaExport(
      releaseVariant = variant.name,
      taskNamePart = variant.name.taskPart(),
      components = components
    )
    variant.exportClasses(
      scope = ScopedArtifacts.Scope.ALL,
      export = export
    )
    releases[variant.name] = ReleaseExport(
      migrationTaskName = "migrate${variant.name.taskPart()}Db",
      previewTaskName = "preview${variant.name.taskPart()}DbMigration",
      scripts = project.files(variant.artifacts.get(SingleArtifact.ASSETS)),
      export = export
    )
  }
  project.afterEvaluate {
    if (releases.isEmpty() && !extension.migrationTesting.enabled) return@afterEvaluate
    val selectedName = selectMigrationReleaseVariant(
      candidates = releases.keys.toList(),
      requested = extension.migrationTesting.releaseVariant
    )
    project.useRelease(
      releaseVariant = selectedName,
      release = releases.getValue(selectedName),
      generateManifest = generateManifest,
      prepare = when {
        extension.migrationTesting.enabled -> prepare
        else -> null
      }
    )
  }
}

internal fun configureSharedMigrationTesting(
  project: Project,
  extension: SqliteMagicPluginExtension
) {
  project.addDependencies(
    configurationName = "androidHostTestImplementation",
    modules = listOf("sqlitemagic-migration-testing"),
    isEnabled = { extension.configureAutomatically && extension.migrationTesting.enabled }
  )
  val components = project.extensions.getByType(KotlinMultiplatformAndroidComponentsExtension::class.java)
  components.onVariants { variant ->
    val generateManifest = project.registerManifestTask()
    val prepare = when {
      extension.migrationTesting.enabled -> project.registerPreparationTask()
      else -> null
    }
    prepare?.let {
      addMigrationTestSources(
        tests = variant.hostTests.values,
        prepare = it
      )
    }
    val export = project.registerSchemaExport(
      releaseVariant = SHARED_RELEASE_NAME,
      taskNamePart = "",
      components = components
    )
    variant.exportClasses(
      scope = ScopedArtifacts.Scope.PROJECT,
      export = export
    )
    export.configure { task ->
      task.dependencyClasspath.from(
        variant
          .runtimeConfiguration
          .incoming
          .artifactView { view -> view.attributes.attribute(ARTIFACT_TYPE_ATTRIBUTE, "android-classes-jar") }
          .files
      )
    }
    val structureStagingDirectory = project.structureStagingDirectory(SHARED_VARIANT_NAME)
    listOfNotNull(export, generateManifest, prepare).forEach { provider ->
      provider.configure { it.skipInSubmodule(structureStagingDirectory) }
    }
    project.useRelease(
      releaseVariant = SHARED_RELEASE_NAME,
      release = ReleaseExport(
        migrationTaskName = "migrateDb",
        previewTaskName = "previewDbMigration",
        scripts = project.files(SHARED_SCRIPTS_PATH),
        export = export
      ),
      generateManifest = generateManifest,
      prepare = prepare
    )
  }
}

internal fun selectMigrationReleaseVariant(
  candidates: List<String>,
  requested: String?
): String = when {
  requested != null -> {
    check(requested in candidates) {
      "Selected migration release variant '$requested' is unavailable. " +
          "Available release variants: ${candidates.sorted()}"
    }
    requested
  }
  candidates.isNotEmpty() -> candidates.first()
  else -> throw GradleException(
    "Migration testing requires an eligible non-debug release variant; none were registered."
  )
}

private fun Project.registerManifestTask() = tasks.register(
  "generateSqliteMagicMigrationManifest",
  GenerateSqliteMagicMigrationManifest::class.java
) { task ->
  task.group = "db"
  task.description = "Generates a missing migration manifest from retained schemas and selected release scripts"
  task.doNotTrackState("Explicitly adopts existing release history")
  task.releaseDirectory.set(layout.projectDirectory.dir("db/releases"))
}

private fun Project.registerPreparationTask() = tasks.register(
  "prepareSqliteMagicMigrationTests",
  PrepareSqliteMagicMigrationTests::class.java
) { task ->
  task.group = "verification"
  task.description = "Packages available selected-release evidence for local JVM migration tests"
  task.databaseId.set(path)
  task.releaseDirectory.set(layout.projectDirectory.dir("db/releases"))
  task.generatedSources.set(layout.buildDirectory.dir("sqlitemagic/migration-testing/sources"))
  task.generatedResources.set(layout.buildDirectory.dir("sqlitemagic/migration-testing/resources"))
}

private fun addMigrationTestSources(
  tests: Collection<Component>,
  prepare: TaskProvider<PrepareSqliteMagicMigrationTests>
) = tests
  .distinctBy(Component::name)
  .forEach { test ->
    val sources = checkNotNull(test.sources.kotlin) { "Local JVM migration tests require Kotlin sources" }
    sources.addGeneratedSourceDirectory(
      taskProvider = prepare,
      wiredWith = PrepareSqliteMagicMigrationTests::generatedSources
    )
    checkNotNull(test.sources.resources).addGeneratedSourceDirectory(
      taskProvider = prepare,
      wiredWith = PrepareSqliteMagicMigrationTests::generatedResources
    )
  }

private fun Project.registerSchemaExport(
  releaseVariant: String,
  taskNamePart: String,
  components: AndroidComponentsExtension<*, *, *>
) = tasks.register(
  "exportSqliteMagic${taskNamePart}Schema",
  ExportSqliteMagicReleaseSchema::class.java
) { task ->
  task.group = "db"
  task.databaseId.set(path)
  task.releaseVariant.set(releaseVariant)
  task.generatedDatabaseClass.set("com.siimkinks.sqlitemagic.SqliteMagicDatabase")
  task.outputFile.set(layout.buildDirectory.file("sqlitemagic/$releaseVariant/current.schema.json"))
  task.bootClasspath.from(components.sdkComponents.bootClasspath)
  task.toolingClasspath.from(
    configurations.detachedConfiguration(
      dependencies.create("com.siimkinks.sqlitemagic:sqlitemagic-migration-testing:$PLUGIN_VERSION")
    )
  )
}

private fun Variant.exportClasses(
  scope: ScopedArtifacts.Scope,
  export: TaskProvider<ExportSqliteMagicReleaseSchema>
) = artifacts
  .forScope(scope)
  .use(export)
  .toGet(
    type = ScopedArtifact.CLASSES,
    inputJars = ExportSqliteMagicReleaseSchema::classJars,
    inputDirectories = ExportSqliteMagicReleaseSchema::classDirectories
  )

private fun Project.useRelease(
  releaseVariant: String,
  release: ReleaseExport,
  generateManifest: TaskProvider<GenerateSqliteMagicMigrationManifest>,
  prepare: TaskProvider<PrepareSqliteMagicMigrationTests>?
) {
  val scriptsDirectory = layout.dir(provider(release.scripts::getSingleFile))
  val compiledSchema = release.export.flatMap(ExportSqliteMagicReleaseSchema::outputFile)
  generateManifest.configure { task ->
    task.assetsDirectory.set(scriptsDirectory)
    task.dependsOn(release.scripts)
    task.compiledSchema.set(compiledSchema)
  }
  if (prepare == null) return
  prepare.configure { task ->
    task.releaseVariant.set(releaseVariant)
    task.assetsDirectory.set(scriptsDirectory)
    task.dependsOn(release.scripts)
    task.migrationTaskPath.set("${path.removeSuffix(":")}:${release.migrationTaskName}")
    task.compiledSchema.set(compiledSchema)
  }
  tasks
    .withType(SqliteMagicReleaseTask::class.java)
    .configureEach { task ->
      task.selectedRelease.set(releaseVariant)
      if (task.name == release.migrationTaskName || task.name == release.previewTaskName) {
        task.compiledSchema.set(compiledSchema)
      }
    }
}

private data class ReleaseExport(
  val migrationTaskName: String,
  val previewTaskName: String,
  val scripts: FileCollection,
  val export: TaskProvider<ExportSqliteMagicReleaseSchema>
)

private fun String.taskPart() = replaceFirstChar { it.titlecase(Locale.ROOT) }
