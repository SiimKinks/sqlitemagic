# Relationships and foreign keys

See [models](models.md) for IDs and column types and [entity operations](entity-operations.md) for recursive writes.

## Contents

- [Relationships](#relationships)
- [Foreign keys](#foreign-keys)

## Relationships

A property whose type is another `@Table` model is a relationship: the column stores the target's `@Id`, and reads
rebuild the object.

```kotlin
@Table
data class Book(
  @Id val id: Long? = null,
  val title: String,
  val pages: Int,
  @Index
  @ForeignKey(onDelete = CASCADE)
  val author: Author,
  val editor: Author? = null,
  @Column(defaultValue = "0")
  val status: BookStatus = BookStatus.DRAFT
)
```

- `BOOK.AUTHOR` is the field of the stored ID and compares with the target's ID type: `BOOK.AUTHOR IS authorId`,
  `BOOK.AUTHOR IS AUTHOR.ID`. The target must declare an `@Id`.
- `handleRecursively = true` (the default): `insert`, `update` and `persist` write the related object too, in one
  transaction, and reads load it (unless it can be built from its ID, see Reads below). With
  `@Column(handleRecursively = false)` only the ID is written and read; the target is rebuilt from its ID
  alone, so all its other constructor parameters must be nullable or have defaults.
  Use it for references to rows owned elsewhere (written by their own code), for large targets, and to break cycles.
- Relationship cycles, including self-references (`val parent: Category?`), require `handleRecursively = false` on at
  least one edge of the cycle; the processor reports the cycle and the fix.
- A relationship is a constraint only with `@ForeignKey` ([Foreign keys](#foreign-keys)); add it to every relationship
  that must not dangle. Without it the column stores a plain ID, and deleting the referenced row leaves it dangling: a
  deep read of such a row reads the related object as ID-only where possible, `null` for a nullable property, and
  otherwise throws.
- Writing a parent writes its related objects as they are in memory: a related object built from its ID alone (a
  shallow read, see below) writes `null` or its Kotlin defaults over that row's other columns when the parent is
  updated or persisted. `persist().ignoreNullValues()` keeps only the `null` ones; read with `queryDeep()`, or make the
  relationship `handleRecursively = false` ([entity-operations.md](entity-operations.md#related-objects)).
- Reads: an entity query loads a related object in full, through an automatic `LEFT JOIN`, unless all its other
  constructor parameters are nullable or defaulted, in which case it is built from the stored ID alone. `queryDeep()`
  loads every recursively handled related object in full, at every depth, in the same single statement
  ([queries.md](queries.md#entity-queries)).

## Foreign keys

`@ForeignKey` makes SQLite reject rows whose referenced row does not exist, and says what happens to them when that row
is deleted or its key changes. Any foreign key turns on enforcement for the whole database.

```kotlin
@Table
data class Loan(
  @Id val id: Long? = null,
  @Index
  @ForeignKey(onDelete = RESTRICT)
  val book: Book,
  @Index
  @ForeignKey(Member::class, onDelete = CASCADE)
  val memberId: Long,
  @Index
  @ForeignKey(Branch::class, referencedColumns = ["code"], onDelete = SET_NULL, onUpdate = CASCADE)
  val branchCode: String? = null
)
```

- On a relationship it references the related model's `@Id`, in both `handleRecursively` modes; `references` and
  `referencedColumns` are errors there.
- On any other property, name the table: `@ForeignKey(Member::class)`. The property stays a plain value: no related
  object is loaded or written, and joins are explicit. It references the table's `@Id`; `referencedColumns` names
  another `@Unique`, `@RowId` or uniquely indexed column instead.
- A foreign key of several columns goes on the class, with column names in matching order, and references the columns of
  a unique index:

```kotlin
@Table
@Index("index_task_project")
@ForeignKey(
  references = Project::class,
  columns = ["tenant_id", "project_number"],
  referencedColumns = ["tenant_id", "number"],
  onDelete = CASCADE
)
data class Task(
  @Id val id: Long? = null,
  @Column(belongsToIndex = "index_task_project")
  val tenantId: Long,
  @Column(belongsToIndex = "index_task_project")
  val projectNumber: Long,
  val title: String
)
```

- The referenced `@Table` must be in the same module. A temporary table can only reference temporary tables, and a
  persistent one persistent tables.
- A row with NULL in any of its columns references nothing and is always accepted.
- Index the columns, as the first columns of an index: deleting or replacing a referenced row looks up the rows that
  reference it, and without such an index each lookup scans the whole table. When the key is not the `@Id` or `@RowId`,
  every entity update of the referenced row does the same, even if the key keeps its value. The compiler warns about a
  missing index, and about referenced columns that are not unique, which fails every write with "foreign key mismatch".
- A non-null column with a foreign key has no implicit default. `SET_DEFAULT` uses `@Column(defaultValue)`.
- An auto-increment `@Id` that is also a foreign key stores the value of the property instead of a generated ID.

| Action | When the referenced row is deleted (`onDelete`) or its key changes (`onUpdate`) |
| --- | --- |
| `NO_ACTION` (the default) | fails if rows still reference it when the statement ends, or at commit when `deferred` |
| `RESTRICT` | fails at once, `deferred` or not |
| `CASCADE` | deletes the rows that reference it, or gives them the new key |
| `SET_NULL` | sets their columns to NULL; needs nullable properties |
| `SET_DEFAULT` | sets their columns to the default, which must reference an existing row |

- Write the referenced row first: recursive inserts and `persist()` do, with `handleRecursively = false` and plain
  columns the caller does. Tables that reference each other need a nullable column filled afterwards, or
  `deferred = true`, which checks at commit; the transaction's end then throws, not the write that caused it.
- `CONFLICT_REPLACE` deletes the row it replaces, so on a referenced row it cascades, clears or fails like a delete.
  With `NO_ACTION` rows keep their reference if the new row has the same key. Prefer `persist()` or an UPSERT.
- `CONFLICT_IGNORE` does not skip foreign key violations; they still throw.
- `execute()` counts the statement's own rows, not the ones an action changed. Observers of those tables are notified.
- `SET_NULL` can clear a column of a nullable `@Embedded` value whose property is non-null. The value can then no
  longer be read; make the property nullable.
