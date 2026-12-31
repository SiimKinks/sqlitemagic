package com.siimkinks.sqlitemagic.rxjava3

import com.google.common.truth.Truth.assertWithMessage
import com.siimkinks.sqlitemagic.ConflictAlgorithm.Companion.CONFLICT_IGNORE
import com.siimkinks.sqlitemagic.ConflictAlgorithm.Companion.CONFLICT_NONE
import com.siimkinks.sqlitemagic.DbConnectionImpl
import com.siimkinks.sqlitemagic.RecordingDbConnection
import com.siimkinks.sqlitemagic.RecordingSQLiteConnection
import com.siimkinks.sqlitemagic.TestAdapter
import com.siimkinks.sqlitemagic.TestEntity
import com.siimkinks.sqlitemagic.TransactionResult
import com.siimkinks.sqlitemagic.bulkInsert
import com.siimkinks.sqlitemagic.bulkPersist
import com.siimkinks.sqlitemagic.bulkUpdate
import com.siimkinks.sqlitemagic.exception.OperationFailedException
import com.siimkinks.sqlitemagic.newConnection
import com.siimkinks.sqlitemagic.oneShotIterable
import com.siimkinks.sqlitemagic.replaceAll
import io.reactivex.rxjava3.core.Completable
import io.reactivex.rxjava3.observers.TestObserver
import org.junit.Test

internal class EntityBulkOperationsTest {
  @Test
  fun `disposed bulk operations roll back partial work without table triggers`() {
    mapOf<String, (Collection<TestEntity>, DbConnectionImpl) -> Completable>(
      "bulk insert" to { entities, connection ->
        TestAdapter()
          .bulkInsert(entities)
          .usingConnection(connection)
          .observe()
      },
      "bulk update" to { entities, connection ->
        TestAdapter()
          .bulkUpdate(entities)
          .usingConnection(connection)
          .observe()
      },
      "bulk persist" to { entities, connection ->
        TestAdapter()
          .bulkPersist(entities)
          .usingConnection(connection)
          .observe()
      },
      "replace all" to { entities, connection ->
        TestAdapter()
          .replaceAll(entities)
          .usingConnection(connection)
          .observe()
          .ignoreElement()
      }
    ).forEach { (operationName, operation) ->
      val connection = newConnection()
      connection.sqliteConnection.insertResults += 1L
      connection.sqliteConnection.updateResults += 1
      val observer = TestObserver<Void>()
      val (first, second) = twoEntities()
      val entities = object : AbstractCollection<TestEntity>() {
        override val size = 2

        override fun iterator() = iterator {
          yield(first)
          observer.dispose()
          yield(second)
        }
      }

      operation(entities, connection.dbConnection).subscribe(observer)

      observer.assertEmpty()
      assertWithMessage(operationName)
        .that(connection.transactionResult(Unit))
        .isEqualTo(
          TransactionResult(
            result = Unit,
            committed = 0,
            rolledBack = 1
          )
        )
      assertWithMessage(operationName)
        .that(connection.triggers)
        .isEmpty()
    }
  }

  @Test
  fun `empty bulk Rx terminals complete`() {
    data class EmptyBulkCase(
      val label: String,
      val operation: (BulkRxInput) -> Completable
    )
    listOf(
      EmptyBulkCase(
        label = "bulk insert",
        operation = { input ->
          TestAdapter()
            .bulkInsert(input.entities)
            .usingConnection(input.connection.dbConnection)
            .observe()
        }
      ),
      EmptyBulkCase(
        label = "bulk update",
        operation = { input ->
          TestAdapter()
            .bulkUpdate(input.entities)
            .usingConnection(input.connection.dbConnection)
            .observe()
        }
      ),
      EmptyBulkCase(
        label = "bulk persist",
        operation = { input ->
          TestAdapter()
            .bulkPersist(input.entities)
            .usingConnection(input.connection.dbConnection)
            .observe()
        }
      )
    ).forEach { case ->
      val connection = newConnection()
      case
        .operation(
          BulkRxInput(
            connection = connection,
            entities = oneShotIterable(emptyList())
          )
        )
        .test()
        .assertResult()

      assertWithMessage(case.label)
        .that(connection.sqliteConnection.successfulTransactions)
        .isEqualTo(1)
      assertWithMessage(case.label)
        .that(connection.sqliteConnection.rolledBackTransactions)
        .isEqualTo(0)
      assertWithMessage(case.label)
        .that(connection.triggers)
        .isEmpty()
    }
  }

