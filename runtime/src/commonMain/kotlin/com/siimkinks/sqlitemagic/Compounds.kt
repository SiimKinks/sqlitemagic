@file:Suppress("FunctionName")

package com.siimkinks.sqlitemagic

import com.siimkinks.sqlitemagic.internal.sql.CompoundOperator
import kotlin.jvm.JvmName

/**
 * Connect together SELECT statements to form a compound SELECT using the UNION operator.
 *
 * The UNION operator works the same way as UNION ALL, except that duplicate rows
 * are removed from the final result set.
 *
 * In a compound SELECT, all the constituent SELECTs must return the same number of result columns. All rows are read
 * the same way as this query's rows. Neither arm can be mapped with a function `mapTo`, which SQL cannot apply to one
 * arm; map the compound instead, as in `(a UNION b).mapTo { … }`. Arms mapped to a table with `mapTo(table)` are
 * allowed. ORDER BY and LIMIT clauses added to the compound SELECT apply to the entire compound SELECT. If [other] is
 * itself a compound SELECT or has its own WITH, ORDER BY or LIMIT clause, it is rendered as `SELECT * FROM (other)`.
 *
 * @param other Connected SELECT statement to form a compound SELECT
 * @return SQL SELECT statement builder
 * @throws IllegalArgumentException if this query or [other] is mapped with a function `mapTo`, if one query selects
 *     an entity where the other does not select an entity of the same table, or if a value or an entity that this
 *     query selects as NOT NULL is nullable in [other]; select such a value with `.nullable()` in this query
 * @see [SQLite documentation: Compound Select Statements](https://www.sqlite.org/lang_select.html#compound)
 */
infix fun <T, S : Selection<T>> SelectQuery<T, S>.UNION(other: SelectQuery<out T, *>) = compound(
  operator = CompoundOperator.UNION,
  other = other
)

/**
 * Connect together SELECT statements to form a compound SELECT using the UNION operator.
 *
 * The UNION operator works the same way as UNION ALL, except that duplicate rows
 * are removed from the final result set.
 *
 * In a compound SELECT, all the constituent SELECTs must return the same number of result columns. All rows are read
 * the same way as this query's rows. Neither arm can be mapped with a function `mapTo`, which SQL cannot apply to one
 * arm; map the compound instead, as in `(a UNION b).mapTo { … }`. Arms mapped to a table with `mapTo(table)` are
 * allowed. ORDER BY and LIMIT clauses added to the compound SELECT apply to the entire compound SELECT. If [other] is
 * itself a compound SELECT or has its own WITH, ORDER BY or LIMIT clause, it is rendered as `SELECT * FROM (other)`.
 *
 * The result is nullable, since [other] selects nullable values.
 *
 * @param other Connected SELECT statement to form a compound SELECT
 * @return SQL SELECT statement builder
 * @throws IllegalArgumentException if this query or [other] is mapped with a function `mapTo`
 * @see [SQLite documentation: Compound Select Statements](https://www.sqlite.org/lang_select.html#compound)
 */
@JvmName("nullableUnion")
infix fun <R, T> SelectQuery<T, ScalarSelection<R, Required, T>>.UNION(
  other: SelectQuery<T?, out ScalarSelection<*, SqlNullable, T?>>
) = nullableCompound(
  operator = CompoundOperator.UNION,
  other = other
)

