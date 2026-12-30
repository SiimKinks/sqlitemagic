package com.siimkinks.sqlitemagic

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.siimkinks.sqlitemagic.ConflictAlgorithm.Companion.CONFLICT_IGNORE
import org.junit.Test

internal class RecursiveEntityBulkOperationsTest {
  @Test
  fun `bulk insert publishes one aggregate trigger`() {
    val scenario = RecursiveScenario()
    scenario.database.insertResults += listOf(141L, 142L, 151L, 152L)

    assertThat(
      scenario.parent
        .bulkInsert(twoParentBulkGraphs())
        .usingConnection(scenario.connection)
        .execute()
    ).isTrue()
    assertThat(scenario.triggers)
      .containsExactly(RECURSIVE_TABLES)
  }

  @Test
  fun `bulk insert rolls back the failed graph without publishing a trigger`() {
    val scenario = RecursiveScenario()
    scenario.database.insertResults += listOf(181L, 182L, 191L, null)

    assertThat(
      scenario.parent
        .bulkInsert(twoParentBulkGraphs())
        .usingConnection(scenario.connection)
        .execute()
    ).isFalse()
    assertThat(scenario.database.rolledBackTransactions)
      .isEqualTo(1)
    assertThat(scenario.triggers)
      .isEmpty()
  }

  @Test
  fun `ignored bulk operations isolate each graph transaction`() {
    data class IgnoredBulkCase(
      val label: String,
      val operation: RecursiveBulkOperation,
      val insertResults: List<Long?> = emptyList(),
      val updateResults: List<Int> = emptyList(),
      val expectedResult: Boolean,
      val expectedCommitted: Int,
      val expectedRolledBack: Int
    )

    listOf(
      IgnoredBulkCase(
        label = "all inserts ignored",
        operation = RecursiveBulkOperation.INSERT,
        insertResults = listOf(161L, null, 171L, null),
        expectedResult = false,
        expectedCommitted = 0,
        expectedRolledBack = 2
      ),
      IgnoredBulkCase(
        label = "one insert ignored",
        operation = RecursiveBulkOperation.INSERT,
        insertResults = listOf(181L, null, 191L, 192L),
        expectedResult = true,
        expectedCommitted = 1,
        expectedRolledBack = 1
      ),
      IgnoredBulkCase(
        label = "all updates ignored",
        operation = RecursiveBulkOperation.UPDATE,
        updateResults = listOf(0, 0, 0, 0),
        expectedResult = false,
        expectedCommitted = 0,
        expectedRolledBack = 2
      ),
      IgnoredBulkCase(
        label = "one update ignored",
        operation = RecursiveBulkOperation.UPDATE,
        updateResults = listOf(1, 0, 1, 1),
        expectedResult = true,
        expectedCommitted = 1,
        expectedRolledBack = 1
      ),
      IgnoredBulkCase(
        label = "all persists ignored",
        operation = RecursiveBulkOperation.PERSIST,
        insertResults = listOf(null, null),
        updateResults = listOf(0, 0, 0, 0),
        expectedResult = false,
        expectedCommitted = 0,
        expectedRolledBack = 2
      ),
      IgnoredBulkCase(
        label = "one persist ignored",
        operation = RecursiveBulkOperation.PERSIST,
        insertResults = listOf(301L, null, 311L, 312L),
        updateResults = listOf(0, 0, 0, 0),
        expectedResult = true,
        expectedCommitted = 1,
        expectedRolledBack = 1
      )
    ).forEach { case ->
      val scenario = RecursiveScenario()
      scenario.database.insertResults += case.insertResults
      scenario.database.updateResults += case.updateResults

      assertWithMessage(case.label)
        .that(
          executeIgnoredBulkOperation(
            operation = case.operation,
            adapter = scenario.parent,
            connection = scenario.recordingConnection
          )
        )
        .isEqualTo(case.expectedResult)
      assertWithMessage(case.label)
        .that(scenario.database.successfulTransactions)
        .isEqualTo(case.expectedCommitted)
      assertWithMessage(case.label)
        .that(scenario.database.rolledBackTransactions)
        .isEqualTo(case.expectedRolledBack)
      when (case.expectedCommitted) {
        0 -> assertWithMessage(case.label)
          .that(scenario.triggers)
          .isEmpty()
        else -> assertWithMessage(case.label)
          .that(scenario.triggers)
          .containsExactly(RECURSIVE_TABLES)
      }
    }
  }

  private fun executeIgnoredBulkOperation(
    operation: RecursiveBulkOperation,
    adapter: RecursiveParentAdapter,
    connection: RecordingDbConnection
  ) = when (operation) {
    RecursiveBulkOperation.INSERT -> adapter
      .bulkInsert(twoParentBulkGraphs())
      .usingConnection(connection.dbConnection)
      .conflictAlgorithm(CONFLICT_IGNORE)
      .execute()
    RecursiveBulkOperation.UPDATE -> adapter
      .bulkUpdate(twoParentBulkGraphs())
      .usingConnection(connection.dbConnection)
      .conflictAlgorithm(CONFLICT_IGNORE)
      .execute()
    RecursiveBulkOperation.PERSIST -> adapter
      .bulkPersist(twoParentBulkGraphs())
      .usingConnection(connection.dbConnection)
      .conflictAlgorithm(CONFLICT_IGNORE)
      .execute()
  }
}

private enum class RecursiveBulkOperation {
  INSERT,
  UPDATE,
  PERSIST
}
