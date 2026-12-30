package com.siimkinks.sqlitemagic

import com.google.common.truth.Truth.assertThat
import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome.FROM_CACHE
import org.gradle.testkit.runner.TaskOutcome.NO_SOURCE
import org.gradle.testkit.runner.TaskOutcome.SKIPPED
import org.gradle.testkit.runner.TaskOutcome.SUCCESS
import org.gradle.testkit.runner.TaskOutcome.UP_TO_DATE
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path

internal class SharedModuleConsumerIntegrationTest {
  @TempDir
  lateinit var temporaryDirectory: Path

  @Test
  fun `shared modules generate, embed and test migrations of their own and of an application's database`() {
    val project = consumer()
    val published = build(project, "migrateDb", ":application:migrateReleaseDb", ":application:compileDebugKotlin")
    assertThat(listOf(":shared", ":feature", ":catalog").map { published.task("$it:migrateDb")?.outcome })
      .containsExactly(SUCCESS, SKIPPED, SKIPPED)
      .inOrder()

    project
      .resolve("shared/src/commonMain/kotlin/SharedDatabase.kt")
      .edit(
        "version = 1" to "version = 2",
        "val title: String" to "val title: String,\n  val pinned: Boolean"
      )
    project
      .resolve("application/src/main/kotlin/ApplicationDatabase.kt")
      .edit("version = 1" to "version = 2")
    listOf("feature/src/commonMain/kotlin/FeatureDatabase.kt", "catalog/src/commonMain/kotlin/CatalogDatabase.kt")
      .map(project::resolve)
      .forEach { it.edit("val name: String" to "val name: String,\n  val color: String?") }
    build(
      project,
      ":shared:previewDbMigration",
      ":shared:migrateDb",
      ":application:migrateReleaseDb",
      ":application:compileDebugKotlin"
    )

    val addPinned = """ALTER TABLE "note" ADD COLUMN "pinned" INTEGER NOT NULL DEFAULT 0""" + "\n"
    val addTagColor = """ALTER TABLE "tag" ADD COLUMN "color" TEXT DEFAULT NULL""" + "\n"
    val addProductColor = """ALTER TABLE "product" ADD COLUMN "color" TEXT DEFAULT NULL""" + "\n"
    assertThat(migrationScripts(project)).isEqualTo(
      mapOf(
        "shared/db/debug/shared/1001.sql" to addPinned + addTagColor,
        "shared/db/migrations/2.sql" to addPinned + addTagColor,
        "application/db/debug/debug/1001.sql" to addProductColor,
        "application/src/release/assets/2.sql" to addProductColor
      )
    )
    assertThat(project.resolve("shared/build/sqlitemagic/shared/migration-preview/2.sql").readText())
      .isEqualTo(addPinned + addTagColor)

    project
      .resolve("shared/db/migrations/2.sql")
      .appendText(
        (1..1500).joinToString(
          separator = "\n",
          postfix = "\n"
        ) { $$"""UPDATE "note" SET "title" = '$$it: $title \ "quoted"' WHERE "id" = $$it""" }
      )
    val tested = build(project, ":shared:testAndroidHostTest", ":shared:compileKotlinIosArm64")
    assertThat(tested.task(":shared:testAndroidHostTest")?.outcome).isEqualTo(SUCCESS)

    val repeated = build(project, ":shared:compileAndroidMain", ":shared:compileKotlinIosArm64")
    val repeatedOutcomes = listOf(
      ":feature:kspCommonMainKotlinMetadata",
      ":shared:kspCommonMainKotlinMetadata",
      ":shared:embedSqliteMagicMigrationScripts",
      ":shared:compileAndroidMain",
      ":shared:compileKotlinIosArm64"
    ).map { repeated.task(it)?.outcome }
    assertThat(repeatedOutcomes.toSet() - setOf(UP_TO_DATE, FROM_CACHE)).isEmpty()

    project
      .resolve("shared/src/commonMain/kotlin/SharedDatabase.kt")
      .edit("shared.db" to "renamed.db")
    val renamed = build(project, ":shared:embedSqliteMagicMigrationScripts")
    assertThat(renamed.task(":shared:kspCommonMainKotlinMetadata")?.outcome).isEqualTo(SUCCESS)
    assertThat(renamed.task(":shared:embedSqliteMagicMigrationScripts")?.outcome).isEqualTo(UP_TO_DATE)
  }

