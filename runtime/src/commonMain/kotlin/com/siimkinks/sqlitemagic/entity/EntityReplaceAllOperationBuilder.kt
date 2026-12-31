package com.siimkinks.sqlitemagic.entity

import androidx.annotation.CheckResult
import com.siimkinks.sqlitemagic.SqlExpression

interface EntityReplaceAllOperationBuilder<R> : ConnectionProvidedOperation<R> {
  /**
   * Limit the rows that this operation can delete to the rows that match the predicate.
   *
   * Without it every row of the table that matches no entity is deleted. The predicate selects the rows before
   * anything is written, and it limits only the deletion: entities are written whether or not they match it.
   *
   * Example:
   * ```
   * Books
   *     .replaceAll(booksOfAuthor)
   *     .where(BOOK.AUTHOR IS authorId)
   *     .execute()
   * ```
   *
   * @param predicate Expression over the columns of the table for this operation
   * @return Operation builder
   */
  @CheckResult
  fun where(predicate: SqlExpression<Boolean, *, *>): R

  /**
   * Configure this operation to ignore `null` values inside entities: an existing row keeps the stored values of these
   * columns, and they do not count as a difference.
   *
   * @return Operation builder
   */
  @CheckResult
  fun ignoreNullValues(): R
}
