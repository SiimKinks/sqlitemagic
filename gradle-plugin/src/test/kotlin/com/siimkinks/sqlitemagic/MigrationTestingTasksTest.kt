package com.siimkinks.sqlitemagic

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.siimkinks.sqlitemagic.migration.MigrationConfiguration
import com.siimkinks.sqlitemagic.migration.MigrationManifest
import com.siimkinks.sqlitemagic.migration.MigrationMetadataJson
import com.siimkinks.sqlitemagic.migration.MigrationResource
import com.siimkinks.sqlitemagic.migration.MigrationStep
import com.siimkinks.sqlitemagic.migration.MigrationViewSchema
import com.siimkinks.sqlitemagic.migration.ReleaseSchemaResource
import com.siimkinks.sqlitemagic.migration.ReleaseSchemaSnapshot
import org.gradle.api.GradleException
import org.gradle.api.Task
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path

internal class MigrationTestingTasksTest {
  @TempDir
  lateinit var directory: Path

  @Test
  fun `moving a script without changing its name or bytes changes task inputs`() {
    val fixture = fixture()
    fun paths() = buildSet {
      fixture.task.committedInputs.visit { entry ->
        if (!entry.isDirectory) add(entry.relativePath.pathString)
      }
    }
    val before = paths()
    val script = fixture.projectDir.resolve("src/release/assets/2.sql")
    val archive = script.resolveSibling("archive")
    check(archive.mkdir())
    check(script.renameTo(archive.resolve(script.name)))
    assertThat(paths()).isEqualTo(
      buildSet {
        addAll(before)
        remove("2.sql")
        add("archive/2.sql")
      }
    )
  }

  @Test
  fun `preparation packages all available history without validating old evidence or changing committed bytes`() {
    val fixture = fixture()
    fixture.projectDir.resolve("db/releases/1.struct").writeBytes(byteArrayOf(0xc3.toByte(), 0x28))
    fixture.projectDir.resolve("src/release/assets/2.sql").writeText("INVALID MULTILINE SQL\nSELECT '")
    val before = fixture.sourceBytes()

    fixture.task.prepare()

    assertThat(fixture.sourceBytes().mapValues { it.value.toList() })
      .isEqualTo(before.mapValues { it.value.toList() })
    assertThat(fixture.task.committedInputs.map(File::getName))
      .containsExactly("manifest.json", "1.struct", "2.struct", "3.struct", "2.sql", "3.sql")
    val root = fixture.task.generatedResources.get().asFile.resolve(
      migrationResourceRoot(
        databaseId = ":app",
        releaseVariant = "release"
      )
    )
    assertThat(root.resolve("schemas/1.struct").readBytes().toList())
      .isEqualTo(before.getValue("db/releases/1.struct").toList())
    assertThat(root.resolve("2.sql").readBytes().toList())
      .isEqualTo(before.getValue("src/release/assets/2.sql").toList())
    assertThat(root.resolve("manifest.json").readBytes().toList())
      .isEqualTo(fixture.projectDir.resolve("db/releases/manifest.json").readBytes().toList())
    assertThat(root.resolve("3.sql").readText()).isEqualTo("SELECT 3\n")
    assertThat(root.resolve("current.schema.json").readText())
      .isEqualTo(fixture.projectDir.resolve("compiled.schema.json").readText())
    val descriptor = fixture.task.generatedSources.get().asFile
      .resolve("com/siimkinks/sqlitemagic/SqliteMagicMigrationDatabase.kt")
      .readText()
    assertThat(descriptor).contains("object SqliteMagicMigrationDatabase : MigrationDatabaseDescriptor")
    assertThat(descriptor).doesNotContain("firstVersion")
  }

  @Test
  fun `new optional conventional SQL is copied unchanged and added to cache inputs`() {
    val fixture = fixture()
    val manifestFile = fixture.projectDir.resolve("db/releases/manifest.json")
    val manifest = MigrationMetadataJson.readManifest(manifestFile.readText())
    manifestFile.writeText(
      MigrationMetadataJson.writeManifest(
        manifest.copy(
          steps = manifest.steps.map { step ->
            when (step.toVersion) {
              2 -> step.copy(sqlResources = emptyList())
              else -> step
            }
          }
        )))
    val script = fixture.projectDir.resolve("src/release/assets/2.sql")
    check(script.delete())
    val originalInputs = fixture.task.committedInputs.toSet()
    fixture.task.prepare()
    val root = fixture.task.generatedResources.get().asFile.resolve(
      migrationResourceRoot(
        databaseId = ":app",
        releaseVariant = "release"
      )
    )
    assertThat(root.resolve("2.sql").exists()).isFalse()

    script.writeText("UPDATE sample SET id = id + 1\n")
    assertThat(fixture.task.committedInputs.toSet() - originalInputs.toSet()).containsExactly(script)
    fixture.task.prepare()
    assertThat(root.resolve("2.sql").readText()).isEqualTo(script.readText())

    script.writeText("SELECT 1; SELECT 2\n")
    fixture.task.prepare()
    assertThat(root.resolve("2.sql").readText()).isEqualTo(script.readText())
  }