  @Test
  fun `modules without Apple targets generate, embed and test migrations`() {
    val project = consumer()
    val appleTargets = "  iosArm64()\n  iosSimulatorArm64()\n"
    val migrationTest = project
      .resolve("shared/src/androidHostTest/kotlin/SharedMigrationTest.kt")
      .readText()
    val database = project
      .resolve("shared/src/commonMain/kotlin/SharedDatabase.kt")
      .readText()
    project
      .resolve("settings.gradle.kts")
      .edit(
        "dependencyResolutionManagement {" to
            """plugins { id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0" }""" +
            "\n\ndependencyResolutionManagement {",
        """":application")""" to """":application", ":desktop")"""
      )
    project
      .resolve("shared/build.gradle.kts")
      .edit(
        appleTargets to "  jvm()\n",
        """getByName("androidHostTest").dependencies {""" to
            """listOf(getByName("androidHostTest"), jvmTest.get()).forEach { it.dependencies {""",
        "runtimeOnly(libs.junit.platform.launcher)\n    }" to "runtimeOnly(libs.junit.platform.launcher)\n    } }"
      )
    check(project.resolve("catalog/src/commonMain").renameTo(project.resolve("catalog/src/main")))
    val publicExtensions = "sqlitemagic { publicKotlinExtensionFunctions = true }"
    project.write(
      "feature/build.gradle.kts" to "${plugins("multiplatform")}kotlin { jvm(\"desktop\") }\n$publicExtensions",
      "catalog/build.gradle.kts" to plugins("jvm") + publicExtensions,
      "shared/src/jvmTest/kotlin/SharedMigrationTest.kt" to migrationTest,
      "desktop/src/main/kotlin/DesktopDatabase.kt" to database.edit(
        "feature.FeatureDatabase" to "catalog.CatalogDatabase",
        "FeatureDatabase" to "CatalogDatabase",
        "shared.database" to "shared.desktop"
      ),
      "desktop/src/test/kotlin/DesktopMigrationTest.kt" to migrationTest.edit("shared.database" to "shared.desktop"),
      "desktop/build.gradle.kts" to plugins("jvm") + """
        kotlin {
          jvmToolchain(25)
        }

        dependencies {
          implementation(project(":catalog"))
          testImplementation(platform(libs.junit.bom))
          testImplementation(libs.android.sqlite.bundled.jvm)
          testImplementation(libs.junit.jupiter)
          testImplementation(libs.truth)
          testRuntimeOnly(libs.junit.platform.launcher)
        }

        tasks.withType<Test>().configureEach {
          useJUnitPlatform()
        }
      """.trimIndent()
    )
    val migrations = arrayOf(
      ":shared:migrateDb",
      ":shared:compileAndroidMain",
      ":desktop:migrateDb",
      ":desktop:compileKotlin",
      ":application:migrateReleaseDb",
      ":application:compileDebugKotlin"
    )
    val released = build(project, *migrations)
    assertThat(released.output).doesNotContain("Default Kotlin Hierarchy Template")

    for (module in listOf("shared/src/commonMain/kotlin/Shared", "desktop/src/main/kotlin/Desktop")) {
      project
        .resolve("${module}Database.kt")
        .edit(
          "version = 1" to "version = 2",
          "val title: String" to "val title: String,\n  val pinned: Boolean"
        )
    }
    project
      .resolve("application/src/main/kotlin/ApplicationDatabase.kt")
      .edit("version = 1" to "version = 2")
    listOf("feature/src/commonMain/kotlin/FeatureDatabase.kt", "catalog/src/main/kotlin/CatalogDatabase.kt")
      .map(project::resolve)
      .forEach { it.edit("val name: String" to "val name: String,\n  val color: String?") }
    build(project, *migrations)

    val addPinned = """ALTER TABLE "note" ADD COLUMN "pinned" INTEGER NOT NULL DEFAULT 0""" + "\n"
    val addTagColor = """ALTER TABLE "tag" ADD COLUMN "color" TEXT DEFAULT NULL""" + "\n"
    val addProductColor = """ALTER TABLE "product" ADD COLUMN "color" TEXT DEFAULT NULL""" + "\n"
    assertThat(migrationScripts(project)).isEqualTo(
      mapOf(
        "shared/db/debug/shared/1001.sql" to addPinned + addTagColor,
        "shared/db/migrations/2.sql" to addPinned + addTagColor,
        "desktop/db/debug/shared/1001.sql" to addPinned + addProductColor,
        "desktop/db/migrations/2.sql" to addPinned + addProductColor,
        "application/db/debug/debug/1001.sql" to addProductColor,
        "application/src/release/assets/2.sql" to addProductColor
      )
    )
    val jvmTested = build(project, ":shared:jvmTest")
    assertThat(jvmTested.task(":shared:jvmTest")?.outcome).isEqualTo(SUCCESS)
    assertThat(jvmTested.task(":shared:compileAndroidMain")).isNull()

    val testTasks = listOf(":shared:testAndroidHostTest", ":desktop:test")
    val moduleWithoutTests = ":application:testDebugUnitTest"
    val helperClasses = ":shared:jvmSqlitemagicClasses"
    val tested = build(project, ":shared:assemble", helperClasses, moduleWithoutTests, *testTasks.toTypedArray())
    assertThat(testTasks.map { tested.task(it)?.outcome })
      .containsExactly(SUCCESS, SUCCESS)
    assertThat(tested.task(moduleWithoutTests)?.outcome).isEqualTo(NO_SOURCE)
  }

