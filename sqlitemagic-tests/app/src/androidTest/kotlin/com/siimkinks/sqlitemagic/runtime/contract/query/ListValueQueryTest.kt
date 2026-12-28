package com.siimkinks.sqlitemagic.runtime.contract.query

import com.google.common.truth.Truth.assertThat
import com.siimkinks.sqlitemagic.AND
import com.siimkinks.sqlitemagic.DELETE
import com.siimkinks.sqlitemagic.DbConnection
import com.siimkinks.sqlitemagic.EntityWithRelationshipTable.Companion.ENTITY_WITH_RELATIONSHIP
import com.siimkinks.sqlitemagic.GREATER_THAN
import com.siimkinks.sqlitemagic.Row2
import com.siimkinks.sqlitemagic.SELECT
import com.siimkinks.sqlitemagic.ScalarStorageEntityTable.Companion.SCALAR_STORAGE_ENTITY
import com.siimkinks.sqlitemagic.SimpleMutableEntityTable.Companion.SIMPLE_MUTABLE_ENTITY
import com.siimkinks.sqlitemagic.asList
import com.siimkinks.sqlitemagic.fixture.model.EntityWithRelationship
import com.siimkinks.sqlitemagic.fixture.model.ScalarStorageEntity
import com.siimkinks.sqlitemagic.fixture.model.SimpleMutableEntity
import com.siimkinks.sqlitemagic.inTransaction
import com.siimkinks.sqlitemagic.insert
import com.siimkinks.sqlitemagic.minus
import com.siimkinks.sqlitemagic.queryDeep
import com.siimkinks.sqlitemagic.runtime.support.ClearDatabaseRule
import com.siimkinks.sqlitemagic.runtime.support.insertedResult
import com.siimkinks.sqlitemagic.runtime.support.openNamedConnection
import com.siimkinks.sqlitemagic.runtime.support.withNamedDatabase
import org.junit.Rule
import org.junit.Test

private const val LIST_DATABASE_NAME = "list-value-runtime.db"
private const val PAYLOAD_SIZE = 64 * 1024
private const val ROW_COUNT = 70

internal class ListValueQueryTest {
  @get:Rule
  val clearDatabase = ClearDatabaseRule()

  @Test
  fun listsReadGeneratedEntitiesForEachRow() {
    val parents = List(size = 3) { parent ->
      EntityWithRelationship().apply {
        value = "parent $parent"
        relatedEntity = SimpleMutableEntity(value = "related $parent")
        count = parent
      }
    }
    parents.forEach {
      insertedResult(
        result = it
          .insert()
          .execute(),
        modelName = "EntityWithRelationship"
      )
    }
    val owners = (
      SELECT
          FROM ENTITY_WITH_RELATIONSHIP
          WHERE (ENTITY_WITH_RELATIONSHIP.RELATED_ENTITY IS SIMPLE_MUTABLE_ENTITY.ID)
    )
    .queryDeep()
    .asList()
    val query = (
      SELECT
          .COLUMNS(SIMPLE_MUTABLE_ENTITY, owners)
          FROM SIMPLE_MUTABLE_ENTITY
          ORDER_BY SIMPLE_MUTABLE_ENTITY.ID.ASC()
    )

    assertThat(query.execute()).isEqualTo(
      parents.map {
        Row2(checkNotNull(it.relatedEntity), listOf(it))
      }
    )
  }