/**
 * Connect together SELECT statements to form a compound SELECT using the UNION ALL operator.
 *
 * A compound SELECT created using UNION ALL operator returns all the rows from the SELECT
 * to the left of the UNION ALL operator, and all the rows from the SELECT to the right of it.
 *
 * In a compound SELECT, all the constituent SELECTs must return the same number of result columns. All rows are read
 * the same way as this query's rows. Neither arm can be mapped with a function `mapTo`, which SQL cannot apply to one
 * arm; map the compound instead, as in `(a UNION b).mapTo { … }`. Arms mapped to a table with `mapTo(table)` are
 * allowed. ORDER BY and LIMIT clauses added to the compound SELECT apply to the entire compound SELECT. If [other] is
 * itself a compound SELECT or has its own WITH, ORDER BY or LIMIT clause, it is rendered as `SELECT * FROM (other)`.
 *
 * @param other Connected SELECT statement to form a compound SELECT
 * @return SQL SELECT statement builder
 * @throws IllegalArgumentException if this query or [other] is mapped with a function `mapTo`, if one query selects
 *     an entity where the other does not select an entity of the same table, or if a value or an entity that this
 *     query selects as NOT NULL is nullable in [other]; select such a value with `.nullable()` in this query
 * @see [SQLite documentation: Compound Select Statements](https://www.sqlite.org/lang_select.html#compound)
 */
infix fun <T, S : Selection<T>> SelectQuery<T, S>.UNION_ALL(other: SelectQuery<out T, *>) = compound(
  operator = CompoundOperator.UNION_ALL,
  other = other
)

/**
 * Connect together SELECT statements to form a compound SELECT using the UNION ALL operator.
 *
 * A compound SELECT created using UNION ALL operator returns all the rows from the SELECT
 * to the left of the UNION ALL operator, and all the rows from the SELECT to the right of it.
 *
 * In a compound SELECT, all the constituent SELECTs must return the same number of result columns. All rows are read
 * the same way as this query's rows. Neither arm can be mapped with a function `mapTo`, which SQL cannot apply to one
 * arm; map the compound instead, as in `(a UNION b).mapTo { … }`. Arms mapped to a table with `mapTo(table)` are
 * allowed. ORDER BY and LIMIT clauses added to the compound SELECT apply to the entire compound SELECT. If [other] is
 * itself a compound SELECT or has its own WITH, ORDER BY or LIMIT clause, it is rendered as `SELECT * FROM (other)`.
 *
 * The result is nullable, since [other] selects nullable values.
 *
 * @param other Connected SELECT statement to form a compound SELECT
 * @return SQL SELECT statement builder
 * @throws IllegalArgumentException if this query or [other] is mapped with a function `mapTo`
 * @see [SQLite documentation: Compound Select Statements](https://www.sqlite.org/lang_select.html#compound)
 */
@JvmName("nullableUnionAll")
infix fun <R, T> SelectQuery<T, ScalarSelection<R, Required, T>>.UNION_ALL(
  other: SelectQuery<T?, out ScalarSelection<*, SqlNullable, T?>>
) = nullableCompound(
  operator = CompoundOperator.UNION_ALL,
  other = other
)

/**
 * Connect together SELECT statements to form a compound SELECT using the INTERSECT operator.
 *
 * The INTERSECT operator returns the intersection of the results of the left and right SELECTs.
 * Duplicate rows are removed from the results before the result set is returned.
 *
 * In a compound SELECT, all the constituent SELECTs must return the same number of result columns. All rows are read
 * the same way as this query's rows. Neither arm can be mapped with a function `mapTo`, which SQL cannot apply to one
 * arm; map the compound instead, as in `(a UNION b).mapTo { … }`. Arms mapped to a table with `mapTo(table)` are
 * allowed. ORDER BY and LIMIT clauses added to the compound SELECT apply to the entire compound SELECT. If [other] is
 * itself a compound SELECT or has its own WITH, ORDER BY or LIMIT clause, it is rendered as `SELECT * FROM (other)`.
 *
 * @param other Connected SELECT statement to form a compound SELECT
 * @return SQL SELECT statement builder
 * @throws IllegalArgumentException if this query or [other] is mapped with a function `mapTo`, or if one query
 *     selects an entity where the other does not select an entity of the same table
 * @see [SQLite documentation: Compound Select Statements](https://www.sqlite.org/lang_select.html#compound)
 */
infix fun <T, S : Selection<T>> SelectQuery<T, S>.INTERSECT(other: SelectQuery<out T, *>) = compound(
  operator = CompoundOperator.INTERSECT,
  other = other
)