  @Test
  fun `flavors and test databases use only their declared submodules with isolated projects`() {
    val project = consumer()
    val flavors = """
      android {
        flavorDimensions += "tier"
        productFlavors {
          create("free") { dimension = "tier" }
          create("paid") { dimension = "tier" }
        }
      }
    """.trimIndent() + "\n"
    project
      .resolve("settings.gradle.kts")
      .appendText("""include(":prices")""")
    val prices = project.resolve("prices")
    check(prices.resolve("src/main/kotlin").mkdirs())
    prices
      .resolve("build.gradle.kts")
      .writeText(
        project
          .resolve("application/build.gradle.kts")
          .readText()
          .substringBefore("dependencies {")
          .toLibrary()
          .edit("shared.application" to "shared.prices") + flavors + """
            sqlitemagic {
              publicKotlinExtensionFunctions = true
            }
            dependencies {
              androidTestCompileOnly(libs.sqlitemagic.annotations)
              kspAndroidTest(libs.sqlitemagic.compiler)
            }
          """.trimIndent()
      )
    prices
      .resolve("src/main/kotlin/PricesDatabase.kt")
      .writeText(
        project
          .resolve("catalog/src/commonMain/kotlin/CatalogDatabase.kt")
          .readText()
          .edit(
            "shared.catalog" to "shared.prices",
            "Catalog" to "Prices",
            "Product" to "Price"
          )
      )
    val pricesTests = prices.resolve("src/androidTest/kotlin")
    check(pricesTests.mkdirs())
    pricesTests
      .resolve("PricesTestDatabase.kt")
      .writeText(
        """
          package com.siimkinks.shared.prices

          import com.siimkinks.sqlitemagic.SqliteMagicDatabase
          import com.siimkinks.sqlitemagic.annotation.Database

          @Database(submodules = [PricesDatabase::class])
          object PricesTestDatabase {
            val generated = SqliteMagicDatabase()
          }
        """.trimIndent() + "\n"
      )
    project
      .resolve("application/src/main/kotlin/ApplicationDatabase.kt")
      .edit(
        "CatalogDatabase::class" to "CatalogDatabase::class, PricesDatabase::class",
        "import com.siimkinks.sqlitemagic.annotation.Database" to
            "import com.siimkinks.shared.prices.PricesDatabase\n" +
            "import com.siimkinks.sqlitemagic.annotation.Database"
      )
    project.resolve("application/build.gradle.kts").appendText(
      flavors + """
        dependencies {
          implementation(project(":prices"))
          testImplementation(project(":feature"))
        }
      """.trimIndent()
    )
    val buildIsolated = { tasks: List<String> ->
      build(project, "-Dorg.gradle.unsafe.isolated-projects=true", "--build-cache", *tasks.toTypedArray())
    }
    val free = ":application:compileFreeDebugKotlin"
    val paid = ":application:compilePaidDebugKotlin"
    val baseline = buildIsolated(
      listOf(free, paid, ":application:migrateFreeReleaseDb", ":prices:compileFreeDebugAndroidTestKotlin")
    )
    assertThat(baseline.task(":feature:kspCommonMainKotlinMetadata")).isNull()
    listOf("catalog/src/commonMain/kotlin/CatalogDatabase.kt", "prices/src/main/kotlin/PricesDatabase.kt")
      .map(project::resolve)
      .forEach { it.edit("val name: String" to "val name: String,\n  val color: String?") }
    buildIsolated(listOf(paid))
    buildIsolated(listOf(free))
    for (variant in listOf("freeDebug", "paidDebug")) {
      assertThat(project.resolve("application/db/debug/$variant/1001.sql").readText()).isEqualTo(
        """ALTER TABLE "product" ADD COLUMN "color" TEXT DEFAULT NULL""" + "\n" +
            """ALTER TABLE "price" ADD COLUMN "color" TEXT DEFAULT NULL""" + "\n"
      )
    }
    buildIsolated(listOf("clean", "cleanSqliteMagicMetadata"))
    val rebuilt = buildIsolated(listOf(free))
    val kspTasks = listOf(
      ":catalog:kspCommonMainKotlinMetadata",
      ":prices:kspFreeDebugKotlin",
      ":application:kspFreeDebugKotlin"
    )
    assertThat(kspTasks.map { rebuilt.task(it)?.outcome })
      .containsExactly(FROM_CACHE, FROM_CACHE, FROM_CACHE)
      .inOrder()
  }

