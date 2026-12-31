package com.siimkinks.sqlitemagic.runtime.contract.replace

import com.google.common.truth.Truth.assertThat
import com.siimkinks.sqlitemagic.CatalogCategorys
import com.siimkinks.sqlitemagic.CatalogCategoryTable.Companion.CATALOG_CATEGORY
import com.siimkinks.sqlitemagic.SELECT
import com.siimkinks.sqlitemagic.entity.EntityReplaceAllResult
import com.siimkinks.sqlitemagic.fixture.model.CatalogCategory
import com.siimkinks.sqlitemagic.runtime.support.ClearDatabaseRule
import org.junit.Rule
import org.junit.Test

internal class ReplaceAllRuntimeTest {
  @get:Rule
  val clearDatabase = ClearDatabaseRule()

  @Test
  fun deletesMoreRowsThanOneStatementCanBind() {
    CatalogCategorys
      .insert(
        List(2_500) {
          CatalogCategory(
            id = it.toLong(),
            slug = "category $it"
          )
        }
      )
      .execute()

    val results = List(2) {
      CatalogCategorys
        .replaceAll(listOf(TOOLS))
        .where(CATALOG_CATEGORY.ID LESS_THAN 2_400L)
        .execute()
    }

    assertThat(results)
      .containsExactly(
        EntityReplaceAllResult(
          inserted = 0,
          updated = 1,
          deleted = 2_399,
          unchanged = 0
        ),
        EntityReplaceAllResult(
          inserted = 0,
          updated = 0,
          deleted = 0,
          unchanged = 1
        )
      )
      .inOrder()
    assertThat(
      (SELECT FROM CATALOG_CATEGORY)
        .count()
        .execute()
    )
      .isEqualTo(101)
  }

  @Test
  fun movesARowAwayFromItsDeletedParent() {
    val garden = CatalogCategory(
      id = 2,
      slug = "garden"
    )
    val spades = CatalogCategory(
      id = 3,
      slug = "spades",
      parentId = TOOLS.id
    )
    val moved = spades.copy(parentId = garden.id)

    val results = listOf(listOf(TOOLS, garden, spades), listOf(garden, moved)).map {
      CatalogCategorys
        .replaceAll(it)
        .execute()
    }

    assertThat(results)
      .containsExactly(
        EntityReplaceAllResult(
          inserted = 3,
          updated = 0,
          deleted = 0,
          unchanged = 0
        ),
        EntityReplaceAllResult(
          inserted = 0,
          updated = 1,
          deleted = 1,
          unchanged = 1
        )
      )
      .inOrder()
    assertThat((SELECT FROM CATALOG_CATEGORY).execute())
      .containsExactly(garden, moved)
  }

  private companion object {
    val TOOLS = CatalogCategory(
      id = 1,
      slug = "tools"
    )
  }
}
