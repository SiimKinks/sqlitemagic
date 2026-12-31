package com.siimkinks.sqlitemagic.runtime.contract.replace

import com.google.common.truth.Truth.assertThat
import com.siimkinks.sqlitemagic.entity.EntityReplaceAllResult
import com.siimkinks.sqlitemagic.runtime.model.ModelCatalog
import com.siimkinks.sqlitemagic.runtime.model.StandardBulkPersistModelCase
import com.siimkinks.sqlitemagic.runtime.support.ClearDatabaseRule
import com.siimkinks.sqlitemagic.runtime.support.captureRows
import com.siimkinks.sqlitemagic.runtime.support.seedRows
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import org.junit.runners.Parameterized.Parameters

@RunWith(Parameterized::class)
internal class SuccessfulReplaceAllTest(
  private val modelCase: StandardBulkPersistModelCase<*>
) {
  @get:Rule
  val clearDatabase = ClearDatabaseRule()

  @Test
  fun storedRowsMatchThemselves() = replaceWithStoredRows(modelCase)

  @Test
  fun rowsAreInsertedUpdatedAndDeleted() = replaceRows(modelCase)

  private fun <T> replaceWithStoredRows(modelCase: StandardBulkPersistModelCase<T>) {
    val rows = seedRows(
      modelCase = modelCase,
      count = 2
    )

    val result = modelCase.operationBuilders
      .replaceAll(rows)
      .execute()

    assertThat(result).isEqualTo(
      EntityReplaceAllResult(
        inserted = 0,
        updated = 0,
        deleted = 0,
        unchanged = 2
      )
    )
  }

  private fun <T> replaceRows(modelCase: StandardBulkPersistModelCase<T>) {
    val kept = seedRows(
      modelCase = modelCase,
      count = 2
    )
      .last()
    val updatedValue = modelCase.updatedValue(
      value = kept,
      sequence = 3
    )
    val newValue = modelCase.newValue(sequence = 5)

    val result = modelCase.operationBuilders
      .replaceAll(listOf(updatedValue, newValue))
      .execute()

    assertThat(result.inserted to result.deleted).isEqualTo(1 to 1)
    val actual = captureRows(table = modelCase.table)
    assertThat(actual).containsExactlyElementsIn(
      modelCase.expectedAfterBulkInsert(
        values = listOf(modelCase.expectedAfterUpdate(updatedValue), newValue),
        actual = actual
      )
    )
  }

  companion object {
    @JvmStatic
    @Parameters(name = "{0}")
    fun modelCases() = ModelCatalog.bulkPersistCases.filterIsInstance<StandardBulkPersistModelCase<*>>()
  }
}
