package com.siimkinks.sqlitemagic.annotation

/**
 * What SQLite does with the rows that reference a row when that row is deleted or its referenced columns change.
 */
enum class ForeignKeyAction {
  /**
   * The change fails if rows still reference the old values when the statement ends, or when the transaction commits if
   * the constraint is deferred.
   */
  NO_ACTION,

  /**
   * The change fails at once if rows reference the old values.
   */
  RESTRICT,

  /**
   * The referencing columns become NULL.
   */
  SET_NULL,

  /**
   * The referencing columns get their default values.
   */
  SET_DEFAULT,

  /**
   * The referencing rows are deleted with the row, and get the new values when its referenced columns change.
   */
  CASCADE
}