  @Test
  fun listsMatchValuesOfEveryStorageClass() {
    val entities = List(size = 2) { index ->
      ScalarStorageEntity(
        id = index + 1L,
        longValue = Long.MAX_VALUE - index,
        nullableLong = null,
        floatValue = 0.1f + index,
        nullableFloat = null,
        byteValue = index.toByte(),
        nullableByte = null,
        byteArray = byteArrayOf(0, index.toByte()),
        nullableByteArray = null,
        boxedByteArray = arrayOf(index.toByte()),
        nullableBoxedByteArray = null
      )
    }
    entities.forEach {
      insertedResult(
        result = it
          .insert()
          .execute(),
        modelName = "ScalarStorageEntity"
      )
    }
    val same = SCALAR_STORAGE_ENTITY AS "same"
    val matches = (
      SELECT
          FROM same
          WHERE (
            (same.LONG_VALUE IS SCALAR_STORAGE_ENTITY.LONG_VALUE)
                AND (same.FLOAT_VALUE IS SCALAR_STORAGE_ENTITY.FLOAT_VALUE)
                AND (same.BYTE_ARRAY IS SCALAR_STORAGE_ENTITY.BYTE_ARRAY)
                AND (same.NULLABLE_LONG IS_NOT_DISTINCT_FROM SCALAR_STORAGE_ENTITY.NULLABLE_LONG)
          )
    )
    .asList()
    val query = (
      SELECT
          .COLUMNS(SCALAR_STORAGE_ENTITY.ID, matches)
          FROM SCALAR_STORAGE_ENTITY
          ORDER_BY SCALAR_STORAGE_ENTITY.ID.ASC()
    )

    assertThat(query.execute()).isEqualTo(
      entities.map {
        Row2(checkNotNull(it.id), listOf(it))
      }
    )
  }

  @Test
  fun listsLargerThanACursorWindowReadOneSnapshotWhileAWriteCommits() = withNamedDatabase(
    databaseName = LIST_DATABASE_NAME
  ) { application ->
    openNamedConnection(
      application = application,
      databaseName = LIST_DATABASE_NAME
    )
    .use { connection ->
      val rows = connection.insertRows()
      val previous = SIMPLE_MUTABLE_ENTITY AS "previous"
      val latest = (
        SELECT
            FROM previous
            WHERE (
              (previous.ID GREATER_THAN (SIMPLE_MUTABLE_ENTITY.ID - 3L)) AND
                  (previous.ID LESS_OR_EQUAL SIMPLE_MUTABLE_ENTITY.ID)
            )
            ORDER_BY previous.ID.DESC()
      )
      .asList()
      val small = (
        SELECT
            .COLUMNS(SIMPLE_MUTABLE_ENTITY.ID, latest)
            FROM SIMPLE_MUTABLE_ENTITY
            ORDER_BY SIMPLE_MUTABLE_ENTITY.ID.ASC()
      )
      .usingConnection(connection)
      val large = (
        SELECT
            .COLUMNS(SIMPLE_MUTABLE_ENTITY, latest)
            FROM SIMPLE_MUTABLE_ENTITY
            ORDER_BY SIMPLE_MUTABLE_ENTITY.ID.ASC()
      )
      .usingConnection(connection)
      val lists = rows.indices.map { index ->
        rows.subList(maxOf(0, index - 2), index + 1)
          .reversed()
      }

      val largeRows = large.execute()
      val nested = large.useRows { outer ->
        outer
          .take(1)
          .map {
            small.execute()
          }
          .single()
      }
      val duringWrite = small.useRows { read ->
        read
          .onEachIndexed { index, _ ->
            if (index == 0) {
              (DELETE FROM SIMPLE_MUTABLE_ENTITY)
                .usingConnection(connection)
                .execute()
            }
          }
          .toList()
      }

      val smallRows = rows.zip(lists) { row, list ->
        Row2(checkNotNull(row.id), list)
      }
      assertThat(largeRows).isEqualTo(
        rows.zip(lists) { row, list ->
          Row2(row, list)
        }
      )
      assertThat(nested)
        .isEqualTo(smallRows)
      assertThat(duringWrite)
        .isEqualTo(smallRows)
      assertThat(small.execute())
        .isEmpty()
    }
  }

  private fun DbConnection.insertRows(): List<SimpleMutableEntity> {
    val payload = "x".repeat(PAYLOAD_SIZE)
    val rows = List(size = ROW_COUNT) { position ->
      SimpleMutableEntity(
        id = position + 1L,
        value = "$position:$payload"
      )
    }
    inTransaction {
      rows.forEach {
        insertedResult(
          result = it
            .insert()
            .usingConnection(this)
            .execute(),
          modelName = "SimpleMutableEntity"
        )
      }
    }
    return rows
  }
}
