package com.siimkinks.sqlitemagic.runtime.contract.trigger

import com.google.common.truth.Truth.assertThat
import com.siimkinks.sqlitemagic.COUNT
import com.siimkinks.sqlitemagic.DELETE
import com.siimkinks.sqlitemagic.DbConnection
import com.siimkinks.sqlitemagic.INSERT
import com.siimkinks.sqlitemagic.MemoFtsTable.Companion.MEMO_FTS
import com.siimkinks.sqlitemagic.MemoTable.Companion.MEMO
import com.siimkinks.sqlitemagic.QueryCompositionAuthorTable.Companion.QUERY_COMPOSITION_AUTHOR
import com.siimkinks.sqlitemagic.QueryCompositionAuthorViewTable.Companion.QUERY_COMPOSITION_AUTHOR_VIEW
import com.siimkinks.sqlitemagic.SELECT
import com.siimkinks.sqlitemagic.TRIGGER
import com.siimkinks.sqlitemagic.TriggerDefinition
import com.siimkinks.sqlitemagic.UPDATE
import com.siimkinks.sqlitemagic.asValue
import com.siimkinks.sqlitemagic.delete
import com.siimkinks.sqlitemagic.fixture.model.fulltext.Memo
import com.siimkinks.sqlitemagic.fixture.view.QueryCompositionAuthor
import com.siimkinks.sqlitemagic.insert
import com.siimkinks.sqlitemagic.persist
import com.siimkinks.sqlitemagic.runtime.support.assertConstraintFailure
import com.siimkinks.sqlitemagic.runtime.support.openNamedConnection
import com.siimkinks.sqlitemagic.runtime.support.withNamedDatabase
import com.siimkinks.sqlitemagic.rxjava3.observe
import org.junit.Test

private const val DATABASE_NAME = "sql-trigger.db"

internal class SqlTriggerRuntimeTest {
  private val memo = Memo(
    code = "a",
    rowId = 1,
    title = "Dune",
    text = "spice"
  )

  @Test
  fun registeredTriggersRunInOrderAndFollowTheListOfEachOpen() = withNamedDatabase(DATABASE_NAME) { application ->
    val first = logging("first")
    val second = logging("second")

    val lists = listOf(
      listOf(first, second) to listOf("first", "second"),
      listOf(second, first) to listOf("second", "first"),
      listOf(second) to listOf("second"),
      emptyList<TriggerDefinition>() to emptyList()
    )

    val logs = lists.map { (triggers) ->
      openNamedConnection(
        application = application,
        databaseName = DATABASE_NAME,
        triggers = triggers
      )
      .use { connection ->
        connection.clearData()
        memo.insert()
          .usingConnection(connection)
          .execute()
        connection.authors()
      }
    }

    assertThat(logs)
      .isEqualTo(lists.map { (_, names) -> names })
  }

  @Test
  fun fullTextIndexFollowsAnEntityThatATriggerRewrites() = withTriggers(
    TRIGGER("rewrite") AFTER INSERT ON MEMO BEGIN {
      (
        UPDATE
            TABLE MEMO
            SET (MEMO.TEXT to "melange")
            WHERE (MEMO.ROW_ID IS NEW.ROW_ID)
      )
    },
    TRIGGER("extend") AFTER UPDATE OF MEMO.TEXT ON MEMO WHEN { NEW.TEXT IS "sand" } BEGIN {
      (
        UPDATE
            TABLE MEMO
            SET (MEMO.TEXT to "sand worm")
            WHERE (MEMO.ROW_ID IS NEW.ROW_ID)
      )
    }
  ) { connection ->
    memo.persist()
      .usingConnection(connection)
      .execute()
    val inserted = connection.matches()
    memo.copy(text = "sand")
      .persist()
      .usingConnection(connection)
      .execute()

    assertThat(inserted to connection.matches())
      .isEqualTo(listOf("melange") to listOf("sand", "worm"))
    MEMO_FTS
      .integrityCheck()
      .usingConnection(connection)
      .execute()
  }

  @Test
  fun raiseFailsTheOperationWithItsMessage() = withTriggers(
    TRIGGER("guard") BEFORE DELETE ON MEMO BEGIN {
      RAISE(ABORT, "Memos are kept")
    }
  ) { connection ->
    memo.insert()
      .usingConnection(connection)
      .execute()

    val failure = assertConstraintFailure {
      (DELETE FROM MEMO)
        .usingConnection(connection)
        .execute()
    }

    assertThat(failure)
      .hasMessageThat()
      .contains("Memos are kept")
    assertThat(connection.matches())
      .isEqualTo(listOf("spice"))
  }

