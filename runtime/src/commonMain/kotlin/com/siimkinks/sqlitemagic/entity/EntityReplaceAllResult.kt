package com.siimkinks.sqlitemagic.entity

/**
 * Outcome of making the rows of a table match a list of entities.
 *
 * The counts are of the rows of the table itself, not of the rows of related entities.
 *
 * @property inserted Number of entities that had no row and were inserted
 * @property updated Number of entities whose row had other values and was updated
 * @property deleted Number of rows deleted because no entity matched them, without the rows that a foreign key deletes
 * @property unchanged Number of entities whose row already had the same values, so nothing was written
 */
data class EntityReplaceAllResult(
  val inserted: Int,
  val updated: Int,
  val deleted: Int,
  val unchanged: Int
)
