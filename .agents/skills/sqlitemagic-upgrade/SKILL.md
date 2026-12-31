---
name: sqlitemagic-upgrade
description: >-
  Port Android apps and libraries from SqliteMagic 2.x or 0.x to 3.x. Use for dependency bumps, sqliteFactory,
  legacy Select.from, Update.table, Delete.from or @ViewQuery code, post-upgrade compile errors, behavior changes
  and the first release for installed databases. Use sqlitemagic for routine work and later schema changes on 3.x.
  Also use when a request only says "bump SqliteMagic" or "update the queries" in a legacy project.
  Excludes development of SqliteMagic itself.
---

# Upgrade to SqliteMagic 3

A clean build catches API changes. Queries can still return different rows, transactions can commit different
writes and migrations can delete data. Check each of these separately.

## Inventory before editing

Record the current library and database versions, shipped variants, driver or custom helper, reactive library
and source sets. Include tests, Java callers, migration assets, backup rules and code that copies database files.

Run these commands from the consumer repository. They search tracked files only. Follow wrappers and aliases,
inspect ignored query results and check untracked sources separately. Search results are a starting point.

```bash
git grep -lE 'sqlitemagic|androidx[.]sqlite|rxjava' -- '*.gradle*' '*.toml' '*.kt' '*.java'
git grep -nE \
  -e 'usingConnection|queryDeep|mapTo|readAs|observe|inTransaction|markSuccessful' \
  -e '[.](count|sum|avg|join|leftJoin|union|unionAll|intersect|except|toCursor)' \
  -e '(^|[^[:alnum:]_])(SELECT|UPDATE|DELETE|JOIN|LEFT_OUTER_JOIN|WITH_ARGS)([^[:alnum:]_]|$)' \
  -e 'Select[.]|Update[.]|Delete[.]|@ViewQuery|sqliteFactory|SupportSQLite|onDeleteCascade' \
  -e 'OperationFailedException|SQLiteConstraintException|newTransaction|scheduleRxQueriesOn' \
  -e 'asColumn|asRawColumn|[.]expr|toColumn|toTable|inTable|toNotNullable|toExpr|setNullable' \
  -e 'WITH_CONFLICT_ALGORITHM|`(is|in|as)`|[.](isNot|greater|less|notIn|notLike|glob|notGlob|between|notBetween)' \
  -e 'OpenHelperFactory|DbDowngrader|MigrationDatabase|BooleanTransformer|logQueryTime|logWarning' \
  -e 'Cursor|getFromCurrentPosition|QueryObservable|[.]run[(]|Compiled.*(Select|Update|Delete)' \
  -e 'Query[.]Mapper|OrderingTerm|NotNullable|(Numeric|Boolean|Complex|Function|Raw|Selection)Column' \
  -e '[.](asc|desc|isNull|isNotNull)[(]|(^|[^[:alnum:]_])Expr([^[:alnum:]_]|$)' \
  -- '*.kt' '*.java'
git ls-files '*assets/*.sql' '*backup*.xml' '*extraction*.xml'
```

Flag joins, aliases, division, aggregates, counts, nested and compound queries, raw reads of views and entity
error handlers for the behavior pass. Some of these need no syntax changes.

Read the 3.x [changelog](https://github.com/SiimKinks/sqlitemagic/blob/3.x/CHANGELOG.md). For 0.x, also apply
the 2.0.0 changes, including KSP and the minimum Android API. In the SqliteMagic repository, inspect legacy code
with `git show 2.0.0:<path>`. For a worked example, run
`git diff 2.0.0 3.1.0 -- sqlitemagic-sample`. The diff also adds full-text search.

## 1. Update setup and regenerate

Follow [setup](references/setup.md). Upgrade the plugin and all SqliteMagic artifacts together. Regenerate tables,
columns and readers before porting callers. Keep the existing reactive library and use `FrameworkSQLiteDriver` for
a standard Android helper. A custom helper needs a compatible driver. Confirm any change of SQLite engine.

## 2. Port callers

| Legacy code | Reference |
| --- | --- |
| SELECT, joins, ordering, subqueries, compounds, result mapping | [Queries](references/queries.md) |
| Predicates, values, fragments, aggregates, text and arithmetic | [Expressions](references/expressions.md) |
| Raw SQL, writes, views, types, Cursor, Logger | [Statements and types](references/statements-and-types.md) |
| Reactive imports, transaction blocks, connection settings | [Setup](references/setup.md) |

- Port Java query builders and Java `@View` models to Kotlin. Public Java table models remain supported.
- Rewrite calls directly. Avoid compatibility wrappers that hide changed behavior. Prefer inferred types.
- Keep fluent calls fluent and infix calls infix. Use uppercase SQL names and parenthesize infix operands.
  Select before `FROM`, put `DISTINCT` immediately after `SELECT` and put `ON` or `USING` after the joined source.
- Chain or reassign each immutable query. Apply `queryDeep()`, `readAs`, `mapTo` and `usingConnection` after
  clauses and before terminals. Previously, a discarded `queryDeep()` or `usingConnection()` still took effect.
- Import the `observe` and `run` extensions from the adapter package. Replace `Cursor` reads with `useRows`.
- Compile each affected source set, including tests, against regenerated code.

## 3. Check behavior even where no edits were needed

Review both lists for a full upgrade. For a targeted fix, follow the relevant sections.

- [Query behavior](references/behavior.md) covers bindings, arithmetic, aggregates, counts, joins, partial
  entities, nested queries, compounds and views. For example, legacy `Select.sum` used `TOTAL`, not `SUM`.
- [Runtime behavior](references/runtime.md) covers exceptions, writes, transaction rollback, observation,
  drivers, schema and migration changes.

Preserve existing behavior when possible. For decisions that affect users, show the old and new results and
confirm the intended outcome. Fix nullability and ambiguity at the source. Avoid `!!`, broad catches and casts
that hide the difference. Run the existing tests for migrated code. Add focused SQLite tests for uncovered
changes in preparation, values, failures and transaction outcomes.

## 4. Upgrade installed databases

If a database survives the app update, follow [the release procedure](references/database-upgrade.md).
Preview the migration, resolve data-loss warnings, raise `@Database(version)`, run `migrate<Variant>Db` and
include the release snapshot and script together. A version bump alone leaves installed tables without the
new constraints. Skip this step for disposable databases and apps that have never shipped.

For installed databases, run JVM migration tests after generating the release. Upgrade a populated installation
of the last shipped version in place on a device or emulator and verify affected tables and views.

## Report verification

List changed files, behavior decisions, migration warnings and resolutions, open decisions and untested paths.
Claim parity only for behavior verified by tests.
