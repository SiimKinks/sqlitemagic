package com.siimkinks.sqlitemagic.sample.data

import com.siimkinks.sqlitemagic.SELECT
import com.siimkinks.sqlitemagic.TodoListTable.Companion.TODO_LIST
import com.siimkinks.sqlitemagic.UPDATE
import com.siimkinks.sqlitemagic.annotation.Id
import com.siimkinks.sqlitemagic.annotation.Table
import com.siimkinks.sqlitemagic.coroutines.await
import com.siimkinks.sqlitemagic.coroutines.observe
import com.siimkinks.sqlitemagic.coroutines.runQuery
import com.siimkinks.sqlitemagic.delete
import com.siimkinks.sqlitemagic.insert

@Table
data class TodoList(
  @Id val id: Long? = null,
  val name: String
) {
  @Throws(Exception::class)
  suspend fun rename(name: String) = (
    UPDATE
        TABLE TODO_LIST
        SET (TODO_LIST.NAME to validName(name))
        WHERE (TODO_LIST.ID IS checkNotNull(id))
  )
  .await()

  @Throws(Exception::class)
  suspend fun remove() = delete().await()

  companion object {
    fun count() = (SELECT FROM TODO_LIST)
      .count()
      .observe()
      .runQuery()

    fun find(id: Long) = (
      SELECT
          FROM TODO_LIST
          WHERE (TODO_LIST.ID IS id)
    )
    .observe()
    .runQuery()

    @Throws(Exception::class)
    suspend fun create(name: String) {
      TodoList(name = validName(name))
        .insert()
        .await()
    }
  }
}
