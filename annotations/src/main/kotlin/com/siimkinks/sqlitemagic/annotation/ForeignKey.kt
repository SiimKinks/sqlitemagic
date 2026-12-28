package com.siimkinks.sqlitemagic.annotation

import com.siimkinks.sqlitemagic.annotation.ForeignKeyAction.NO_ACTION
import kotlin.annotation.AnnotationRetention.BINARY
import kotlin.annotation.AnnotationTarget.CLASS
import kotlin.annotation.AnnotationTarget.FIELD
import kotlin.reflect.KClass

/**
 * Defines a foreign key: SQLite rejects rows whose referenced row does not exist, and applies the actions when a
 * referenced row is deleted or its referenced columns change. Any foreign key turns on enforcement for the database.
 *
 * On a relationship, the annotation references the related model's [Id]:
 * ```
 * @Table
 * data class Book(
 *   @Id val id: Long? = null,
 *   @Index @ForeignKey(onDelete = CASCADE) val author: Author,
 *   @Index @ForeignKey(Publisher::class) val publisherId: Long
 * )
 * ```
 *
 * On any other property, [references] names the table, as for `publisherId`. Such a property loads and writes no
 * related object.
 *
 * On a [Table] class, the annotation defines a foreign key of several [columns], which reference the columns of a
 * unique [Index]:
 * ```
 * @Table
 * @Index
 * @ForeignKey(
 *   references = Project::class,
 *   columns = ["tenant_id", "project_id"],
 *   referencedColumns = ["tenant_id", "id"],
 *   onDelete = CASCADE
 * )
 * data class Task(
 *   val tenantId: Long,
 *   val projectId: Long
 * )
 * ```
 *
 * The referenced row must exist when a row is written, or when the transaction commits if the foreign key is
 * [deferred]. A row with NULL in any of the columns references nothing.
 *
 * Index the columns with [Index]: deleting a referenced row looks up the rows that reference it, and reads their whole
 * table without an index. So does every entity update of the referenced row, unless only its [Id] or [RowId] is
 * referenced. The build warns about unindexed foreign keys.
 *
 * A non-null column with a foreign key has no implicit default, so adding one to an existing table deletes the table's
 * rows in the generated migration, unless [Column.defaultValue] is defined.
 *
 * See [SQLite documentation: Foreign Key Support](https://www.sqlite.org/foreignkeys.html).
 *
 * @property references Referenced [Table] of the same module. Must be omitted on a relationship.
 *
 * @property referencedColumns Names of the referenced columns, which must be an [Id], [RowId] or [Unique] column, or
 *     the columns of a unique [Index]. Defaults to the [Id] of the referenced table. Must be omitted on a relationship
 *     and defined on a class.
 *
 * @property onDelete What happens to the rows that reference a deleted row. Replacing a row on conflict deletes it too.
 *
 * @property onUpdate What happens to the rows that reference a row whose referenced columns change.
 *
 * @property deferred Whether the foreign key is checked when the transaction commits instead of when a statement ends.
 *
 * @property columns Names of this table's columns, in the order of [referencedColumns]. Only valid on a class.
 */
@Target(CLASS, FIELD)
@Retention(BINARY)
@Repeatable
annotation class ForeignKey(
  val references: KClass<*> = Nothing::class,
  val referencedColumns: Array<String> = [],
  val onDelete: ForeignKeyAction = NO_ACTION,
  val onUpdate: ForeignKeyAction = NO_ACTION,
  val deferred: Boolean = false,
  val columns: Array<String> = []
)
