package com.siimkinks.sqlitemagic.entity

import com.siimkinks.sqlitemagic.Unique
import com.siimkinks.sqlitemagic.exception.OperationFailedException
import com.siimkinks.sqlitemagic.internal.SQLException

/**
 * Builder for an operation that makes the rows of a table match a list of entities, identified by a provided unique
 * column.
 *
 * Entities without a row are inserted, rows with other values are updated, and rows that match no entity are deleted.
 * Rows that already have the same values are not written, so they run no triggers. Recursively handled related entities
 * are written the same way, but their rows are never deleted.
 *
 * @param P Parent table type
 */
interface EntityReplaceAllByColumnBuilder<P> : EntityReplaceAllOperationBuilder<EntityReplaceAllByColumnBuilder<P>> {
  /**
   * Execute this configured operation against a database inside one transaction, using the provided column to identify
   * each entity row. Observed queries are notified only of the tables that changed.
   *
   * An empty list deletes every row that [where] selects, or every row of the table without it.
   *
   * Rows are deleted before entities are written, so that an entity can take over a unique value of a deleted row.
   * They are deleted afterwards when a foreign key of a written table or a registered trigger could otherwise delete
   * rows that move away from a deleted row.
   *
   * @param byColumn Generated non-null unique column of the table for this operation
   * @return Number of inserted, updated, deleted and unchanged rows
   * @throws SQLException when SQLite rejects a write, for example on a constraint violation; every change of the
   *     operation is undone
   * @throws OperationFailedException when SQLite completes a write of an entity without writing its row; every change
   *     of the operation is undone
   */
  fun execute(byColumn: Unique<P>): EntityReplaceAllResult
}
