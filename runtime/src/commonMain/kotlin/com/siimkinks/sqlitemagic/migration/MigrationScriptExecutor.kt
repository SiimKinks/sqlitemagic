package com.siimkinks.sqlitemagic.migration

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import com.siimkinks.sqlitemagic.internal.SqlUtil.quoteSqlIdentifier

internal class MigrationScriptExecutor(
  private val scripts: MigrationScripts,
  private val connection: SQLiteConnection
) {
  fun execute(
    plan: MigrationPlan,
    createTargetViews: () -> Unit,
    onScript: (MigrationResource) -> Unit
  ) {
    connection.execSQL("PRAGMA defer_foreign_keys = ON")
    for (name in persistentViewNames()) {
      try {
        connection.execSQL("DROP VIEW IF EXISTS main.${quoteSqlIdentifier(name)}")
      } catch (exception: Exception) {
        throw IllegalStateException("Error removing persistent view $name", exception)
      }
    }
    for ((toVersion, sqlResources) in plan.steps) {
      for (resource in sqlResources) {
        executeScript(
          plan = plan,
          stepVersion = toVersion,
          resource = resource,
          onScript = onScript
        )
      }
    }
    createTargetViews()
  }

  private fun persistentViewNames() = connection
    .prepare("SELECT name FROM main.sqlite_master WHERE type = 'view'")
    .use { statement ->
      buildList {
        while (statement.step()) {
          add(statement.getText(0))
        }
      }
    }

  private fun executeScript(
    plan: MigrationPlan,
    stepVersion: Int,
    resource: MigrationResource,
    onScript: (MigrationResource) -> Unit
  ) {
    var lineNumber = 1
    var statementNumber = 0
    fun failure(
      cause: Exception,
      statementText: String? = null
    ) = MigrationException(
      fromVersion = plan.fromVersion,
      toVersion = plan.toVersion,
      stepVersion = stepVersion,
      resourceName = resource.name,
      physicalLine = lineNumber,
      statementNumber = statementNumber + 1,
      statementText = statementText,
      cause = cause
    )

    val script = try {
      scripts.open(resource) ?: return
    } catch (exception: Exception) {
      throw failure(cause = exception)
    }
    try {
      script.use {
        onScript(resource)
        script.lines
          .withIndex()
          .forEach { (index, line) ->
            lineNumber = index + 1
            if (line.isNotBlank() && !line.isSqlComment()) {
              try {
                require(
                  !TRANSACTION_END.matchesAt(
                    input = line,
                    index = 0
                  )
                ) { "Migration statement ends the upgrade's transaction, which the migration caller owns" }
                connection.execSQL(line)
              } catch (exception: Exception) {
                throw failure(
                  cause = exception,
                  statementText = line.take(500)
                )
              }
              statementNumber++
            }
          }
        check(resource.allowEmpty || statementNumber > 0) {
          "Migration script contains no executable statements"
        }
      }
    } catch (exception: MigrationException) {
      throw exception
    } catch (exception: Exception) {
      throw failure(cause = exception)
    }
  }

  private fun String.isSqlComment() = trimStart().startsWith("--")
}

private const val GAP = """(?:\s|/\*.*?\*/)"""
private val TRANSACTION_END = Regex(
  """(?i)(?:$GAP|\uFEFF)*(?:COMMIT|END|ROLLBACK(?!$GAP+(?:TRANSACTION$GAP+)?TO\b))(?![\w$]|[^\u0000-\u007F])"""
)
