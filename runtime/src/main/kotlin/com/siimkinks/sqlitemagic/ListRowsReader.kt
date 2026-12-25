package com.siimkinks.sqlitemagic

import androidx.sqlite.SQLiteStatement
import com.siimkinks.sqlitemagic.internal.ValueRead
import com.siimkinks.sqlitemagic.internal.sql.ListExecution
import com.siimkinks.sqlitemagic.internal.sql.ListedRow
import com.siimkinks.sqlitemagic.internal.sql.SelectedLists
import com.siimkinks.sqlitemagic.internal.sql.nativeValue

internal interface RowCursor<out T> {
  val parent: Int

  fun step(): Boolean

  fun read(): T
}

internal class StatementCursor<T>(
  private val statement: SQLiteStatement,
  private val read: ValueRead<T>,
  private val parentColumn: Int = -1
) : RowCursor<T> {
  override val parent
    get() = parentOf(
      statement = statement,
      parentColumn = parentColumn
    )

  override fun step() = statement.step()

  override fun read() = read(statement, 0)
}

internal class ListRowsReader<T>(
  private val rows: ExecutionReader<T>,
  private val reads: Array<ValueRead<Any?>>,
  private val layout: ValueLayout,
  private val selected: SelectedLists
) : ExecutionReader<T> {
  override fun open(): ValueRead<T> = error("Rows with lists are read with a cursor")

  override fun cursor(
    statement: SQLiteStatement,
    execution: ListExecution,
    parentColumn: Int,
    chunkSize: Int
  ): RowCursor<T> = ListRowsCursor(
    statement = statement,
    execution = execution,
    parentColumn = parentColumn,
    chunkSize = chunkSize
  )

  private inner class ListRowsCursor(
    private val statement: SQLiteStatement,
    private val execution: ListExecution,
    private val parentColumn: Int,
    private val chunkSize: Int
  ) : RowCursor<T> {
    private val read = rows.open()
    private val chunk = ArrayList<ListedRow>(chunkSize)
    private var position = -1
    private var exhausted = false

    override val parent get() = chunk[position].parent

    override fun step(): Boolean {
      position++
      if (position >= chunk.size) {
        readChunk()
      }
      return position < chunk.size
    }

    override fun read() = read(chunk[position], 0)

    private fun readChunk() {
      chunk.clear()
      position = 0
      while (!exhausted && chunk.size < chunkSize) {
        when {
          execution.isDisposed() || !statement.step() -> exhausted = true
          else -> chunk += readRow()
        }
      }
      if (chunk.isEmpty()) {
        return
      }
      selected.lists.forEach { list ->
        list.load(
          execution = execution,
          rows = chunk
        )
      }
      if (execution.isDisposed()) {
        exhausted = true
        chunk.clear()
      }
    }

    private fun readRow() = ListedRow(
      statement = statement,
      slots = Array(reads.size) { slot -> reads[slot](statement, layout.starts[slot]) },
      keys = Array(selected.keyPositions.size) { key -> statement.nativeValue(selected.keyPositions[key]) },
      parent = parentOf(
        statement = statement,
        parentColumn = parentColumn
      )
    )
  }
}

private fun parentOf(statement: SQLiteStatement, parentColumn: Int) = when {
  parentColumn < 0 -> 0
  else -> statement
    .getLong(parentColumn)
    .toInt()
}
