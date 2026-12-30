package com.siimkinks.sqlitemagic.migration

import androidx.sqlite.SQLiteConnection
import java.io.FileNotFoundException
import java.io.InputStreamReader
import java.nio.charset.CodingErrorAction

/**
 * Executor of migration plans.
 *
 * It does not open a transaction; run it in one so that a failed migration is rolled back.
 *
 * @param resources Source of the migration scripts
 * @param connection Connection to the database being migrated
 */
class MigrationExecutor(
  resources: MigrationResources,
  connection: SQLiteConnection
) {
  private val executor = MigrationScriptExecutor(
    scripts = resources.asScripts(),
    connection = connection
  )

  /**
   * Execute the migration plan.
   *
   * Foreign key violations are checked when the transaction commits instead of after each statement, so a script can
   * leave violations that later statements resolve.
   *
   * The persistent views of the database are dropped first, so that the scripts can change the tables the views
   * select from. The scripts of each step then run in order, and [createTargetViews] creates the views of the target
   * schema. A missing optional script is skipped.
   *
   * @param plan The migration plan
   * @param createTargetViews Function that creates the views of the target schema
   * @param onScript Function that is called before each existing script runs
   * @throws MigrationException if a required script is missing, a script cannot be read or has no statements when
   *     it must have them, or a statement fails
   * @throws IllegalStateException if a view cannot be dropped
   */
  fun execute(
    plan: MigrationPlan,
    createTargetViews: () -> Unit,
    onScript: (MigrationResource) -> Unit = {}
  ) = executor.execute(
    plan = plan,
    createTargetViews = createTargetViews,
    onScript = onScript
  )
}

internal fun MigrationResources.asScripts() = MigrationScripts { resource ->
  try {
    open(resource)
  } catch (exception: FileNotFoundException) {
    when {
      resource.required -> throw exception
      else -> null
    }
  }?.let { stream ->
    val reader = InputStreamReader(
      stream,
      Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
    ).buffered()
    MigrationScript(
      lines = reader.lineSequence(),
      source = reader
    )
  }
}
