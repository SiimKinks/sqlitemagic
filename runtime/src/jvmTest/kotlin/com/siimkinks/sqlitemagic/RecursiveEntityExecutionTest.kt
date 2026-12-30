package com.siimkinks.sqlitemagic

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.siimkinks.sqlitemagic.ConflictAlgorithm.Companion.CONFLICT_IGNORE
import com.siimkinks.sqlitemagic.RecursiveOperationEvent.PARENT_UPDATE
import com.siimkinks.sqlitemagic.entity.EntityInsertResult
import com.siimkinks.sqlitemagic.entity.EntityPersistResult
import com.siimkinks.sqlitemagic.exception.OperationFailedException
import org.junit.Assert.assertThrows
import org.junit.Test

internal class RecursiveEntityExecutionTest {
  @Test
  fun `writes each adapter in operation order in one transaction`() {
    data class Case(
      val label: String,
      val insertResults: List<Long?> = emptyList(),
      val updateResults: List<Int> = emptyList(),
      val operation: (RecursiveScenario) -> Any,
      val expectedResult: Any,
      val expectedStatements: List<RecordedExecution>
    )

    listOf(
      Case(
        label = "insert in dependency order",
        insertResults = listOf(11L, 12L, 13L),
        operation = { scenario ->
          scenario.parent
            .insert(recursiveGraph())
            .usingConnection(scenario.connection)
            .execute()
        },
        expectedResult = EntityInsertResult.Inserted(13L),
        expectedStatements = listOf(
          RecordedExecution(
            sql = "INSERT INTO recursive_grandchild (id) VALUES (?)",
            bindings = mapOf(1 to "grandchild")
          ),
          RecordedExecution(
            sql = "INSERT INTO recursive_child (id, grandchild) VALUES (?, ?)",
            bindings = mapOf(1 to "child", 2 to "grandchild")
          ),
          RecordedExecution(
            sql = "INSERT INTO recursive_parent (id, child) VALUES (?, ?)",
            bindings = mapOf(1 to "parent", 2 to "child")
          )
        )
      ),
      Case(
        label = "update in traversal order",
        updateResults = listOf(1, 1, 1),
        operation = { scenario ->
          scenario.parent
            .update(recursiveGraph())
            .usingConnection(scenario.connection)
            .execute()
        },
        expectedResult = true,
        expectedStatements = listOf(
          RecordedExecution(
            sql = "UPDATE recursive_parent SET id=? WHERE id=?",
            bindings = mapOf(1 to "parent", 2 to "parent")
          ),
          RecordedExecution(
            sql = "UPDATE recursive_child SET id=? WHERE id=?",
            bindings = mapOf(1 to "child", 2 to "child")
          ),
          RecordedExecution(
            sql = "UPDATE recursive_grandchild SET id=? WHERE id=?",
            bindings = mapOf(1 to "grandchild", 2 to "grandchild")
          )
        )
      ),
      Case(
        label = "persist update path in dependency order",
        updateResults = listOf(1, 1, 1),
        operation = { scenario ->
          scenario.parent
            .persist(recursiveGraph())
            .usingConnection(scenario.connection)
            .execute()
        },
        expectedResult = EntityPersistResult.Updated,
        expectedStatements = listOf(
          RecordedExecution(
            sql = "UPDATE recursive_grandchild SET id=? WHERE id=?",
            bindings = mapOf(1 to "grandchild", 2 to "grandchild")
          ),
          RecordedExecution(
            sql = "UPDATE recursive_child SET id=? WHERE id=?",
            bindings = mapOf(1 to "child", 2 to "child")
          ),
          RecordedExecution(
            sql = "UPDATE recursive_parent SET id=? WHERE id=?",
            bindings = mapOf(1 to "parent", 2 to "parent")
          )
        )
      )
    ).forEach { case ->
      val scenario = RecursiveScenario()
      scenario.database.insertResults += case.insertResults
      scenario.database.updateResults += case.updateResults

      assertWithMessage(case.label)
        .that(case.operation(scenario))
        .isEqualTo(case.expectedResult)
      assertWithMessage(case.label)
        .that(
          scenario.database.compiledStatements.map {
            RecordedExecution(
              sql = it.sql,
              bindings = it.bindings
            )
          }
        )
        .containsExactlyElementsIn(case.expectedStatements)
        .inOrder()
      assertWithMessage(case.label)
        .that(scenario.database.successfulTransactions)
        .isEqualTo(1)
      assertWithMessage(case.label)
        .that(scenario.triggers)
        .containsExactly(RECURSIVE_TABLES)
    }
  }

  @Test
  fun `failed parent update skips relationships`() {
    val scenario = RecursiveScenario()
    scenario.database.updateResults += 0

    assertThat(
      scenario.parent
        .update(recursiveGraph())
        .usingConnection(scenario.connection)
        .execute()
    ).isFalse()
    assertThat(scenario.state.events).containsExactly(PARENT_UPDATE)
    assertThat(scenario.database.rolledBackTransactions).isEqualTo(1)
    assertThat(scenario.triggers).isEmpty()
  }

  @Test
  fun `a failed recursive write inside the caller's transaction undoes only its own writes`() {
    val scenario = RecursiveScenario()
    scenario.database.insertResults += listOf(41L, 42L, null)
    val transaction = scenario.connection.newTransaction()
    assertThrows(OperationFailedException::class.java) {
      scenario.parent
        .insert(recursiveGraph())
        .usingConnection(scenario.connection)
        .execute()
    }
    transaction.markSuccessful()
    transaction.end()

    assertThat(scenario.recordingConnection.transactionResult(result = scenario.triggers))
      .isEqualTo(
        TransactionResult(
          result = emptyList<Set<String>>(),
          committed = 1,
          rolledBack = 0,
          rolledBackSavepoints = 1
        )
      )
  }

  @Test
  fun `relationship operations inherit the conflict algorithm`() {
    val scenario = RecursiveScenario()
    scenario.database.insertResults += listOf(31L, 32L, 33L)

    assertThat(
      scenario.parent
        .insert(recursiveGraph())
        .usingConnection(scenario.connection)
        .conflictAlgorithm(CONFLICT_IGNORE)
        .execute()
    ).isEqualTo(EntityInsertResult.Inserted(33L))
    assertThat(scenario.recordingConnection.statementSql)
      .containsExactly(
        "INSERT OR IGNORE INTO recursive_grandchild (id) VALUES (?)",
        "INSERT OR IGNORE INTO recursive_child (id, grandchild) VALUES (?, ?)",
        "INSERT OR IGNORE INTO recursive_parent (id, child) VALUES (?, ?)"
      )
      .inOrder()
  }

  @Test
  fun `relationship persist inherits ignore null values`() {
    val scenario = RecursiveScenario()
    scenario.database.updateResults += listOf(1, 1, 1)

    assertThat(
      scenario.parent
        .persist(recursiveGraph())
        .usingConnection(scenario.connection)
        .ignoreNullValues()
        .execute()
    ).isEqualTo(EntityPersistResult.Updated)
    assertThat(scenario.state.childIgnoreNullValues).containsExactly(true)
  }
}
