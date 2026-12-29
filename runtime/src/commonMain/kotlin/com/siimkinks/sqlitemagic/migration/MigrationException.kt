package com.siimkinks.sqlitemagic.migration

/**
 * Failure of a migration script.
 *
 * @property fromVersion Database version before the migration
 * @property toVersion Database version after the migration
 * @property stepVersion Database version of the step whose script failed
 * @property resourceName File name of the script that failed
 * @property physicalLine Line of the script where it failed, starting from 1
 * @property statementNumber Number of the statement that failed among the script's executable statements, starting
 *     from 1
 * @property statementText The statement that failed, up to its first 500 characters, or `null` when the script
 *     failed outside a statement, for example when it could not be read
 * @param cause The exception the script failed with
 */
class MigrationException(
  val fromVersion: Int,
  val toVersion: Int,
  val stepVersion: Int,
  val resourceName: String,
  val physicalLine: Int,
  val statementNumber: Int,
  val statementText: String?,
  cause: Exception
) : IllegalStateException(
  "Error executing migration script $resourceName at line $physicalLine " +
      "(statement $statementNumber, migration $fromVersion -> $toVersion, step $stepVersion)" +
      statementText?.let { ": $it" }.orEmpty(),
  cause
)