/**
 * Connect together SELECT statements to form a compound SELECT using the INTERSECT operator.
 *
 * The INTERSECT operator returns the intersection of the results of the left and right SELECTs.
 * Duplicate rows are removed from the results before the result set is returned.
 *
 * In a compound SELECT, all the constituent SELECTs must return the same number of result columns. All rows are read
 * the same way as this query's rows. Neither arm can be mapped with a function `mapTo`, which SQL cannot apply to one
 * arm; map the compound instead, as in `(a UNION b).mapTo { … }`. Arms mapped to a table with `mapTo(table)` are
 * allowed. ORDER BY and LIMIT clauses added to the compound SELECT apply to the entire compound SELECT. If [other] is
 * itself a compound SELECT or has its own WITH, ORDER BY or LIMIT clause, it is rendered as `SELECT * FROM (other)`.
 *
 * The result stays not nullable, since the result never contains values that only [other] selects.
 *
 * @param other Connected SELECT statement to form a compound SELECT
 * @return SQL SELECT statement builder
 * @throws IllegalArgumentException if this query or [other] is mapped with a function `mapTo`
 * @see [SQLite documentation: Compound Select Statements](https://www.sqlite.org/lang_select.html#compound)
 */
@JvmName("requiredIntersect")
infix fun <R, T> SelectQuery<T, ScalarSelection<R, Required, T>>.INTERSECT(
  other: SelectQuery<T?, out ScalarSelection<*, SqlNullable, T?>>
) = compound(
  operator = CompoundOperator.INTERSECT,
  other = other
)

/**
 * Connect together SELECT statements to form a compound SELECT using the EXCEPT operator.
 *
 * The EXCEPT operator returns the subset of rows returned by the left SELECT
 * that are not also returned by the right-hand SELECT. Duplicate rows are
 * removed from the results before the result set is returned.
 *
 * In a compound SELECT, all the constituent SELECTs must return the same number of result columns. All rows are read
 * the same way as this query's rows. Neither arm can be mapped with a function `mapTo`, which SQL cannot apply to one
 * arm; map the compound instead, as in `(a UNION b).mapTo { … }`. Arms mapped to a table with `mapTo(table)` are
 * allowed. ORDER BY and LIMIT clauses added to the compound SELECT apply to the entire compound SELECT. If [other] is
 * itself a compound SELECT or has its own WITH, ORDER BY or LIMIT clause, it is rendered as `SELECT * FROM (other)`.
 *
 * @param other Connected SELECT statement to form a compound SELECT
 * @return SQL SELECT statement builder
 * @throws IllegalArgumentException if this query or [other] is mapped with a function `mapTo`, or if one query
 *     selects an entity where the other does not select an entity of the same table
 * @see [SQLite documentation: Compound Select Statements](https://www.sqlite.org/lang_select.html#compound)
 */
infix fun <T, S : Selection<T>> SelectQuery<T, S>.EXCEPT(other: SelectQuery<out T, *>) = compound(
  operator = CompoundOperator.EXCEPT,
  other = other
)

/**
 * Connect together SELECT statements to form a compound SELECT using the EXCEPT operator.
 *
 * The EXCEPT operator returns the subset of rows returned by the left SELECT
 * that are not also returned by the right-hand SELECT. Duplicate rows are
 * removed from the results before the result set is returned.
 *
 * In a compound SELECT, all the constituent SELECTs must return the same number of result columns. All rows are read
 * the same way as this query's rows. Neither arm can be mapped with a function `mapTo`, which SQL cannot apply to one
 * arm; map the compound instead, as in `(a UNION b).mapTo { … }`. Arms mapped to a table with `mapTo(table)` are
 * allowed. ORDER BY and LIMIT clauses added to the compound SELECT apply to the entire compound SELECT. If [other] is
 * itself a compound SELECT or has its own WITH, ORDER BY or LIMIT clause, it is rendered as `SELECT * FROM (other)`.
 *
 * The result stays not nullable, since the result never contains values that only [other] selects.
 *
 * @param other Connected SELECT statement to form a compound SELECT
 * @return SQL SELECT statement builder
 * @throws IllegalArgumentException if this query or [other] is mapped with a function `mapTo`
 * @see [SQLite documentation: Compound Select Statements](https://www.sqlite.org/lang_select.html#compound)
 */
