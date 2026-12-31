package com.siimkinks.sqlitemagic.entity

import com.siimkinks.sqlitemagic.exception.OperationFailedException
import com.siimkinks.sqlitemagic.internal.SQLException

/**
 * Builder for an operation that makes the rows of a table match a list of entities.
 *
 * Entities without a row are inserted, rows with other values are updated, and rows that match no entity are deleted.
 * Rows that already have the same values are not written, so they run no triggers. Recursively handled related entities
 * are written the same way, but their rows are never deleted.
 *
 * An insert does not write an auto-increment ID, so entities with IDs from elsewhere, such as a server, can overwrite
 * each other. Declare such an ID with `@Id(autoIncrement = false)`, or identify the rows with [byColumn].
 */
interface EntityReplaceAllBuilder :
  EntityReplaceAllOperationBuilder<EntityReplaceAllBuilder>,
  EntityOperationByColumnBuilder<EntityReplaceAllBuilder> {
  /**
   * Execute this configured operation against a database inside one transaction. Observed queries are notified only
   * of the tables that changed.
   *
   * An empty list deletes every row that [where] selects, or every row of the table without it.
   *
   * Rows are deleted before entities are written, so that an entity can take over a unique value of a deleted row.
   * They are deleted afterwards when a foreign key of a written table or a registered trigger could otherwise delete
   * rows that move away from a deleted row.
   *
   * @return Number of inserted, updated, deleted and unchanged rows
   * @throws SQLException when SQLite rejects a write, for example on a constraint violation; every change of the
   *     operation is undone
   * @throws OperationFailedException when SQLite completes a write of an entity without writing its row; every change
   *     of the operation is undone
   */
  fun execute(): EntityReplaceAllResult
}
