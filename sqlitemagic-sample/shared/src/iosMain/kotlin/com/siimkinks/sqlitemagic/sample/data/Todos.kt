package com.siimkinks.sqlitemagic.sample.data

import com.siimkinks.sqlitemagic.SqliteMagic
import com.siimkinks.sqlitemagic.builder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

object Todos {
  fun open() = openTodoDatabase(SqliteMagic.builder())

  fun observeLists(
    onChange: (List<TodoListSummary>) -> Unit
  ) = TodoListSummary
    .all()
    .observe(onChange)

  fun observeItems(
    listId: Long,
    onChange: (List<TodoItem>) -> Unit
  ) = TodoItem
    .itemsFor(listId)
    .observe(onChange)

  fun observeMatches(
    listId: Long,
    text: String,
    onChange: (List<TodoItemMatch>) -> Unit
  ) = TodoItem
    .search(
      listId = listId,
      text = text
    )
    .observe(onChange)

  private fun <T> Flow<T>.observe(
    onChange: (T) -> Unit
  ) = Observation(
    onEach(onChange)
      .launchIn(CoroutineScope(Dispatchers.Main))
  )
}

class Observation internal constructor(private val job: Job) {
  fun cancel() = job.cancel()
}
