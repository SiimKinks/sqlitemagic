package com.siimkinks.sqlitemagic.migration

import com.google.common.truth.Truth.assertThat
import com.siimkinks.sqlitemagic.migration.SchemaForeignKeyAction.CASCADE
import com.siimkinks.sqlitemagic.migration.SchemaForeignKeyAction.NO_ACTION
import com.siimkinks.sqlitemagic.migration.SchemaForeignKeyAction.RESTRICT
import com.siimkinks.sqlitemagic.migration.SchemaForeignKeyAction.SET_DEFAULT
import com.siimkinks.sqlitemagic.migration.SchemaForeignKeyAction.SET_NULL
import org.junit.Test

internal class SchemaForeignKeyTest {
  @Test
  fun `reads the foreign keys of columns with their actions`() {
    val actions = mapOf(
      "" to (NO_ACTION to NO_ACTION),
      " ON DELETE NO ACTION ON UPDATE RESTRICT" to (NO_ACTION to RESTRICT),
      " ON DELETE RESTRICT" to (RESTRICT to NO_ACTION),
      " on update cascade on delete set null" to (SET_NULL to CASCADE),
      " ON DELETE SET DEFAULT ON UPDATE SET NULL" to (SET_DEFAULT to SET_NULL)
    )

    assertThat(
      actions.mapValues { (clause, _) ->
        SchemaForeignKey.readAll(
          """CREATE TABLE "book" ("id" INTEGER PRIMARY KEY, "author" INTEGER REFERENCES "author"("id")$clause)"""
        )
      }
    ).isEqualTo(
      actions.mapValues { (_, expected) ->
        listOf(
          SchemaForeignKey(
            columns = listOf("author"),
            referencedTable = "author",
            referencedColumns = listOf("id"),
            onDelete = expected.first,
            onUpdate = expected.second
          )
        )
      }
    )
  }

  @Test
  fun `reads foreign keys of several columns in their order`() {
    assertThat(
      SchemaForeignKey.readAll(
        """
        CREATE TABLE IF NOT EXISTS "task" (
          "owner" INTEGER NOT NULL REFERENCES [user] (id) DEFERRABLE INITIALLY DEFERRED,
          "tenant" INTEGER, "project" INTEGER DEFAULT (1 + 2),
          "note" TEXT DEFAULT 'REFERENCES fake(id) ON DELETE CASCADE',
          FOREIGN KEY ("project", "tenant") REFERENCES "project"("id", "tenant") ON DELETE CASCADE
        )
        """
      )
    ).containsExactly(
      SchemaForeignKey(
        columns = listOf("owner"),
        referencedTable = "user",
        referencedColumns = listOf("id"),
        deferred = true
      ),
      SchemaForeignKey(
        columns = listOf("project", "tenant"),
        referencedTable = "project",
        referencedColumns = listOf("id", "tenant"),
        onDelete = CASCADE
      )
    ).inOrder()
  }
}