  @Test
  fun `non-empty one-shot bulk Rx terminals preserve failure and ignored completion`() {
    data class NonEmptyBulkCase(
      val label: String,
      val configure: (RecordingSQLiteConnection) -> Unit,
      val operation: (BulkRxInput) -> Completable,
      val expectedTerminal: BulkRxTerminal
    )
    listOf(
      NonEmptyBulkCase(
        label = "bulk insert default conflict",
        configure = { it.insertResults += null },
        operation = { input ->
          TestAdapter()
            .bulkInsert(input.entities)
            .usingConnection(input.connection.dbConnection)
            .conflictAlgorithm(CONFLICT_NONE)
            .observe()
        },
        expectedTerminal = BulkRxTerminal.ERROR
      ),
      NonEmptyBulkCase(
        label = "bulk insert ignored conflict",
        configure = { it.insertResults += null },
        operation = { input ->
          TestAdapter()
            .bulkInsert(input.entities)
            .usingConnection(input.connection.dbConnection)
            .conflictAlgorithm(CONFLICT_IGNORE)
            .observe()
        },
        expectedTerminal = BulkRxTerminal.COMPLETE
      ),
      NonEmptyBulkCase(
        label = "bulk update default conflict",
        configure = { it.updateResults += 0 },
        operation = { input ->
          TestAdapter()
            .bulkUpdate(input.entities)
            .usingConnection(input.connection.dbConnection)
            .conflictAlgorithm(CONFLICT_NONE)
            .observe()
        },
        expectedTerminal = BulkRxTerminal.ERROR
      ),
      NonEmptyBulkCase(
        label = "bulk update ignored conflict",
        configure = { it.updateResults += 0 },
        operation = { input ->
          TestAdapter()
            .bulkUpdate(input.entities)
            .usingConnection(input.connection.dbConnection)
            .conflictAlgorithm(CONFLICT_IGNORE)
            .observe()
        },
        expectedTerminal = BulkRxTerminal.COMPLETE
      ),
      NonEmptyBulkCase(
        label = "bulk persist default conflict",
        configure = {
          it.updateResults += 0
          it.insertResults += null
        },
        operation = { input ->
          TestAdapter()
            .bulkPersist(input.entities)
            .usingConnection(input.connection.dbConnection)
            .conflictAlgorithm(CONFLICT_NONE)
            .observe()
        },
        expectedTerminal = BulkRxTerminal.ERROR
      ),
      NonEmptyBulkCase(
        label = "bulk persist ignored conflict",
        configure = {
          it.updateResults += 0
          it.insertResults += null
        },
        operation = { input ->
          TestAdapter()
            .bulkPersist(input.entities)
            .usingConnection(input.connection.dbConnection)
            .conflictAlgorithm(CONFLICT_IGNORE)
            .observe()
        },
        expectedTerminal = BulkRxTerminal.COMPLETE
      )
    ).forEach { case ->
      val connection = newConnection()
      case.configure(connection.sqliteConnection)
      val observer = case
        .operation(
          BulkRxInput(
            connection = connection,
            entities = oneShotIterable(listOf(TestEntity()))
          )
        )
        .test()

      when (case.expectedTerminal) {
        BulkRxTerminal.ERROR -> observer.assertFailure(OperationFailedException::class.java)
        BulkRxTerminal.COMPLETE -> observer.assertResult()
      }
      assertWithMessage(case.label)
        .that(connection.sqliteConnection.successfulTransactions)
        .isEqualTo(0)
      assertWithMessage(case.label)
        .that(connection.sqliteConnection.rolledBackTransactions)
        .isEqualTo(1)
      assertWithMessage(case.label)
        .that(connection.triggers)
        .isEmpty()
    }
  }

  private fun twoEntities() = listOf(
    TestEntity(
      id = "id-1",
      key = "key-1",
      name = "name"
    ),
    TestEntity(
      id = "id-2",
      key = "key-2",
      name = "name"
    )
  )

  private data class BulkRxInput(
    val connection: RecordingDbConnection,
    val entities: Iterable<TestEntity>
  )

  private enum class BulkRxTerminal {
    ERROR,
    COMPLETE
  }
}
