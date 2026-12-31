# Models

See [relationships](relationships.md) for related objects, foreign keys and cascades, and [views](views.md)
for query-backed models.

## Contents

- [Tables](#tables)
- [IDs](#ids)
- [Columns, nullability and defaults](#columns-nullability-and-defaults)
- [Supported types and transformers](#supported-types-and-transformers)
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
| `@Id val id: Long? = null` | SQLite generates the ID with `INTEGER PRIMARY KEY AUTOINCREMENT`. |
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
- Lead each foreign key index with its referencing columns ([Foreign keys](relationships.md#foreign-keys)).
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
| Bulk writes | `Books.insert(…)`, `persist`, `update`, `replaceAll`, `delete`, `deleteTable` | Append `s` always. |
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