  @Test
  fun `missing or malformed current evidence does not prevent test source preparation`() {
    listOf("missing manifest", "malformed manifest", "missing current schema", "malformed current schema")
      .forEach { label ->
        val fixture = fixture(label)
        when (label) {
          "missing manifest" -> check(fixture.projectDir.resolve("db/releases/manifest.json").delete())
          "malformed manifest" -> fixture.projectDir.resolve("db/releases/manifest.json").writeText("malformed")
          "missing current schema" -> check(fixture.projectDir.resolve("db/releases/3.struct").delete())
          else -> fixture.projectDir.resolve("db/releases/3.struct").writeText("malformed")
        }
        val before = fixture.sourceBytes()

        fixture.task.prepare()

        assertWithMessage(label)
          .that(fixture.sourceBytes().mapValues { it.value.toList() })
          .isEqualTo(before.mapValues { it.value.toList() })
        val descriptor = fixture.task.generatedSources.get().asFile
          .resolve("com/siimkinks/sqlitemagic/SqliteMagicMigrationDatabase.kt")
          .readText()
        assertWithMessage(label)
          .that(descriptor)
          .contains("override val currentVersion = 3")
        assertWithMessage(label)
          .that(descriptor)
          .contains("""override val migrationTaskPath = ":app:migrateReleaseDb"""")
      }
  }

  @Test
  fun `SQL validation is deferred until a test selects its migration range`() {
    val fixture = fixture()
    fixture.projectDir.resolve("src/release/assets/3.sql").writeText("-- comment\n\nSELECT 1; SELECT 2;\n")
    fixture.task.prepare()
    val root = fixture.task.generatedResources.get().asFile.resolve(
      migrationResourceRoot(
        databaseId = ":app",
        releaseVariant = "release"
      )
    )
    assertThat(root.resolve("3.sql").readText()).isEqualTo("-- comment\n\nSELECT 1; SELECT 2;\n")
  }

  @Test
  fun `restoring historical files changes cache inputs without preventing preparation`() {
    val fixture = fixture()
    val missing = listOf("db/releases/1.struct", "src/release/assets/2.sql")
      .map(fixture.projectDir::resolve)
    missing.forEach { check(it.delete()) }

    fixture.task.prepare()

    val inputs = fixture.task.committedInputs.toSet()
    missing.forEach { it.writeText("restored evidence") }
    assertThat(fixture.task.committedInputs.toSet() - inputs.toSet()).containsExactlyElementsIn(missing)
    val root = fixture.task.generatedResources.get().asFile.resolve(
      migrationResourceRoot(
        databaseId = ":app",
        releaseVariant = "release"
      )
    )
    assertThat(root.resolve("schemas/1.struct").exists()).isFalse()
    assertThat(root.resolve("2.sql").exists()).isFalse()
    assertThat(root.resolve("schemas/3.struct").isFile).isTrue()
  }

  @Test
  fun `descriptor identity follows selected project independently of published history`() {
    listOf("database", "variant").forEach { label ->
      val fixture = fixture(label)
      when (label) {
        "database" -> fixture.task.databaseId.set(":other")
        else -> fixture.task.releaseVariant.set("otherRelease")
      }
      fixture.task.prepare()
      val descriptor = fixture.task.generatedSources.get().asFile
        .resolve("com/siimkinks/sqlitemagic/SqliteMagicMigrationDatabase.kt")
        .readText()
      val expected = when (label) {
        "database" -> """override val databaseId = ":other""""
        else -> """override val releaseVariant = "otherRelease""""
      }
      assertWithMessage(label).that(descriptor).contains(expected)
    }
  }

  @Test
  fun `preparation captures pending schema changes without rejecting unrelated tests`() {
    val published = schema(3)
    val cases = mapOf(
      "table" to published.copy(tableSql = listOf("CREATE TABLE sample (id INTEGER PRIMARY KEY, name TEXT)")),
      "index" to published.copy(indexSql = listOf("CREATE INDEX sample_id ON sample(id)")),
      "view" to published.copy(
        views = listOf(
          MigrationViewSchema(
            name = "sample_view",
            createSql = "CREATE VIEW sample_view AS SELECT id FROM sample"
          )
        )
      )
    )
    cases.forEach { (label, compiled) ->
      val fixture = fixture(label)
      fixture.projectDir.resolve("compiled.schema.json").writeText(MigrationMetadataJson.writeSchema(compiled))
      fixture.task.prepare()
      val root = fixture.task.generatedResources.get().asFile.resolve(
        migrationResourceRoot(
          databaseId = ":app",
          releaseVariant = "release"
        )
      )
      assertWithMessage(label)
        .that(MigrationMetadataJson.readSchema(root.resolve("current.schema.json").readText()))
        .isEqualTo(compiled)
    }
  }

  @Test
  fun `descriptor targets the compiled pending version before release publication`() {
    val fixture = fixture()
    val pending = schema(4)
    fixture.projectDir
      .resolve("compiled.schema.json")
      .writeText(MigrationMetadataJson.writeSchema(pending))
    val before = fixture.sourceBytes()

    fixture.task.prepare()

    assertThat(fixture.sourceBytes().mapValues { it.value.toList() })
      .isEqualTo(before.mapValues { it.value.toList() })
    val descriptor = fixture.task.generatedSources.get().asFile
      .resolve("com/siimkinks/sqlitemagic/SqliteMagicMigrationDatabase.kt")
      .readText()
    assertThat(descriptor).contains("override val currentVersion = 4")
  }

  @Test
  fun `typed flavored publication reads merged assets and writes generated SQL to build type assets`() {
    val projectDir = directory.toFile()
    val database = projectDir.resolve("db")
    check(database.resolve("releases").mkdirs())
    val previous = database.resolve("releases/1.struct")
    previous.writeText(structureJson("books"))
    val shared = database.resolve("latest.struct")
    shared.writeText(structureJson("unrelated_debug_table"))
    val staged = projectDir.resolve("build/sqlitemagic/paidRelease/structures/latest.struct")
    check(staged.parentFile.mkdirs())
    staged.writeText(structureJson("books", "authors"))
    val stagedVersion = staged.resolveSibling("latest.version")
    stagedVersion.writeText("2")
    val oldScript = projectDir.resolve("src/release/assets/1.sql")
    check(oldScript.parentFile.mkdirs())
    oldScript.writeText("SELECT 1\n")
    val frozen = listOf(previous, shared, staged, stagedVersion, oldScript).associateWith(File::readText)
    val project = ProjectBuilder.builder()
      .withProjectDir(projectDir)
      .build()
    val merged = projectDir.resolve("build/merged-assets/paidRelease")
    check(merged.mkdirs())
    merged.resolve("2.sql").writeText("UPDATE books SET id = id + 2;\n")
    val task = project.tasks
      .register("migratePaidReleaseDb", PublishSqliteMagicRelease::class.java)
      .get()
      .apply {
        projectDirectory.set(projectDir)
        databaseDirectory.set(database)
        releaseVariant.set("paidRelease")
        scriptsDirectory.set(projectDir.resolve("src/release/assets"))
        currentStructures.from(staged)
        databaseVersionFile.set(stagedVersion)
        assetsDirectory.set(merged)
      }

    task.publish()

    assertThat(projectDir.resolve("src/release/assets/2.sql").readText())
      .isEqualTo("UPDATE books SET id = id + 2;\nCREATE TABLE IF NOT EXISTS authors (id INTEGER PRIMARY KEY)\n")
    assertThat(projectDir.resolve("src/paidRelease/assets").exists()).isFalse()
    assertThat(database.resolve("releases/2.struct").readText()).doesNotContain("unrelated_debug_table")
    assertThat(frozen.keys.associateWith(File::readText)).isEqualTo(frozen)
  }

  @Test
  fun `preview saves the next release from merged assets without publishing it`() {
    val projectDir = directory.toFile()
    val database = projectDir.resolve("db")
    check(database.resolve("releases").mkdirs())
    database
      .resolve("releases/1.struct")
      .writeText(structureJson("books"))
    val staged = projectDir.resolve("build/sqlitemagic/paidRelease/structures/latest.struct")
    check(staged.parentFile.mkdirs())
    staged.writeText(structureJson("books", "authors"))
    val stagedVersion = staged.resolveSibling("latest.version")
    stagedVersion.writeText("1")
    val merged = projectDir.resolve("build/merged-assets/paidRelease")
    check(merged.mkdirs())
    merged
      .resolve("2.sql")
      .writeText("UPDATE books SET id = id + 2;\n")
    val output = projectDir.resolve("build/sqlitemagic/paidRelease/migration-preview")
    check(output.mkdirs())
    output
      .resolve("9.sql")
      .writeText("stale")
    val sources = projectDir
      .walkTopDown()
      .filter { it.isFile && !it.startsWith(output) }
      .associateWith(File::readText)
    val task = ProjectBuilder.builder()
      .withProjectDir(projectDir)
      .build()
      .tasks
      .register("previewPaidReleaseDbMigration", PreviewSqliteMagicReleaseMigration::class.java)
      .get()
      .apply {
        projectDirectory.set(projectDir)
        databaseDirectory.set(database)
        releaseVariant.set("paidRelease")
        scriptsDirectory.set(projectDir.resolve("src/release/assets"))
        currentStructures.from(staged)
        databaseVersionFile.set(stagedVersion)
        assetsDirectory.set(merged)
        outputDirectory.set(output)
      }

    task.preview()

    assertThat(
      output
        .listFiles()
        .orEmpty()
        .associate { it.name to it.readText() }
    ).isEqualTo(
      mapOf(
        "report.txt" to """
          Release 2 preview (latest release 1)
          Database version 1 is not above the latest release; set @Database(version = 2) before publishing this release.

          Schema changes since release 1:
            Tables:
              + authors

          No warnings.

          Migration SQL for src/release/assets/2.sql:
            UPDATE books SET id = id + 2;
            CREATE TABLE IF NOT EXISTS authors (id INTEGER PRIMARY KEY)
        """.trimIndent() + "\n",
        "2.sql" to "UPDATE books SET id = id + 2;\nCREATE TABLE IF NOT EXISTS authors (id INTEGER PRIMARY KEY)\n"
      )
    )
    assertThat(sources.keys.associateWith(File::readText)).isEqualTo(sources)
    assertThat(database.resolve("releases").list())
      .asList()
      .containsExactly("1.struct")
    assertThat(projectDir.resolve("src").exists()).isFalse()
  }

  @Test
  fun `publication runs after every requested preview`() {
    val project = ProjectBuilder.builder()
      .withProjectDir(directory.toFile())
      .build()
    listOf("FreeRelease", "PaidRelease").forEach { variant ->
      project.addReleaseDbTasks(
        variantName = variant,
        releaseVariant = variant,
        taskNamePart = variant,
        scriptsPath = "src/release/assets"
      )
    }
    val publication = project.tasks.getByName("migrateFreeReleaseDb")

    assertThat(
      publication
        .mustRunAfter
        .getDependencies(publication)
        .map(Task::getName)
    ).containsExactly("previewFreeReleaseDbMigration", "previewPaidReleaseDbMigration")
  }

  @Test
  fun `release tasks reject a release variant that migration testing did not select`() {
    val tasks = fixture().task.project.tasks
    val unselected: SqliteMagicReleaseTask.() -> Unit = {
      releaseVariant.set("freeRelease")
      selectedRelease.set("paidRelease")
    }
    val migration = tasks
      .register("migrateFreeReleaseDb", PublishSqliteMagicRelease::class.java)
      .get()
      .apply(unselected)
    val preview = tasks
      .register("previewFreeReleaseDbMigration", PreviewSqliteMagicReleaseMigration::class.java)
      .get()
      .apply(unselected)

    mapOf(
      "publish authoritative history" to migration::publish,
      "preview the next release" to preview::preview
    ).forEach { (action, taskAction) ->
      val failure = assertThrows<IllegalStateException>(taskAction)

      assertWithMessage(action)
        .that(failure)
        .hasMessageThat()
        .isEqualTo("Only selected migration release 'paidRelease' may $action")
    }
  }

  @Test
  fun `publication rejects an export from another full release variant`() {
    val fixture = fixture()
    fixture.projectDir.resolve("compiled.schema.json").writeText(
      MigrationMetadataJson.writeSchema(
        schema(3).copy(releaseVariant = "otherRelease")
      )
    )
    val task = fixture.task.project.tasks
      .register("migrateReleaseDb", PublishSqliteMagicRelease::class.java)
      .get()
      .apply {
        projectDirectory.set(fixture.projectDir)
        databaseDirectory.set(fixture.projectDir.resolve("db"))
        releaseVariant.set("release")
        scriptsDirectory.set(fixture.projectDir.resolve("src/release/assets"))
        compiledSchema.set(fixture.projectDir.resolve("compiled.schema.json"))
      }
    val before = fixture.sourceBytes()

    val failure = assertThrows<IllegalStateException>(task::publish)

    assertThat(failure.message).contains("different selected release variant")
    assertThat(fixture.sourceBytes().mapValues { it.value.toList() })
      .isEqualTo(before.mapValues { it.value.toList() })
  }

  @Test
  fun `preview fails with the release evidence errors of publication but previews an already published version`() {
    val fixture = fixture()
    val staged = fixture.projectDir.resolve("build/sqlitemagic/release/structures/latest.struct")
    check(staged.parentFile.mkdirs())
    staged.writeText(structureJson("sample"))
    val stagedVersion = staged.resolveSibling("latest.version")
    stagedVersion.writeText("3")
    val compiledSchemaFile = fixture.projectDir.resolve("compiled.schema.json")
    val releaseInputs: SqliteMagicReleaseTask.() -> Unit = {
      projectDirectory.set(fixture.projectDir)
      databaseDirectory.set(fixture.projectDir.resolve("db"))
      releaseVariant.set("release")
      scriptsDirectory.set(fixture.projectDir.resolve("src/release/assets"))
      currentStructures.from(staged)
      databaseVersionFile.set(stagedVersion)
      compiledSchema.set(compiledSchemaFile)
    }
    val tasks = fixture.task.project.tasks
    val migration = tasks
      .register("migrateReleaseDb", PublishSqliteMagicRelease::class.java)
      .get()
      .apply(releaseInputs)
    val preview = tasks
      .register("previewReleaseDbMigration", PreviewSqliteMagicReleaseMigration::class.java)
      .get()
      .apply(releaseInputs)
      .apply { outputDirectory.set(fixture.projectDir.resolve("build/migration-preview")) }

    compiledSchemaFile.writeText(MigrationMetadataJson.writeSchema(schema(4).copy(releaseVariant = "otherRelease")))
    val publication = assertThrows<IllegalStateException>(migration::publish)

    assertThat(assertThrows<IllegalStateException>(preview::preview))
      .hasMessageThat()
      .isEqualTo(publication.message)

    compiledSchemaFile.writeText(
      MigrationMetadataJson.writeSchema(
        schema(3).copy(tableSql = listOf("""CREATE TABLE IF NOT EXISTS "sample" ("id" INTEGER PRIMARY KEY)"""))
      )
    )
    assertThat(assertThrows<IllegalStateException>(migration::publish))
      .hasMessageThat()
      .contains("Release version 3 is already published")
    preview.preview()

    assertThat(
      fixture.projectDir
        .resolve("build/migration-preview/report.txt")
        .readText()
        .substringBefore("\n\n")
    ).isEqualTo(
      "Release 4 preview (latest release 3)\nDatabase version 3 is not above the latest release; " +
          "set @Database(version = 4) before publishing this release."
    )
  }

  @Test
  fun `source publication tasks do not claim compiler inputs as generated artifacts`() {
    val fixture = fixture()
    val project = fixture.task.project
    val release = project.tasks
      .register("migrateReleaseDb", PublishSqliteMagicRelease::class.java)
      .get()
      .apply {
        projectDirectory.set(fixture.projectDir)
        databaseDirectory.set(fixture.projectDir.resolve("db"))
        releaseVariant.set("release")
        scriptsDirectory.set(fixture.projectDir.resolve("src/release/assets"))
      }
    assertThat(release.outputs.files.files).isEmpty()
    assertThat(fixture.task.taskDependencies.getDependencies(fixture.task)).doesNotContain(release)
  }

  @Test
  fun `release selection defaults to registration order and supports explicit overrides`() {
    mapOf(
      "single release" to ("release" to listOf("release")),
      "unsorted registration order" to ("zetaRelease" to listOf("zetaRelease", "alphaRelease"))
    )
      .forEach { (label, case) ->
        val (expected, candidates) = case
        assertWithMessage(label)
          .that(
            selectMigrationReleaseVariant(
              candidates = candidates,
              requested = null
            )
          )
          .isEqualTo(expected)
      }
    assertWithMessage("explicit override")
      .that(
        selectMigrationReleaseVariant(
          candidates = listOf("zetaRelease", "alphaRelease"),
          requested = "alphaRelease"
        )
      )
      .isEqualTo("alphaRelease")
    val unavailable = assertThrows<IllegalStateException> {
      selectMigrationReleaseVariant(
        candidates = listOf("release"),
        requested = "disabledRelease"
      )
    }
    assertWithMessage("unavailable override").that(unavailable.message)
      .contains("disabledRelease")
    val empty = assertThrows<GradleException> {
      selectMigrationReleaseVariant(
        candidates = emptyList(),
        requested = null
      )
    }
    assertWithMessage("no eligible releases").that(empty.message)
      .contains("none were registered")
  }

  private fun fixture(name: String = "fixture"): TaskFixture {
    val projectDir = directory.resolve(name).toFile()
    check(projectDir.mkdirs())
    val releases = projectDir.resolve("db/releases")
    check(releases.mkdirs())
    val assets = projectDir.resolve("src/release/assets")
    check(assets.mkdirs())
    listOf(1, 2, 3).forEach { version ->
      releases.resolve("$version.struct").writeText(
        """{"tables":{"sample":{"name":"sample","schema":"CREATE TABLE sample (id INTEGER PRIMARY KEY)",""" +
            """"columns":[]}},"indices":{}}"""
      )
    }
    val manifest = MigrationManifest(
      formatVersion = 1,
      databaseId = ":app",
      releaseVariant = "release",
      currentVersion = 3,
      modules = listOf(":app"),
      schemas = listOf(1, 2, 3).map { version ->
        ReleaseSchemaResource(
          version = version,
          name = "schemas/$version.struct",
          configuration = MigrationConfiguration(foreignKeysEnabled = true),
          modules = listOf(":app")
        )
      },
      steps = listOf(2, 3).map { version ->
        MigrationStep(
          toVersion = version,
          sqlResources = listOf(MigrationResource("$version.sql"))
        )
      }
    )
    releases.resolve("manifest.json").writeText(MigrationMetadataJson.writeManifest(manifest))
    assets.resolve("2.sql").writeText("SELECT 2\n")
    assets.resolve("3.sql").writeText("SELECT 3\n")
    projectDir.resolve("compiled.schema.json").writeText(MigrationMetadataJson.writeSchema(schema(3)))
    val project = ProjectBuilder.builder()
      .withProjectDir(projectDir)
      .build()
    val task = project.tasks
      .register("prepareMigrationTests", PrepareSqliteMagicMigrationTests::class.java)
      .get()
      .apply {
        databaseId.set(":app")
        releaseVariant.set("release")
        releaseDirectory.set(releases)
        assetsDirectory.set(assets)
        migrationTaskPath.set(":app:migrateReleaseDb")
        compiledSchema.set(projectDir.resolve("compiled.schema.json"))
        generatedSources.set(projectDir.resolve("build/generated-sources"))
        generatedResources.set(projectDir.resolve("build/generated-resources"))
      }
    return TaskFixture(
      projectDir = projectDir,
      task = task
    )
  }
}

private data class TaskFixture(
  val projectDir: File,
  val task: PrepareSqliteMagicMigrationTests
) {
  fun sourceBytes() = projectDir.walkTopDown()
    .filter(File::isFile)
    .filterNot { "build" in it.relativeTo(projectDir).path.split(File.separatorChar) }
    .associate { it.relativeTo(projectDir).path to it.readBytes() }
}

private fun schema(version: Int) = ReleaseSchemaSnapshot(
  formatVersion = 1,
  databaseId = ":app",
  releaseVariant = "release",
  version = version,
  modules = listOf(":app"),
  configuration = MigrationConfiguration(foreignKeysEnabled = true),
  tableSql = listOf("CREATE TABLE sample (id INTEGER PRIMARY KEY)"),
  views = emptyList(),
  indexSql = emptyList()
)

private fun structureJson(vararg tables: String) = tables.joinToString(
  separator = ",",
  prefix = """{"tables":{""",
  postfix = "}}"
) { name ->
  """"$name":{"name":"$name","schema":"CREATE TABLE IF NOT EXISTS $name (id INTEGER PRIMARY KEY)","columns":[""" +
      """{"id":true,"name":"id","sqlType":"INTEGER","schema":"id INTEGER PRIMARY KEY"}]}"""
}
