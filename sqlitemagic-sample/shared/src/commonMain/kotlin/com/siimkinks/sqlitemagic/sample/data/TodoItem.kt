package com.siimkinks.sqlitemagic.sample.data

import com.siimkinks.sqlitemagic.AND
import com.siimkinks.sqlitemagic.HIGHLIGHT
import com.siimkinks.sqlitemagic.SELECT
import com.siimkinks.sqlitemagic.TodoItemFtsTable.Companion.TODO_ITEM_FTS
import com.siimkinks.sqlitemagic.TodoItemTable.Companion.TODO_ITEM
import com.siimkinks.sqlitemagic.TodoListTable.Companion.TODO_LIST
import com.siimkinks.sqlitemagic.UPDATE
import com.siimkinks.sqlitemagic.annotation.Column
import com.siimkinks.sqlitemagic.annotation.ForeignKey
import com.siimkinks.sqlitemagic.annotation.ForeignKeyAction.CASCADE
import com.siimkinks.sqlitemagic.annotation.FullText
import com.siimkinks.sqlitemagic.annotation.FullTextIndex
import com.siimkinks.sqlitemagic.annotation.Id
import com.siimkinks.sqlitemagic.annotation.Index
import com.siimkinks.sqlitemagic.annotation.Table
import com.siimkinks.sqlitemagic.coroutines.await
import com.siimkinks.sqlitemagic.coroutines.observe
import com.siimkinks.sqlitemagic.coroutines.runQuery
import com.siimkinks.sqlitemagic.coroutines.runQueryOnce
import com.siimkinks.sqlitemagic.coroutines.withTransaction
import com.siimkinks.sqlitemagic.delete
import com.siimkinks.sqlitemagic.mapTo
import com.siimkinks.sqlitemagic.persist

@Table
@FullTextIndex(tokenize = "porter unicode61")
data class TodoItem(
  @Id
  val id: Long? = null,
  @FullText
  val title: String,
  @Index
  @ForeignKey(onDelete = CASCADE)
  val list: TodoList,
  @Column(defaultValue = "0")
  val completed: Boolean = false
) {
  @Throws(Exception::class)
  suspend fun rename(title: String) = (
    UPDATE
        TABLE TODO_ITEM
        SET (TODO_ITEM.TITLE to validName(title))
        WHERE (TODO_ITEM.ID IS checkNotNull(id))
  )
  .await()

  @Throws(Exception::class)
  suspend fun setCompleted(value: Boolean) = (
    UPDATE
        TABLE TODO_ITEM
        SET (TODO_ITEM.COMPLETED to value)
        WHERE (TODO_ITEM.ID IS checkNotNull(id))
  )
  .await()

  @Throws(Exception::class)
  suspend fun remove() = delete().await()

  companion object {
    fun itemsFor(listId: Long) = (
      SELECT
          FROM TODO_ITEM
          WHERE (TODO_ITEM.LIST IS listId)
          ORDER_BY arrayOf(TODO_ITEM.COMPLETED.ASC(), TODO_ITEM.TITLE.ASC())
    )
    .observe()
    .runQuery()

    private val searchList = TODO_ITEM.LIST.asParameter("listId")
    private val searchTerms = TODO_ITEM.TITLE.asParameter("terms")

    private val searchPlan = (
      SELECT
          .COLUMNS(
            TODO_ITEM,
            HIGHLIGHT(TODO_ITEM_FTS.TITLE, MATCH_START, MATCH_END)
          )
          FROM TODO_ITEM
          WHERE ((TODO_ITEM.LIST IS searchList) AND (TODO_ITEM_FTS MATCH searchTerms))
          ORDER_BY TODO_ITEM_FTS.RANK.ASC()
    )
    .mapTo(::TodoItemMatch)
    .compile()

    fun search(listId: Long, text: String) = searchPlan
      .bind(
        searchList TO listId,
        searchTerms TO TODO_ITEM_FTS.terms(
          text = text,
          prefix = true
        )
      )
      .observe()
      .runQuery()

    fun countItemsFor(listId: Long) = (
      SELECT
          FROM TODO_ITEM
          WHERE ((TODO_ITEM.LIST IS listId) AND (TODO_ITEM.COMPLETED IS false))
    )
    .count()
    .observe()
    .runQuery()

    @Throws(Exception::class)
    suspend fun create(list: TodoList, title: String) {
      withTransaction {
        val persistedList = (
          SELECT
              FROM TODO_LIST
              WHERE (TODO_LIST.ID IS checkNotNull(list.id))
        )
        .takeFirst()
        .observe()
        .runQueryOnce()
        TodoItem(
          title = validName(title),
          list = checkNotNull(persistedList) { "The list no longer exists." }
        )
        .persist()
        .await()
      }
    }
  }
}

data class TodoItemMatch(
  val item: TodoItem,
  val highlightedTitle: String
)

const val MATCH_START = "\u0002"
internal const val MATCH_END = "\u0003"
