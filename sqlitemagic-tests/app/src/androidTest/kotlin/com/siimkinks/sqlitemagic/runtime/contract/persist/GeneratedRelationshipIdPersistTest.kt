package com.siimkinks.sqlitemagic.runtime.contract.persist

import androidx.sqlite.execSQL
import com.google.common.truth.Truth.assertWithMessage
import com.siimkinks.sqlitemagic.GeneratedRelationshipIdOwners
import com.siimkinks.sqlitemagic.ReaderRelationshipBookTable.Companion.READER_RELATIONSHIP_BOOK
import com.siimkinks.sqlitemagic.ReaderRelationshipBooks
import com.siimkinks.sqlitemagic.SELECT
import com.siimkinks.sqlitemagic.delete
import com.siimkinks.sqlitemagic.entity.EntityPersistResult.Updated
import com.siimkinks.sqlitemagic.fixture.model.GeneratedLeafId
import com.siimkinks.sqlitemagic.fixture.model.GeneratedNullableLeafId
import com.siimkinks.sqlitemagic.fixture.model.GeneratedNullableRelationshipId
import com.siimkinks.sqlitemagic.fixture.model.GeneratedNullableRelationshipIdOwner
import com.siimkinks.sqlitemagic.fixture.model.GeneratedRelationshipId
import com.siimkinks.sqlitemagic.fixture.model.GeneratedRelationshipIdOwner
import com.siimkinks.sqlitemagic.fixture.model.GeneratedWithoutRowIdRelationshipId
import com.siimkinks.sqlitemagic.fixture.view.ReaderRelationshipAuthor
import com.siimkinks.sqlitemagic.fixture.view.ReaderRelationshipBook
import com.siimkinks.sqlitemagic.insert
import com.siimkinks.sqlitemagic.persist
import com.siimkinks.sqlitemagic.runtime.support.ClearDatabaseRule
import com.siimkinks.sqlitemagic.runtime.support.insertedRowId
import com.siimkinks.sqlitemagic.runtime.support.queryRows
import com.siimkinks.sqlitemagic.runtime.support.withDefaultWriter
import org.junit.Rule
import org.junit.Test

internal class GeneratedRelationshipIdPersistTest {
  @get:Rule
  val clearDatabase = ClearDatabaseRule()

  @Test
  fun persistingAnExistingRowStoresTheGeneratedIdOfItsNewImmutableRelationship() {
    data class PersistCase(
      val label: String,
      val persist: (ReaderRelationshipBook) -> Any,
      val expectedResult: Any
    )

    listOf(
      PersistCase(
        label = "persist",
        persist = { book ->
          book.persist()
            .execute()
        },
        expectedResult = Updated
      ),
      PersistCase(
        label = "null-omitting persist",
        persist = { book ->
          book.persist()
            .ignoreNullValues()
            .execute()
        },
        expectedResult = Updated
      ),
      PersistCase(
        label = "bulk persist",
        persist = { book ->
          ReaderRelationshipBooks
            .persist(listOf(book))
            .execute()
        },
        expectedResult = true
      )
    )
    .forEach { case ->
      val bookId = insertedRowId(
        result = ReaderRelationshipBook(
          id = 0L,
          author = ReaderRelationshipAuthor(
            id = 0L,
            name = "Ada"
          )
        )
        .insert()
        .execute(),
        modelName = "ReaderRelationshipBook"
      )

      val result = case.persist(
        ReaderRelationshipBook(
          id = bookId,
          author = ReaderRelationshipAuthor(
            id = 0L,
            name = "${case.label} author"
          )
        )
      )
      val storedAuthor = SELECT
        .FROM(READER_RELATIONSHIP_BOOK)
        .execute()
        .single { it.id == bookId }
        .author
        .name

      assertWithMessage(case.label)
        .that(result to storedAuthor)
        .isEqualTo(case.expectedResult to "${case.label} author")
    }
  }

  @Test
  fun savingStoresTheGeneratedIdOfARelationshipThatIsTheIdOfAnotherRelationship() {
    listOf<Pair<String, (GeneratedRelationshipIdOwner) -> Any>>(
      "insert" to { owner ->
        owner
          .insert()
          .execute()
      },
      "persist" to { owner ->
        owner
          .persist()
          .execute()
      },
      "null-omitting persist" to { owner ->
        owner
          .persist()
          .ignoreNullValues()
          .execute()
      },
      "bulk insert" to { owner ->
        GeneratedRelationshipIdOwners
          .insert(listOf(owner))
          .execute()
      }
    )
    .forEach { (label, save) ->
      save(
        GeneratedRelationshipIdOwner(
          ownerId = label,
          relationshipId = GeneratedRelationshipId(
            id = GeneratedLeafId(
              value = 0L
            )
          ),
          withoutRowIdRelationshipId = GeneratedWithoutRowIdRelationshipId(
            id = GeneratedLeafId(
              value = 0L
            )
          )
        )
      )

      val storedIds = queryRows(
        sql = "SELECT relationship_id, without_row_id_relationship_id FROM generated_relationship_id_owner " +
            "WHERE owner_id = '$label'"
      )
      val savedIds = queryRows(
        sql = "SELECT (SELECT max(id) FROM generated_relationship_id), " +
            "(SELECT max(id) FROM generated_without_row_id_relationship_id)"
      )
      assertWithMessage(label)
        .that(storedIds)
        .isEqualTo(savedIds)
    }
  }