  @Test
  fun observedQueriesFollowTheTablesThatTriggersChange() = withTriggers(
    TRIGGER("write_view") INSTEAD_OF INSERT ON QUERY_COMPOSITION_AUTHOR_VIEW BEGIN {
      INSERT
        .INTO(QUERY_COMPOSITION_AUTHOR)
        .COLUMNS(
          QUERY_COMPOSITION_AUTHOR.ID,
          QUERY_COMPOSITION_AUTHOR.NAME
        )
        .VALUES(
          NEW.QUERY_COMPOSITION_AUTHOR_ID,
          NEW.QUERY_COMPOSITION_AUTHOR_NAME
        )
    },
    logging("logged")
  ) { connection ->
    val authors = (SELECT FROM QUERY_COMPOSITION_AUTHOR)
      .usingConnection(connection)
      .observe()
      .runQuery()
      .test()

    memo.insert()
      .usingConnection(connection)
      .execute()
    INSERT
      .INTO(QUERY_COMPOSITION_AUTHOR_VIEW)
      .COLUMNS(
        QUERY_COMPOSITION_AUTHOR_VIEW.QUERY_COMPOSITION_AUTHOR_ID,
        QUERY_COMPOSITION_AUTHOR_VIEW.QUERY_COMPOSITION_AUTHOR_NAME
      )
      .VALUES(2L, "viewed")
      .usingConnection(connection)
      .execute()

    val logged = QueryCompositionAuthor(
      id = 0,
      name = "logged"
    )
    val viewed = QueryCompositionAuthor(
      id = 2,
      name = "viewed"
    )
    authors
      .assertValues(
        emptyList(),
        listOf(logged),
        listOf(logged, viewed)
      )
      .dispose()
  }

  @Test
  fun observedQueriesFollowASkippedRowWhoseTriggerWrote() = withTriggers(
    TRIGGER("keep") BEFORE DELETE ON MEMO BEGIN {
      listOf(
        INSERT
          .INTO(QUERY_COMPOSITION_AUTHOR)
          .COLUMNS(
            QUERY_COMPOSITION_AUTHOR.ID,
            QUERY_COMPOSITION_AUTHOR.NAME
          )
          .VALUES(1L, "kept"),
        RAISE(IGNORE)
      )
    }
  ) { connection ->
    memo.insert()
      .usingConnection(connection)
      .execute()
    val authors = (SELECT FROM QUERY_COMPOSITION_AUTHOR)
      .usingConnection(connection)
      .observe()
      .runQuery()
      .test()

    val deleted = memo
      .delete()
      .usingConnection(connection)
      .execute()

    val kept = QueryCompositionAuthor(
      id = 1,
      name = "kept"
    )
    assertThat(deleted)
      .isEqualTo(0)
    authors
      .assertValues(emptyList(), listOf(kept))
      .dispose()
  }

  private fun logging(
    name: String
  ) = TRIGGER(name) AFTER INSERT ON MEMO BEGIN {
    INSERT
      .INTO(QUERY_COMPOSITION_AUTHOR)
      .COLUMNS(
        QUERY_COMPOSITION_AUTHOR.ID,
        QUERY_COMPOSITION_AUTHOR.NAME
      )
      .SELECT(
        SELECT
          .COLUMNS(COUNT(), name.asValue())
          .FROM(QUERY_COMPOSITION_AUTHOR)
      )
  }

  private fun withTriggers(
    vararg triggers: TriggerDefinition,
    block: (DbConnection) -> Unit
  ) = withNamedDatabase(DATABASE_NAME) { application ->
    openNamedConnection(
      application = application,
      databaseName = DATABASE_NAME,
      triggers = triggers.asList()
    )
    .use(block)
  }

  private fun DbConnection.authors() = (
    SELECT
        COLUMN QUERY_COMPOSITION_AUTHOR.NAME
        FROM QUERY_COMPOSITION_AUTHOR
        ORDER_BY QUERY_COMPOSITION_AUTHOR.ID.ASC()
  )
  .usingConnection(this)
  .execute()

  private fun DbConnection.matches() = listOf("spice", "melange", "sand", "worm").filter { word ->
    (
      SELECT
          FROM MEMO
          WHERE (MEMO_FTS MATCH word)
    )
    .usingConnection(this)
    .execute()
    .isNotEmpty()
  }
}
