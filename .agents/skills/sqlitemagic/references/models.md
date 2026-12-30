# Models

Tables, columns, IDs, relationships, embedded values, custom types, and what the processor generates from them.
Views are in [views.md](views.md).

## Contents

- [Tables](#tables)
- [IDs](#ids)
- [Columns, nullability and defaults](#columns-nullability-and-defaults)
- [Supported types and transformers](#supported-types-and-transformers)
- [Relationships](#relationships)
- [Foreign keys](#foreign-keys)
- [Embedded values](#embedded-values)
- [Unique columns and indexes](#unique-columns-and-indexes)
- [Full-text indexes](#full-text-indexes)
- [Generated code](#generated-code)

## Tables

```kotlin
@Table
data class Author(
  @Id val id: Long? = null,
  val name: String,
  val nickname: String? = null
)
```

- No base class or interface. A table model is either constructor-backed (every persisted property is a primary
  constructor parameter; data classes are the norm) or mutable (a no-argument constructor and `var` properties).
  Prefer immutable data classes.
- The table name is the class name in lower snake case (`BookReview` → `book_review`; nested classes prefix their
  enclosing names). `@Table("name")` overrides it, as `@Column("name")` overrides a column's.
- Every property with a backing field is persisted (`persistAll = true`); exclude one with `@IgnoreColumn`. With
  `@Table(persistAll = false)`, only `@Id`, `@RowId`, `@Column`, `@Embedded`, `@FullText` and `@ForeignKey`
  properties are persisted.
- `@Table(options = [TableOption.WITHOUT_ROWID])` stores rows by the declared `@Id`; use it for tables keyed by a
  non-integer ID that are read by key. `TableOption.TEMPORARY` creates the table per connection in the temporary
  database: it starts empty on every open and is not shared between connections.
- Keep models plain data. Behavior that needs the database (queries, statements) goes into the companion object or a
  repository, as functions returning queries.

## IDs

| Declaration | Meaning |
| --- | --- |
| `@Id val id: Long? = null` | SQLite assigns the row ID on insert (`INTEGER PRIMARY KEY AUTOINCREMENT`); `null` until saved. The usual choice |
| `@Id(autoIncrement = false) val id: Long` | the app assigns IDs, for example server IDs |
| `@Id val id: String` | text key (a UUID, a server key); never auto-generated |
| `@Id val id: String` with `@RowId val rowId: Long? = null` | text key plus a declared row ID that `VACUUM` and a dump and restore keep: the row ID is the `INTEGER PRIMARY KEY`, the ID is `UNIQUE` |
| `@Id val id: AccountId` | a transformed type (a value class or wrapper); stored as its transformer's storage type |
| no `@Id` | an append-only or link table; insert plus explicit UPDATE/DELETE statements |

- Auto-increment applies by default when the ID stores as INTEGER and the generated code can convert the row ID back;
  explicit `true` demands it, explicit `false` turns it off. BLOB IDs are not allowed.
- An immutable model does not get its generated ID back: read it from the insert result
  (`(result as EntityInsertResult.Inserted).rowId`) or query the row again. A mutable model's `var id` is assigned after
  insert. Inside one `insert()`/`persist()` of an object graph, newly generated IDs of related objects are used for the
  foreign keys automatically.
- An ID that is a row-ID alias (`Long?` auto-increment) or a `WITHOUT ROWID` key is never NULL once stored, so
  `BOOK.ID` selects as `Long` although the property is `Long?`.
- `@RowId` goes beside an `@Id` that does not store as INTEGER (text or real, including a transformed type stored as
  one of them); an INTEGER `@Id` already is the row ID, and a table without an `@Id` declares
  `@Id val id: Long? = null` instead. The property is `Long?`, in a rowid table (not `WITHOUT_ROWID` or `TEMPORARY`),
  at most one per table, not inside an embedded value, and without `@Id`, `@Unique`, `@Index`, `@IgnoreColumn` or
  `@Column(defaultValue / belongsToIndex)`. The `@Id` stays the key of lookups, relationships and entity operations.
  Entity operations never write the row ID: SQLite assigns it on insert, the insert result's `rowId` returns it and a
  `var rowId` is assigned; update and persist keep it. `CONFLICT_REPLACE` deletes the old row, so the replacement gets
  a new row ID. Its generated field (`ROW_ID` for `rowId`) selects as `Long`.
- A table without an ID but with a non-null single-column `@Unique` property supports update, persist and delete by
  that column: `entity.update().execute(ACCOUNT_SETTINGS.ACCOUNT_KEY)`
  ([entity-operations.md](entity-operations.md#tables-without-an-id)).

## Columns, nullability and defaults

- A non-null property is a `NOT NULL` column; a nullable property a nullable column. A column inside a nullable
  `@Embedded` value is nullable. Selected fields keep the property's type: `SELECT COLUMN BOOK.TITLE FROM BOOK` reads
  `List<String>`.
- Make a property nullable only when "no value" is a real state. Nullable columns cost NULL handling in every query
  (`IFNULL`, `.nullable()` lifts, `?:`), and the schema cannot protect the invariant.
- A `NOT NULL` column has an implicit SQL default: `''`, `0`, `0.0`, `X''` (blob), `X'00'` (Byte), `0` for `false`.
  `@Column(defaultValue = "…")` sets another, as SQL text: `"1"`, `"'unknown'"` (quote text). An expression default
  (`CURRENT_TIMESTAMP`) is valid; adding such a column rebuilds the table instead of `ADD COLUMN`.
  The SQL default matters for migrations (it fills the column for existing rows) and for inserts that leave the
  column out: INSERT statements, raw INSERTs and `ignoreNullValues()` inserts. Kotlin default values apply only when
  constructing objects, never in migrations. Keep the two consistent:

  ```kotlin
  @Column(defaultValue = "1")
  val pageSize: Int = 1
  ```

- A non-null transformed property needs a `defaultValue` its decoder accepts, such as
  `@Column(defaultValue = "0")` for `BookStatus`. The implicit default is the storage type's (such as `''` or `0`).
  When the decoder rejects it, existing rows that a migration fills with it throw on every read. The build warns when
  a migration fills a transformed column with its implicit default.

- A required relationship or other foreign key column, a `@Unique` column and a column of a unique index have no
  implicit default: adding one to an existing table makes the migration delete that table's rows. Add such a column as
  nullable when the table holds data that must survive. An explicit default also keeps the rows for a foreign key (it
  must reference an existing row) or a unique-index column (it must keep the index unique). `@Unique` ignores
  `defaultValue`, except on a foreign key column, where it must keep the column unique.
- The column name is the property name in snake case (`firstName` → `first_name`). Renaming a property renames the
  column, which the migration treats as drop plus add: keep the old name with `@Column("old_name")` when the data must
  survive.
- Columns named after SQL keywords (`order`, `group`) work; identifiers are always quoted.

## Supported types and transformers

Built-in column types, with their nullable forms:

| Kotlin | Storage |
| --- | --- |
| `String` | TEXT |
| `Long`, `Int`, `Short` | INTEGER |
| `Boolean` | INTEGER 0/1 (any non-zero reads `true`) |
| `Double`, `Float` | REAL (a NaN DSL value is rejected; a NaN property is stored as NULL, which NOT NULL rejects) |
| `ByteArray`, `Array<Byte>` | BLOB |
| `Byte` | BLOB of one byte |

Any other property type must be a `@Table` model (a relationship), an `@Embedded` value, or a type with a transformer.
Enums, dates, value classes and wrappers need a transformer: a pair of functions annotated `@ObjectToDbValue` and
`@DbValueToObject`, top-level or in an `object`/companion object, not private, suspending or extensions:

```kotlin
enum class BookStatus(val code: Int) {
  DRAFT(0),
  PUBLISHED(1)
}

@ObjectToDbValue
fun bookStatusToDb(value: BookStatus): Int = value.code

@DbValueToObject
fun bookStatusFromDb(value: Int): BookStatus = BookStatus.entries.first { it.code == value }

@JvmInline
value class Isbn(val value: String)

@ObjectToDbValue
fun isbnToDb(value: Isbn): String = value.value

@DbValueToObject
fun isbnFromDb(value: String): Isbn = Isbn(value)
```

- One transformer pair per Kotlin type, used everywhere that type appears: columns, IDs, comparisons, `SET` values,
  parameters. The transformed type cannot itself be a built-in type or a `@Table` model.
- Store enums as an explicitly assigned `Int`, never by `ordinal`: reordering the constants would change what stored
  rows mean. Never change a number that rows already store or reuse one of a removed constant. Set `defaultValue` to
  the number existing rows should get when the column is added, ideally `0`, the implicit SQL default.
- Keep the stored form of an enum that a released app already stores. Changing it, removing a constant or renaming one
  stored by `name` leaves the old values in existing rows, which then throw or read as the wrong constant. The
  generated migration does not convert them: update them in the release script
  ([migrations.md](migrations.md#changing-models-safely)), and any `defaultValue` that holds an old value.
- Store instants as epoch milliseconds (`Long`), so they sort and compare in SQL.
- The storage type decides SQL behavior: ordering, `LIKE`, arithmetic and aggregates work on the stored value.
- A transformer is not called for SQL NULL of a nullable property unless its decoder parameter is nullable; write the
  pair non-null unless NULL needs a decoded value. An encoder must not return NULL for a non-null property: SQLite
  rejects it with `NOT NULL constraint failed`.
- For each transformed type the processor generates `SqlType.<TYPE_NAME>` (`SqlType.BOOK_STATUS`, `SqlType.ISBN`) and
  `asValue()`, used where an expression of that type is needed; an inline literal is
  `value.asLiteral(SqlType.BOOK_STATUS)` ([expressions.md](expressions.md#values)). Code in another package imports them
  (`import com.siimkinks.sqlitemagic.BOOK_STATUS`, `import com.siimkinks.sqlitemagic.asValue`).
- Transformers in another Gradle module are registered with `@Database(externalTransformers = [Holder::class])`
  ([setup.md](setup.md#models-in-several-modules)).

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

## Embedded values

`@Embedded` flattens a value object's properties into the table's columns, without a table or join:

```kotlin
data class Address(
  val street: String,
  val city: String
)

@Table
data class Library(
  @Id val id: Long? = null,
  val name: String,
  @Embedded(prefix = "home_")
  val home: Address,
  @Embedded(prefix = "branch_")
  val branch: Address?
)
```

- Columns are the embedded properties' names with every enclosing prefix, exactly as written: `home_street`,
  `branch_city`. Generated fields follow: `LIBRARY.HOME_STREET`, `LIBRARY.BRANCH_CITY`.
- A nullable embedded value stores NULL in all its columns and reads `null` when they are all NULL; its columns are
  nullable whatever the inner types.
- Embedded values nest; `@Column`, `@ForeignKey` and `@IgnoreColumn` work inside them. The `@Embedded` property itself
  takes none of `@Column`, `@Id`, `@RowId`, `@IgnoreColumn`, `@Index`, `@Unique`, `@FullText` and `@ForeignKey`, and
  `@Id` and `@RowId` are not allowed inside an embedded value.
- Prefer `@Embedded` over a transformer that serializes several values into one TEXT column: the values stay
  queryable, sortable and indexable.

## Unique columns and indexes

- `@Unique` on a property adds a UNIQUE constraint. NULLs never conflict. A non-null unique column can identify rows for
  entity operations with `byColumn(…)` or `execute(column)`.
- `@Index` on a property indexes that column; `@Index(unique = true)` makes it a unique index.
- A composite index: `@Index("name")` on the class plus `@Column(belongsToIndex = "name")` on each member; an unnamed
  class-level `@Index` includes every column without a `belongsToIndex`. Its columns follow property declaration
  order.
- Index the columns of every foreign key, as the first columns of an index ([Foreign keys](#foreign-keys)).
- Index what queries filter, join and sort by: relationships used in `WHERE`, columns in frequent `ORDER_BY` with
  `LIMIT`. Each index slows writes and takes space; do not index every column.

```kotlin
@Table
@Index("index_book_author_title", unique = true)
data class Book(
  @Id val id: Long? = null,
  @Column(belongsToIndex = "index_book_author_title")
  @ForeignKey(onDelete = CASCADE)
  val author: Author,
  @Column(belongsToIndex = "index_book_author_title")
  val title: String
)
```

## Full-text indexes

`@FullTextIndex` on a table and `@FullText` on its columns declare an SQLite full-text index that the library keeps in
sync with the table: [full-text-search.md](full-text-search.md).

## Generated code

Build after changing models; KSP generates, in package `com.siimkinks.sqlitemagic`:

| Generated | Example | Use |
| --- | --- | --- |
| Table object and typed fields | `BookTable.Companion.BOOK`, `BOOK.TITLE`, `BOOK.AUTHOR`, `BOOK.all()` | the query DSL |
| Entity operations | `book.insert()`, `book.update()`, `book.persist()`, `book.delete()` | [entity-operations.md](entity-operations.md) |
| Bulk operations | `Books.insert(books)`, `Books.persist(…)`, `Books.update(…)`, `Books.delete(…)`, `Books.deleteTable()` | the model name plus `s`, also after an `s` (`AccountSettingss`) |
| `SqlType` selectors and conversions for transformed types | `SqlType.BOOK_STATUS`, `BookStatus.PUBLISHED.asValue()` | raw SQL, standalone values |
| View table objects | `AUTHOR_STATS` for `@View class AuthorStats` | [views.md](views.md) |
| Full-text index objects | `ArticleFtsTable.Companion.ARTICLE_FTS`, `ARTICLE_FTS.TITLE`, `ARTICLE_FTS.ROWID`, `ARTICLE_FTS.RANK` (FTS5), `MEMO_FTS.LANGUAGE` (FTS4 language ID), `ARTICLE_FTS.terms(input)`, `ARTICLE_FTS.rebuild()` | [full-text-search.md](full-text-search.md#search) |
| The database | `SqliteMagicDatabase` | setup |

- The Gradle plugin, not KSP, generates `SqliteMagicMigrationDatabase` into the unit-test sources of application
  modules for migration tests ([migrations.md](migrations.md)).
- Field names are the column names in upper snake case: `BOOK.TITLE`, `LIBRARY.HOME_STREET`.
- Generated class names must be unique. The build fails when the generated class (`BookTable`, `ArticleFtsTable`) of a
  model, view or full-text index matches another one's or a runtime class such as `FullTextTable`; rename the model,
  its enclosing class or the index.
- Entity operations are `internal` unless the module sets `publicKotlinExtensionFunctions = true`.
- Other KSP processors (Hilt, Moshi) can run in the same module and process the same classes, but keep generated types
  apart: do not use a type that another processor generates in a model, or a SqliteMagic-generated type in a signature
  that another processor reads, such as a Hilt `@Provides` function. Incremental builds cannot see the other side's
  unchanged output and can fail; the next build processes the whole module.
- `Cannot resolve every type used by X` usually means a misspelled or missing type or import in `X`; fix that before
  building again.
- Generated code is plain Kotlin; read it under `build/generated/ksp/<variant>/kotlin/` to check a field's type. Never
  edit or hand-write generated types, `Table`/`Column` instances or anything needing `@InternalSqliteMagicApi`.