@JvmName("requiredExcept")
infix fun <R, T> SelectQuery<T, ScalarSelection<R, Required, T>>.EXCEPT(
  other: SelectQuery<T?, out ScalarSelection<*, SqlNullable, T?>>
) = compound(
  operator = CompoundOperator.EXCEPT,
  other = other
)

private fun <T, S : Selection<T>> SelectQuery<T, S>.compound(
  operator: CompoundOperator,
  other: SelectQuery<*, *>
) = SelectCompoundStage(
  node.compound(
    operator = operator,
    arm = unmappedArm(other).also { arm ->
      val unites = operator == CompoundOperator.UNION || operator == CompoundOperator.UNION_ALL
      requireMatchingEntitySlots(
        armSelection = arm.selection,
        unites = unites
      )
      if (unites) {
        requireRequiredOutputsStayRequired(arm.selection)
      }
    }
  )
)

private fun SelectQuery<*, *>.requireMatchingEntitySlots(armSelection: Selection<*>, unites: Boolean) {
  val values = node.selection.selectedValues
  val armValues = armSelection.selectedValues
  repeat(maxOf(values.size, armValues.size)) { slot ->
    val value = values.getOrNull(slot)
    val armValue = armValues.getOrNull(slot)
    val entity = value?.entity
    val armEntity = armValue?.entity
    if (entity == null && armEntity == null) {
      return@repeat
    }
    require(
      entity != null &&
          armEntity != null &&
          entity.readTable.objectIdentity.normalizedKey == armEntity.readTable.objectIdentity.normalizedKey
    ) {
      "Result value ${slot + 1} is ${value.describedValue} in the left SELECT but ${armValue.describedValue} in the " +
          "connected SELECT; select entities of the same table in the same place"
    }
    require(!unites || value is NullableEntity<*> || armValue !is NullableEntity<*>) {
      "Result value ${slot + 1} (${entity.reference}) is NOT NULL in the left SELECT but nullable in the connected " +
          "SELECT; select it with .nullable() in the left SELECT"
    }
  }
}

private val SelectValue<*, *>?.describedValue
  get() = when (this) {
    null -> "missing"
    else -> entity?.let { "the ${it.label}" } ?: toString()
  }

private fun SelectQuery<*, *>.requireRequiredOutputsStayRequired(armSelection: Selection<*>) {
  val selection = node.selection
  val outputs = selection.exportedValues
  val armOutputs = armSelection.exportedValues
  repeat(minOf(outputs.size, armOutputs.size)) { index ->
    val output = outputs[index] ?: return@repeat
    val armOutput = armOutputs[index] ?: return@repeat
    require(output.nullness != Required || armOutput.nullness != SqlNullable) {
      "Result column ${index + 1} (${selection.exportedName(index)}) is NOT NULL in the left SELECT but nullable in " +
          "the connected SELECT; select it with .nullable() in the left SELECT"
    }
  }
}

private fun <R, T> SelectQuery<T, ScalarSelection<R, Required, T>>.nullableCompound(
  operator: CompoundOperator,
  other: SelectQuery<*, *>
) = SelectCompoundStage(
  node
    .withSelection(node.selection.nullable())
    .compound(
      operator = operator,
      arm = unmappedArm(other)
    )
)

private fun SelectQuery<*, *>.unmappedArm(other: SelectQuery<*, *>) = other.node.also { arm ->
  require(!node.selection.mappedWithFunction && !arm.selection.mappedWithFunction) {
    "A compound arm cannot be mapped with mapTo; map the compound instead, as in (a UNION b).mapTo { … }"
  }
  require(!node.selection.hasLists && !arm.selection.hasLists) {
    "A compound arm cannot select a list; select the list in a query of the compound's rows"
  }
}
