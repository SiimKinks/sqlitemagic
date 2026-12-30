package com.siimkinks.sqlitemagic.shared

import com.siimkinks.sqlitemagic.AuthorTable.Companion.AUTHOR
import com.siimkinks.sqlitemagic.BookTable.Companion.BOOK
import com.siimkinks.sqlitemagic.COUNT
import com.siimkinks.sqlitemagic.SELECT
import com.siimkinks.sqlitemagic.annotation.Column
import com.siimkinks.sqlitemagic.annotation.Embedded
import com.siimkinks.sqlitemagic.annotation.ForeignKey
import com.siimkinks.sqlitemagic.annotation.ForeignKeyAction.CASCADE
import com.siimkinks.sqlitemagic.annotation.FullText
import com.siimkinks.sqlitemagic.annotation.FullTextIndex
import com.siimkinks.sqlitemagic.annotation.FullTextVersion.FTS4
import com.siimkinks.sqlitemagic.annotation.Id
import com.siimkinks.sqlitemagic.annotation.Index
import com.siimkinks.sqlitemagic.annotation.Table
import com.siimkinks.sqlitemagic.annotation.TableOption.TEMPORARY
import com.siimkinks.sqlitemagic.annotation.Unique
import com.siimkinks.sqlitemagic.annotation.View
import com.siimkinks.sqlitemagic.annotation.ViewColumn
import com.siimkinks.sqlitemagic.annotation.ViewQuery
import com.siimkinks.sqlitemagic.annotation.transformer.DbValueToObject
import com.siimkinks.sqlitemagic.annotation.transformer.ObjectToDbValue
import com.siimkinks.sqlitemagic.asScalar
import kotlin.uuid.Uuid

@Table
data class Author(
  @Id val id: Long? = null,
  @Unique val name: String
)

enum class BookStatus {
  DRAFT,
  PUBLISHED
}

@ObjectToDbValue
fun bookStatusToDb(value: BookStatus) = value.name

@DbValueToObject
fun bookStatusFromDb(value: String) = BookStatus.valueOf(value)

@Table
@FullTextIndex(tokenize = "porter unicode61")
data class Book(
  @Id
  val id: Long? = null,
  @FullText
  val title: String,
  @Index
  @ForeignKey(onDelete = CASCADE)
  val author: Author,
  @Column(defaultValue = "'DRAFT'")
  val status: BookStatus = BookStatus.DRAFT
)

@Table
data class BookLog(
  @Id val id: Long? = null,
  val bookId: Long,
  val title: String,
  val score: Double
)

@Table
@FullTextIndex(
  version = FTS4,
  tokenize = "unicode61"
)
data class Memo(
  @Id val id: Long? = null,
  @FullText val text: String
)

@ObjectToDbValue
fun uuidToDb(value: Uuid) = value.toString()

@DbValueToObject
fun uuidFromDb(value: String) = Uuid.parse(value)

@Table
data class Reading(
  @Id val id: Uuid,
  @Embedded(prefix = "from_") val start: Position,
  @Embedded(prefix = "to_") val end: Position?
)

data class Position(
  val page: Int,
  val fraction: Float
)

@Table(options = [TEMPORARY])
data class SessionValue(
  @Id(autoIncrement = false) val id: Long,
  val value: String
)

@View
data class AuthorSummary(
  @ViewColumn("author") val author: Author,
  @ViewColumn("book_count") val bookCount: Long
) {
  companion object {
    @ViewQuery
    val QUERY = SELECT.COLUMNS(
      AUTHOR,
      (
        SELECT
            COLUMN COUNT()
            FROM BOOK
            WHERE (BOOK.AUTHOR IS AUTHOR.ID)
      )
      .asScalar() AS "book_count"
    ) FROM AUTHOR
  }
}
