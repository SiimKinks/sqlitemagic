package com.siimkinks.sqlitemagic.connection

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import org.junit.rules.TemporaryFolder
import java.io.File
import java.lang.Thread.State.TERMINATED
import java.lang.Thread.State.TIMED_WAITING
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.time.Duration

internal class TrackingDriver(
  private val delegate: SQLiteDriver = BundledSQLiteDriver(),
  override val hasConnectionPool: Boolean = false
) : SQLiteDriver {
  val connections: List<TrackingConnection>
    field = Collections.synchronizedList(mutableListOf())

  override fun open(fileName: String) = TrackingConnection(delegate.open(fileName)).also(connections::add)
}

internal class TrackingConnection(private val delegate: SQLiteConnection) : SQLiteConnection by delegate {
  val prepared = mutableListOf<String>()
  val statements: List<TrackingStatement>
    field = mutableListOf()
  var closed = false
    private set

  override fun prepare(sql: String) = TrackingStatement(delegate.prepare(sql)).also {
    prepared += sql
    statements += it
  }

  override fun close() {
    closed = true
    delegate.close()
  }
}

internal class TrackingStatement(private val delegate: SQLiteStatement) : SQLiteStatement by delegate {
  var closed = false
    private set

  override fun close() {
    closed = true
    delegate.close()
  }
}

internal class RecordingSchema(
  override val version: Int = 1,
  override val recreatesOnDowngrade: Boolean = false,
  private val onUpgrade: (SQLiteConnection) -> Unit = {},
  private val onDowngrade: (SQLiteConnection) -> Unit = {}
) : SchemaCallback {
  val events: List<String>
    field = Collections.synchronizedList(mutableListOf())

  override fun applySchemaPragmas(connection: SQLiteConnection) {
    events += "configure"
  }

  override fun create(connection: SQLiteConnection) {
    events += "create"
    connection.execSQL("CREATE TABLE account(id INTEGER PRIMARY KEY, balance INTEGER NOT NULL)")
    connection.execSQL("INSERT INTO account(id, balance) VALUES (1, 100), (2, 100)")
  }

  override fun upgrade(
    connection: SQLiteConnection,
    oldVersion: Int,
    newVersion: Int
  ) {
    events += "upgrade $oldVersion->$newVersion"
    onUpgrade(connection)
  }

  override fun downgrade(
    connection: SQLiteConnection,
    oldVersion: Int,
    newVersion: Int
  ) {
    events += "downgrade $oldVersion->$newVersion"
    onDowngrade(connection)
  }

  override fun open(connection: SQLiteConnection) {
    events += "open"
  }
}

internal fun TemporaryFolder.databasePath(name: String = "test.db") = File(root, name).path

internal fun pool(
  fileName: String,
  driver: SQLiteDriver = TrackingDriver(),
  schema: SchemaCallback = RecordingSchema(),
  readerConnections: Int = DEFAULT_READER_CONNECTIONS,
  poolTimeout: Duration = DEFAULT_POOL_TIMEOUT,
  configureConnection: ((SQLiteConnection) -> Unit)? = null
) = ConnectionPool(
  driver = driver,
  fileName = fileName,
  options = ConnectionOptions(
    readerConnections = readerConnections,
    poolTimeout = poolTimeout,
    configureConnection = configureConnection
  ),
  schema = schema
)

internal fun SQLiteConnection.long(sql: String) = prepare(sql).use { statement ->
  statement.step()
  statement.getLong(0)
}

internal fun SQLiteConnection.text(sql: String) = prepare(sql).use { statement ->
  statement.step()
  statement.getText(0)
}

internal fun ConnectionPool.balance(id: Long = 1L) = read(requiresWriter = false) { pooled ->
  pooled.connection.long("SELECT balance FROM account WHERE id = $id")
}

internal fun ConnectionPool.setBalance(id: Long, balance: Long) = write { pooled ->
  pooled.connection.execSQL("UPDATE account SET balance = $balance WHERE id = $id")
}

internal fun Thread.awaitTimedWaiting() {
  while (state != TIMED_WAITING) {
    Thread.yield()
  }
}

internal fun Thread.awaitBlockedOrDone(): Boolean {
  while (state != TIMED_WAITING && state != TERMINATED) {
    Thread.yield()
  }
  return state == TIMED_WAITING
}

internal fun <T> whileHeldBy(
  name: String,
  hold: (release: () -> Unit) -> Unit,
  attempt: () -> T
): T {
  val holding = CountDownLatch(1)
  val released = CountDownLatch(1)
  val holder = thread(name = name) {
    hold {
      holding.countDown()
      released.await()
    }
  }
  holding.await()
  return try {
    attempt()
  } finally {
    released.countDown()
    holder.join()
  }
}

internal fun ConnectionPool.beforeWriterQueueLock(
  thread: Thread,
  skippedLocks: Int,
  action: () -> Unit
) = ConnectionPool::class.java
  .getDeclaredField("writerQueue")
  .apply { isAccessible = true }
  .set(
    this,
    object : ReentrantLock() {
      private var skipped = 0

      override fun lock() {
        if (Thread.currentThread() === thread && skipped++ == skippedLocks) {
          action()
        }
        super.lock()
      }
    }
  )
