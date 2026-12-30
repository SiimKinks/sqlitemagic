package com.siimkinks.sqlitemagic.rxjava3

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.google.common.truth.Truth.assertThat
import com.siimkinks.sqlitemagic.SqliteMagic
import com.siimkinks.sqlitemagic.TestGeneratedDatabase
import com.siimkinks.sqlitemagic.builder
import com.siimkinks.sqlitemagic.internal.ReactiveAdapterSupport.adapterSetting
import io.reactivex.rxjava3.schedulers.Schedulers
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

internal class QuerySchedulerTest {
  @get:Rule
  val folder = TemporaryFolder()

  @Test
  fun `scheduleRxQueriesOn sets the query scheduler of the connections that the builder opens`() {
    val scheduler = Schedulers.trampoline()
    fun builder() = SqliteMagic
      .builder(folder.root)
      .database(TestGeneratedDatabase(tableCount = 0))
      .driver(BundledSQLiteDriver())

    val schedulers = listOf(
      builder(),
      builder().scheduleRxQueriesOn(scheduler)
    ).map { configured ->
      configured
        .openNewConnection()
        .use { connection ->
          adapterSetting(
            connection = connection,
            key = QUERY_SCHEDULER
          )
        }
    }

    assertThat(schedulers)
      .containsExactly(null, scheduler)
      .inOrder()
  }
}