  @Test
  fun persistingReplacesARelationshipIdWhoseTargetNoLongerExists() {
    listOf("persist" to false, "null-omitting persist" to true).forEach { (label, ignoreNullValues) ->
      val missingId = insertedRowId(
        result = GeneratedRelationshipId(
          id = GeneratedLeafId(
            value = 0L
          )
        )
        .insert()
        .execute(),
        modelName = "GeneratedRelationshipId"
      )
      val remainingId = insertedRowId(
        result = GeneratedLeafId(value = 0L)
          .insert()
          .execute(),
        modelName = "GeneratedLeafId"
      )
      GeneratedLeafId(value = missingId)
        .delete()
        .execute()

      val persist = GeneratedRelationshipIdOwner(
        ownerId = label,
        relationshipId = GeneratedRelationshipId(
          id = GeneratedLeafId(
            value = missingId
          )
        ),
        withoutRowIdRelationshipId = GeneratedWithoutRowIdRelationshipId(
          id = GeneratedLeafId(
            value = remainingId
          )
        )
      )
      .persist()
      when {
        ignoreNullValues -> persist.ignoreNullValues()
        else -> persist
      }
      .execute()

      val missingTargets = queryRows(
        sql = "SELECT relationship_id FROM generated_relationship_id_owner " +
            "WHERE relationship_id NOT IN (SELECT value FROM generated_leaf_id)"
      )
      assertWithMessage(label)
        .that(missingTargets)
        .isEmpty()
    }
  }

  @Test
  fun persistingStoresTheGeneratedIdWhenTheRelationshipRowAlreadyExists() {
    listOf("persist" to false, "null-omitting persist" to true).forEach { (label, ignoreNullValues) ->
      val leafId = insertedRowId(
        result = GeneratedLeafId(value = 0L)
          .insert()
          .execute(),
        modelName = "GeneratedLeafId"
      )
      withDefaultWriter {
        it.execSQL("INSERT INTO generated_relationship_id (id) VALUES (${leafId + 1})")
        it.execSQL("INSERT INTO generated_without_row_id_relationship_id (id) VALUES (${leafId + 2})")
      }

      val persist = GeneratedRelationshipIdOwner(
        ownerId = label,
        relationshipId = GeneratedRelationshipId(
          id = GeneratedLeafId(
            value = 0L
          )
        ),
        withoutRowIdRelationshipId = GeneratedWithoutRowIdRelationshipId(
          id = GeneratedLeafId(
            value = 0L
          )
        )
      )
      .persist()
      when {
        ignoreNullValues -> persist.ignoreNullValues()
        else -> persist
      }
      .execute()

      val storedIds = queryRows(
        sql = "SELECT relationship_id, without_row_id_relationship_id FROM generated_relationship_id_owner " +
            "WHERE owner_id = '$label'"
      )
      assertWithMessage(label)
        .that(storedIds)
        .isEqualTo(queryRows(sql = "SELECT ${leafId + 1}, ${leafId + 2}"))
    }
  }

  @Test
  fun persistingUpdatesTheExistingRowOfAGeneratedNullableRelationshipId() {
    listOf<Triple<String, String, () -> Any>>(
      Triple(
        "relationship",
        "SELECT max(id) FROM generated_nullable_relationship_id"
      ) {
        GeneratedNullableRelationshipId(id = GeneratedNullableLeafId())
          .persist()
          .execute()
      },
      Triple(
        "null-omitting relationship",
        "SELECT max(id) FROM generated_nullable_relationship_id"
      ) {
        GeneratedNullableRelationshipId(id = GeneratedNullableLeafId())
          .persist()
          .ignoreNullValues()
          .execute()
      },
      Triple(
        "owner",
        "SELECT relationship_id FROM generated_nullable_relationship_id_owner"
      ) {
        GeneratedNullableRelationshipIdOwner(
          ownerId = "owner",
          relationshipId = GeneratedNullableRelationshipId(id = GeneratedNullableLeafId())
        )
        .persist()
        .execute()
      }
    )
    .forEach { (label, storedIdSql, persist) ->
      val existingId = insertedRowId(
        result = GeneratedNullableLeafId()
          .insert()
          .execute(),
        modelName = "GeneratedNullableLeafId"
      ) + 1
      withDefaultWriter {
        it.execSQL("INSERT INTO generated_nullable_relationship_id (id) VALUES ($existingId)")
      }

      persist()

      assertWithMessage(label)
        .that(queryRows(sql = storedIdSql))
        .isEqualTo(queryRows(sql = "SELECT $existingId"))
    }
  }
}
