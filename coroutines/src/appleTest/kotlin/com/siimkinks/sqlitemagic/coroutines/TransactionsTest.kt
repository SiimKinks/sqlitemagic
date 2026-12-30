package com.siimkinks.sqlitemagic.coroutines

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.siimkinks.sqlitemagic.DbConnection
import com.siimkinks.sqlitemagic.GeneratedDatabase
import com.siimkinks.sqlitemagic.INSERT
import com.siimkinks.sqlitemagic.SELECT
import com.siimkinks.sqlitemagic.SqlType.LONG
import com.siimkinks.sqlitemagic.SqliteMagic
import com.siimkinks.sqlitemagic.Table
import com.siimkinks.sqlitemagic.builder
import com.siimkinks.sqlitemagic.internal.MutableScatterSet
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import kotlin.coroutines.ContinuationInterceptor
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal class TransactionsTest {
  private val connections = mutableListOf<DbConnection>()

  @AfterTest
  fun close() = connections.forEach(DbConnection::close)

  @Test
  fun `suspending calls join the transaction on every dispatcher and blocking calls on its own`() = runBlocking {
    val connection = open()

    val during = connection.withTransaction {
      connection.insert().await()
      delay(5.milliseconds)
      connection.insert().execute()
      withContext(Dispatchers.Default) {
        connection.insert().await()
        yield()
        connection.insert().await()
      }
      launch { connection.insert().execute() }.join()
      connection.withTransaction { connection.insert().await() }
      val hopped = withContext(Dispatchers.Default) { connection.count().await() }
      listOf(hopped, connection.count().await(), connection.count().execute())
    }

    assertEquals(
      expected = listOf<Long?>(6, 6, 6, 6),
      actual = during + connection.count().execute()
    )
  }

  @Test
  fun `a failing child rolls the transaction back and frees the writer`() = runBlocking {
    val connection = open()

    assertFailsWith<IllegalArgumentException> {
      connection.withTransaction {
        connection.insert().await()
        launch(Dispatchers.Default) {
          connection.insert().await()
          throw IllegalArgumentException()
        }
      }
    }
    connection.insert().execute()

    assertEquals(
      expected = 1,
      actual = connection.count().execute()
    )
  }

  @Test
  fun `contended transactions with cancellations and blocking writers stay atomic`() = runBlocking {
    val connection = open()

    val transactions = List(100) { index ->
      launch(Dispatchers.Default) {
        connection.withTransaction {
          connection.insert().await()
          yield()
          if (index % 10 == 0) {
            delay(60.seconds)
          }
          connection.insert().execute()
        }
      }
    }
    val writers = List(4) {
      launch(Dispatchers.Default) {
        repeat(25) {
          connection.insert().execute()
          connection.insert().execute()
        }
      }
    }
    while (transactions.any { !it.isCompleted }) {
      transactions
        .filterIndexed { index, _ -> index % 10 == 0 }
        .forEach { it.cancelAndJoin() }
      delay(5.milliseconds)
    }
    writers.joinAll()

    assertEquals(
      expected = 380,
      actual = connection.count().execute()
    )
  }

  @Test
  fun `blocking calls join a transaction whose dispatcher runs in place`() = runBlocking {
    val connection = open(Dispatchers.Unconfined)

    List(2) {
      launch(Dispatchers.Default) {
        connection.withTransaction {
          repeat(10_000) { yield() }
          connection.insert().execute()
          connection.insert().await()
          connection.insert().execute()
        }
      }
    }.joinAll()

    assertEquals(
      expected = 6,
      actual = connection.count().execute()
    )
  }

  @Test
  fun `blocking calls join the enclosing transaction of another connection`() = runBlocking {
    val outer = open()
    val inner = open()

    val during = outer.withTransaction {
      outer.insert().execute()
      inner.withTransaction {
        inner.insert().execute()
        yield()
        outer.insert().execute()
        outer.count().execute()
      }
    }

    assertEquals(
      expected = listOf<Long?>(2, 2, 1),
      actual = listOf(during, outer.count().execute(), inner.count().execute())
    )
  }

  @Test
  fun `blocking calls join on a limited view of the transaction's dispatcher`() = runBlocking {
    val connection = open()

    connection.withTransaction {
      connection.insert().await()
      val dispatcher = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
      withContext(dispatcher.limitedParallelism(1)) {
        connection.insert().execute()
      }
    }

    assertEquals(
      expected = 2,
      actual = connection.count().execute()
    )
  }

  @Test
  fun `a transaction joins the blocking transaction of its thread`() {
    val connection = open()
    val transaction = connection.newTransaction()
    connection.insert().execute()
    runBlocking {
      val dispatcher = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
      connection.withTransaction {
        withContext(dispatcher) {
          connection.withTransaction { connection.insert().await() }
        }
      }
    }
    transaction.end()

    assertEquals(
      expected = 0,
      actual = connection.count().execute()
    )
  }

  @Test
  fun `an undispatched child that starts on another thread joins the transaction`() = runBlocking {
    val connection = open()

    connection.withTransaction {
      val transactionScope = this
      withContext(Dispatchers.Default) {
        transactionScope
          .launch(start = CoroutineStart.UNDISPATCHED) {
            connection.withTransaction { connection.insert().execute() }
          }
          .join()
      }
    }

    assertEquals(
      expected = 1,
      actual = connection.count().execute()
    )
  }

  private fun open(dispatcher: CoroutineDispatcher = Dispatchers.IO) = SqliteMagic
    .builder(directory = "${NSTemporaryDirectory()}/${NSUUID().UUIDString}")
    .database(NoteDatabase)
    .driver(BundledSQLiteDriver())
    .connectionPoolTimeout(10.seconds)
    .dispatchCoroutineQueriesOn(dispatcher)
    .openNewConnection()
    .also(connections::add)
}

private object NOTE : Table<Nothing>(
  name = "note",
  alias = null
)

private fun DbConnection.insert() = INSERT
  .RAW("INSERT INTO note (id) VALUES (NULL)")
  .notifies(NOTE)
  .usingConnection(this)

private fun DbConnection.count() = SELECT
  .RAW("SELECT count(*) FROM note")
  .readAs(LONG)
  .usingConnection(this)
  .takeFirst()

private object NoteDatabase : GeneratedDatabase {
  override val dbName = "note.db"
  override val dbVersion = 1
  override val submoduleNames = null
  override val isDebug = false

  override fun applySchemaPragmas(connection: SQLiteConnection) = Unit

  override fun createSchema(connection: SQLiteConnection) =
    connection.execSQL("CREATE TABLE note (id INTEGER PRIMARY KEY)")

  override fun clearData(connection: SQLiteConnection) = MutableScatterSet<String>()

  override fun migrateViews(connection: SQLiteConnection) = Unit

  override fun getNrOfTables(moduleName: String?) = 1
}
