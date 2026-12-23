package com.siimkinks.sqlitemagic.fixture.model

import com.siimkinks.sqlitemagic.annotation.Column
import com.siimkinks.sqlitemagic.annotation.Id
import com.siimkinks.sqlitemagic.annotation.Table
import com.siimkinks.sqlitemagic.annotation.TableOption.WITHOUT_ROWID

@Table
data class LeafId(
  @Id val value: String?
)

@Table
data class RelationshipId(
  @Id
  @Column(handleRecursively = false)
  val id: LeafId
)

@Table
data class RelationshipOwner(
  @Id val ownerId: String,
  @Column(handleRecursively = false)
  val relationshipId: RelationshipId,
  val value: String
)

@Table
data class GeneratedLeafId(
  @Id val value: Long
)

@Table
data class GeneratedRelationshipId(
  @Id val id: GeneratedLeafId
)

@Table(options = [WITHOUT_ROWID])
data class GeneratedWithoutRowIdRelationshipId(
  @Id val id: GeneratedLeafId
)

@Table
data class GeneratedRelationshipIdOwner(
  @Id val ownerId: String,
  val relationshipId: GeneratedRelationshipId,
  val withoutRowIdRelationshipId: GeneratedWithoutRowIdRelationshipId
)

@Table
data class GeneratedNullableLeafId(
  @Id val value: Long? = null
)

@Table
data class GeneratedNullableRelationshipId(
  @Id val id: GeneratedNullableLeafId
)

@Table
data class GeneratedNullableRelationshipIdOwner(
  @Id val ownerId: String,
  val relationshipId: GeneratedNullableRelationshipId
)
