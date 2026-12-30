package com.siimkinks.sqlitemagic

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.siimkinks.sqlitemagic.ConflictAlgorithm.Companion.CONFLICT_IGNORE
import com.siimkinks.sqlitemagic.ConflictAlgorithm.Companion.CONFLICT_NONE
import com.siimkinks.sqlitemagic.entity.EntityPersistResult
import com.siimkinks.sqlitemagic.exception.OperationFailedException
import org.junit.Assert.assertThrows
import org.junit.Test

internal class EntityPersistOperationsTest {
  @Test
  fun `persist maps update and insert outcomes with correct side effects`() {
    data class PersistCase(
      val label: String,
      val withoutRowId: Boolean,
      val updateResults: List<Int>,
      val insertResults: List<Long?>,
      val conflictAlgorithm: Int,
      val expectedResult: EntityPersistResult?,
      val expectedGeneratedRowId: Long?,
      val expectedTriggers: List<Set<String>>
    )
    listOf(
      PersistCase(
        label = "updated",
        withoutRowId = false,
        updateResults = listOf(1),
        insertResults = emptyList(),
        conflictAlgorithm = CONFLICT_NONE,
        expectedResult = EntityPersistResult.Updated,
        expectedGeneratedRowId = 5L,
        expectedTriggers = listOf(setOf("books"))
      ),
      PersistCase(
        label = "inserted",
        withoutRowId = false,
        updateResults = listOf(0),
        insertResults = listOf(7L),
        conflictAlgorithm = CONFLICT_NONE,
        expectedResult = EntityPersistResult.Inserted(7L),
        expectedGeneratedRowId = 7L,
        expectedTriggers = listOf(setOf("books"))
      ),
      PersistCase(
        label = "ignored",
        withoutRowId = false,
        updateResults = listOf(0),
        insertResults = listOf(null),
        conflictAlgorithm = CONFLICT_IGNORE,
        expectedResult = EntityPersistResult.Ignored,
        expectedGeneratedRowId = 5L,
        expectedTriggers = emptyList()
      ),
      PersistCase(
        label = "failure",
        withoutRowId = false,
        updateResults = listOf(0),
        insertResults = listOf(null),
        conflictAlgorithm = CONFLICT_NONE,
        expectedResult = null,
        expectedGeneratedRowId = 5L,
        expectedTriggers = emptyList()
      ),
      PersistCase(
        label = "without rowid inserted",
        withoutRowId = true,
        updateResults = listOf(0, 1),
        insertResults = emptyList(),
        conflictAlgorithm = CONFLICT_NONE,
        expectedResult = EntityPersistResult.Inserted(null),
        expectedGeneratedRowId = 5L,
        expectedTriggers = listOf(setOf("books"))
      ),
      PersistCase(
        label = "without rowid ignored",
        withoutRowId = true,
        updateResults = listOf(0, 0),
        insertResults = emptyList(),
        conflictAlgorithm = CONFLICT_IGNORE,
        expectedResult = EntityPersistResult.Ignored,
        expectedGeneratedRowId = 5L,
        expectedTriggers = emptyList()
      ),
      PersistCase(
        label = "without rowid failure",
        withoutRowId = true,
        updateResults = listOf(0, 0),
        insertResults = emptyList(),
        conflictAlgorithm = CONFLICT_NONE,
        expectedResult = null,
        expectedGeneratedRowId = 5L,
        expectedTriggers = emptyList()
      )
    ).forEach { case ->
      val connection = newConnection()
      connection.sqliteConnection.updateResults += case.updateResults
      connection.sqliteConnection.insertResults += case.insertResults
      val entity = TestEntity(generatedRowId = 5L)
      val operation = TestAdapter(withoutRowId = case.withoutRowId)
        .persist(entity)
        .usingConnection(connection.dbConnection)
        .conflictAlgorithm(case.conflictAlgorithm)

      when (val expectedResult = case.expectedResult) {
        null -> assertThrows(OperationFailedException::class.java, operation::execute)
        else -> assertWithMessage(case.label)
          .that(operation.execute())
          .isEqualTo(expectedResult)
      }
      assertWithMessage(case.label)
        .that(entity)
        .isEqualTo(TestEntity(generatedRowId = case.expectedGeneratedRowId))
      assertWithMessage(case.label)
        .that(connection.triggers)
        .containsExactlyElementsIn(case.expectedTriggers)
    }
  }

  @Test
  fun `persist skips update without selected identity and supports explicit identity`() {
    val missingDefaultConnection = newConnection()
    missingDefaultConnection.sqliteConnection.insertResults += 8L
    val missingDefaultEntity = TestEntity(
      id = "",
      key = "key-1",
      name = "name"
    )

    assertThat(
      TestAdapter()
        .persist(missingDefaultEntity)
        .usingConnection(missingDefaultConnection.dbConnection)
        .execute()
    ).isEqualTo(EntityPersistResult.Inserted(8L))
    assertThat(missingDefaultConnection.statementSql).containsExactly(
      "INSERT INTO books (id, key, name) VALUES (?, ?, ?)"
    )

    val explicitConnection = newConnection()
    explicitConnection.sqliteConnection.updateResults += 1
    val explicitEntity = TestEntity(
      id = "",
      key = "key-1",
      name = "name"
    )

    assertThat(
      TestAdapter()
        .persist(explicitEntity)
        .usingConnection(explicitConnection.dbConnection)
        .byColumn(TestSchema.key)
        .execute()
    ).isEqualTo(EntityPersistResult.Updated)
    assertThat(explicitConnection.statementSql).containsExactly("UPDATE books SET name=? WHERE key=?")
    assertThat(explicitConnection.statementBindings).containsExactly(mapOf(1 to "name", 2 to "key-1"))
  }

