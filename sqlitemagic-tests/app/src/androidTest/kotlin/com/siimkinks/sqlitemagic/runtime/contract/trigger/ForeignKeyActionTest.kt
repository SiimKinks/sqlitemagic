package com.siimkinks.sqlitemagic.runtime.contract.trigger

import android.database.SQLException
import com.google.common.truth.Truth.assertThat
import com.siimkinks.sqlitemagic.CatalogCategoryTable.Companion.CATALOG_CATEGORY
import com.siimkinks.sqlitemagic.CatalogProductTable.Companion.CATALOG_PRODUCT
import com.siimkinks.sqlitemagic.SELECT
import com.siimkinks.sqlitemagic.SqliteMagic
import com.siimkinks.sqlitemagic.delete
import com.siimkinks.sqlitemagic.fixture.model.CatalogCategory
import com.siimkinks.sqlitemagic.fixture.model.CatalogProduct
import com.siimkinks.sqlitemagic.insert
import com.siimkinks.sqlitemagic.runtime.support.ClearDatabaseRule
import com.siimkinks.sqlitemagic.runtime.support.RxJava2Adapter
import com.siimkinks.sqlitemagic.runtime.support.record
import com.siimkinks.sqlitemagic.update
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test

internal class ForeignKeyActionTest {
  @get:Rule
  val clearDatabase = ClearDatabaseRule()

  @Test
  fun refreshesQueriesOverRowsThatActionsChange() {
    val tools = CatalogCategory(
      id = 1,
      slug = "tools"
    )
    val garden = CatalogCategory(
      id = 2,
      slug = "garden"
    )
    val spade = CatalogProduct(
      id = 1,
      categoryId = 1,
      shelfSlug = "garden"
    )
    insert(listOf(tools, garden), spade)
    val products = RxJava2Adapter
      .runQuery(SELECT FROM CATALOG_PRODUCT)
      .record()
    try {
      garden
        .copy(slug = "outdoor")
        .update()
        .execute()
      tools
        .delete()
        .execute()

      products
        .assertNoErrors()
        .assertValuesOnly(
          listOf(spade),
          listOf(spade.copy(shelfSlug = "outdoor")),
          listOf(
            spade.copy(
              categoryId = null,
              shelfSlug = "outdoor"
            )
          )
        )
    } finally {
      products.dispose()
    }
  }

  @Test
  fun checksRestrictedRowsAtOnceAndDeferredOnesAtCommit() {
    val parent = CatalogCategory(
      id = 1,
      slug = "parent"
    )
    val child = CatalogCategory(
      id = 2,
      slug = "child",
      parentId = 1
    )
    insert(listOf(parent, child))
    val transaction = SqliteMagic
      .getDefaultConnection()
      .newTransaction()
    CatalogProduct(
      id = 1,
      categoryId = null,
      shelfSlug = "missing"
    )
    .insert()
    .execute()
    transaction.markSuccessful()

    assertThrows(SQLException::class.java) {
      parent
        .delete()
        .execute()
    }
    assertThrows(SQLException::class.java, transaction::end)
    assertThat(
      (SELECT FROM CATALOG_PRODUCT)
        .count()
        .execute()
    )
    .isEqualTo(0)
    assertThat((SELECT FROM CATALOG_CATEGORY).execute())
      .containsExactly(parent, child)
  }

  @Test
  fun clearsTablesThatReferenceThemselves() {
    val categories = (1L .. 3L).map { id ->
      CatalogCategory(
        id = id,
        slug = "category $id",
        parentId = (id - 1).takeIf { it > 0 }
      )
    }
    insert(
      categories,
      CatalogProduct(
        id = 1,
        categoryId = 3,
        shelfSlug = "category 1"
      )
    )

    SqliteMagic
      .getDefaultConnection()
      .clearData()

    assertThat(
      (SELECT FROM CATALOG_CATEGORY)
        .count()
        .execute()
    )
    .isEqualTo(0)
    assertThat(
      (SELECT FROM CATALOG_PRODUCT)
        .count()
        .execute()
    )
    .isEqualTo(0)
  }

  private fun insert(
    categories: List<CatalogCategory>,
    vararg products: CatalogProduct
  ) {
    categories.forEach {
      it.insert()
        .execute()
    }
    products.forEach {
      it.insert()
        .execute()
    }
  }
}