  @Test
  fun `task names do not depend on the language of the computer`() {
    val project = consumer()
    project
      .resolve("gradle.properties")
      .edit("-Xmx2048m" to "-Xmx2048m -Duser.language=tr")
    project.resolve("application/build.gradle.kts").appendText(
      "\n" + """
        android {
          flavorDimensions += "audience"
          productFlavors {
            create("internal") { dimension = "audience" }
          }
        }
      """.trimIndent()
    )

    val embedding = ":application:embedInternalDebugSqliteMagicMigrationScripts"
    val release = ":application:migrateInternalReleaseDb"
    val built = build(project, ":application:compileInternalDebugKotlin", release)

    assertThat(listOf(embedding, release).map { built.task(it)?.outcome })
      .containsExactly(SUCCESS, SUCCESS)
  }

  @Test
  fun `checkouts share generated code but keep their own debug history of a library's database`() {
    val (first, second) = listOf("first", "second").map { name ->
      consumer(name).also { project ->
        val buildFile = project.resolve("application/build.gradle.kts")
        buildFile.writeText(buildFile.readText().toLibrary())
      }
    }
    val database = "application/src/main/kotlin/ApplicationDatabase.kt"
    val compilation = ":application:compileDebugKotlin"
    build(first, "--build-cache", compilation)
    first
      .resolve(database)
      .edit("val name: String" to "val name: String,\n  val note: String?")
    build(first, "--build-cache", compilation)
    build(second, "--build-cache", compilation)
    for (project in listOf(first, second)) {
      project
        .resolve(database)
        .edit("val name: String" to "val name: String,\n  val color: String?")
    }
    first
      .resolve(database)
      .edit(",\n  val note: String?" to "")
    build(first, "--build-cache", compilation)

    val reused = build(second, "--build-cache", compilation)

    assertThat(reused.task(":application:kspDebugKotlin")?.outcome).isEqualTo(FROM_CACHE)
    assertThat(
      listOf(first, second).map { project ->
        project
          .resolve("application/build/generated/sqlitemagic/debug/kotlin/SqliteMagicDatabaseScripts.kt")
          .useLines { lines -> lines.first { "debugDbVersion" in it }.trim() }
      }
    )
      .containsExactly("val debugDbVersion: Int? = 1002", "val debugDbVersion: Int? = 1001")
      .inOrder()
    assertThat(second.resolve("application/db/debug/debug/1001.sql").readText())
      .isEqualTo("""ALTER TABLE "cart" ADD COLUMN "color" TEXT DEFAULT NULL""" + "\n")
  }

  private fun consumer(name: String = "consumer"): File {
    val repository = findRepository()
    val project = temporaryDirectory
      .resolve(name)
      .toFile()
    copyConsumer(
      source = repository.resolve("gradle-plugin/src/test/resources/shared-consumer"),
      destination = project
    )
    repository
      .resolve("gradle/libs.versions.toml")
      .copyTo(project.resolve("gradle/libs.versions.toml"))
    project
      .resolve("gradle.properties")
      .writeText("org.gradle.jvmargs=-Xmx2048m\nkotlin.native.ignoreDisabledTargets=true\n")
    configureSdk(
      repository = repository,
      original = repository.resolve("sqlitemagic-tests"),
      project = project
    )
    return project
  }

  private fun plugins(kotlin: String) = """
    plugins {
      alias(libs.plugins.kotlin.$kotlin)
      alias(libs.plugins.ksp)
      alias(libs.plugins.sqlitemagic)
    }
  """.trimIndent() + "\n"

  private fun migrationScripts(project: File) = project
    .walk()
    .onEnter { it.name != "build" }
    .filter { it.extension == "sql" }
    .associate { it.toRelativeString(project) to it.readText() }

  private fun File.write(vararg files: Pair<String, String>) = files.forEach { (path, text) ->
    val file = resolve(path)
    file.parentFile.mkdirs()
    file.writeText("$text\n")
  }

  private fun String.toLibrary() = edit(
    "alias(libs.plugins.android.application)" to """id("com.android.library")""",
    "    targetSdk = libs.versions.android.target.sdk.get().toInt()\n" to ""
  )

  private fun File.edit(vararg replacements: Pair<String, String>) = writeText(readText().edit(*replacements))

  private fun String.edit(vararg replacements: Pair<String, String>) = replacements.fold(this) { text, (old, new) ->
    check(old in text) { "$old is missing in $this" }
    text.replace(old, new)
  }

  private fun build(project: File, vararg tasks: String): BuildResult = GradleRunner
    .create()
    .withProjectDir(project)
    .withArguments(tasks.toList() + listOf("--configuration-cache", "--console=plain", "--stacktrace"))
    .forwardOutput()
    .build()
}