  @Test
  fun `ignoring null values uses update no-op, variable insert, and default insert statements`() {
    data class NullOmissionCase(
      val label: String,
      val omitAllInsertValues: Boolean,
      val updateResult: Int,
      val insertResult: Long?,
      val byKey: Boolean,
      val expectedResult: EntityPersistResult,
      val expectedSql: List<String>,
      val expectedBindings: List<Map<Int, Any?>>
    )
    listOf(
      NullOmissionCase(
        label = "default identity update",
        omitAllInsertValues = false,
        updateResult = 1,
        insertResult = null,
        byKey = false,
        expectedResult = EntityPersistResult.Updated,
        expectedSql = listOf("""UPDATE main."books" SET "id"="id" WHERE "id"=?"""),
        expectedBindings = listOf(mapOf(1 to "id-1"))
      ),
      NullOmissionCase(
        label = "explicit identity update",
        omitAllInsertValues = false,
        updateResult = 1,
        insertResult = null,
        byKey = true,
        expectedResult = EntityPersistResult.Updated,
        expectedSql = listOf("""UPDATE main."books" SET "key"="key" WHERE "key"=?"""),
        expectedBindings = listOf(mapOf(1 to "key-1"))
      ),
      NullOmissionCase(
        label = "variable insert",
        omitAllInsertValues = false,
        updateResult = 0,
        insertResult = 9L,
        byKey = false,
        expectedResult = EntityPersistResult.Inserted(9L),
        expectedSql = listOf(
          """UPDATE main."books" SET "id"="id" WHERE "id"=?""",
          """INSERT INTO main."books"("id","key") VALUES (?,?)"""
        ),
        expectedBindings = listOf(
          mapOf(1 to "id-1"),
          mapOf(1 to "id-1", 2 to "key-1")
        )
      ),
      NullOmissionCase(
        label = "default insert",
        omitAllInsertValues = true,
        updateResult = 0,
        insertResult = 10L,
        byKey = false,
        expectedResult = EntityPersistResult.Inserted(10L),
        expectedSql = listOf(
          """UPDATE main."books" SET "id"="id" WHERE "id"=?""",
          """INSERT INTO main."books" DEFAULT VALUES"""
        ),
        expectedBindings = listOf(
          mapOf(1 to "id-1"),
          emptyMap()
        )
      )
    ).forEach { case ->
      val connection = newConnection()
      connection.sqliteConnection.updateResults += case.updateResult
      case.insertResult?.let(connection.sqliteConnection.insertResults::add)
      val operation = TestAdapter(omitNullInsertValues = case.omitAllInsertValues)
        .persist(TestEntity(name = null))
        .usingConnection(connection.dbConnection)
        .ignoreNullValues()
      val actualResult = when {
        case.byKey -> operation.byColumn(TestSchema.key)
          .execute()
        else -> operation.execute()
      }

      assertWithMessage(case.label)
        .that(actualResult)
        .isEqualTo(case.expectedResult)
      assertWithMessage(case.label)
        .that(connection.statementSql)
        .containsExactlyElementsIn(case.expectedSql)
        .inOrder()
      assertWithMessage(case.label)
        .that(connection.statementBindings)
        .containsExactlyElementsIn(case.expectedBindings)
        .inOrder()
      assertWithMessage(case.label)
        .that(connection.triggers)
        .containsExactly(setOf("books"))
    }
  }

  @Test
  fun `reused persist builder rebuilds variable statement when conflict changes`() {
    val connection = newConnection()
    connection.sqliteConnection.updateResults += listOf(0, 0)
    connection.sqliteConnection.insertResults += listOf(7L, null)
    val entity = TestEntity(name = null)
    val builder = TestAdapter()
      .persist(entity)
      .usingConnection(connection.dbConnection)
      .ignoreNullValues()

    assertThat(builder.execute()).isEqualTo(EntityPersistResult.Inserted(rowId = 7L))
    assertThat(
      builder
        .conflictAlgorithm(CONFLICT_IGNORE)
        .execute()
    ).isEqualTo(EntityPersistResult.Ignored)
    assertThat(connection.statementSql)
      .containsExactly(
        """UPDATE main."books" SET "id"="id" WHERE "id"=?""",
        """INSERT INTO main."books"("id","key") VALUES (?,?)""",
        """UPDATE OR IGNORE main."books" SET "id"="id" WHERE "id"=?""",
        """INSERT OR IGNORE INTO main."books"("id","key") VALUES (?,?)"""
      )
      .inOrder()
    assertThat(entity).isEqualTo(
      TestEntity(
        name = null,
        generatedRowId = 7L
      )
    )
  }
}
