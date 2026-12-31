package com.siimkinks.sqlitemagic

import com.siimkinks.sqlitemagic.GeneratedNames.PACKAGE_INTERNAL
import com.siimkinks.sqlitemagic.annotation.ForeignKeyAction
import com.siimkinks.sqlitemagic.entity.EntityBulkDeleteBuilder
import com.siimkinks.sqlitemagic.entity.EntityBulkDeleteByColumnBuilder
import com.siimkinks.sqlitemagic.entity.EntityBulkInsertBuilder
import com.siimkinks.sqlitemagic.entity.EntityBulkPersistBuilder
import com.siimkinks.sqlitemagic.entity.EntityBulkPersistByColumnBuilder
import com.siimkinks.sqlitemagic.entity.EntityBulkUpdateBuilder
import com.siimkinks.sqlitemagic.entity.EntityBulkUpdateByColumnBuilder
import com.siimkinks.sqlitemagic.entity.EntityDeleteBuilder
import com.siimkinks.sqlitemagic.entity.EntityDeleteByColumnBuilder
import com.siimkinks.sqlitemagic.entity.EntityDeleteTableBuilder
import com.siimkinks.sqlitemagic.entity.EntityInsertBuilder
import com.siimkinks.sqlitemagic.entity.EntityPersistBuilder
import com.siimkinks.sqlitemagic.entity.EntityPersistByColumnBuilder
import com.siimkinks.sqlitemagic.entity.EntityReplaceAllBuilder
import com.siimkinks.sqlitemagic.entity.EntityReplaceAllByColumnBuilder
import com.siimkinks.sqlitemagic.entity.EntityUpdateBuilder
import com.siimkinks.sqlitemagic.entity.EntityUpdateByColumnBuilder
import com.siimkinks.sqlitemagic.exception.OperationFailedException
import com.siimkinks.sqlitemagic.internal.BulkDeleteBuilder
import com.siimkinks.sqlitemagic.internal.BulkDeleteByColumnBuilder
import com.siimkinks.sqlitemagic.internal.BulkInsertBuilder
import com.siimkinks.sqlitemagic.internal.BulkPersistBuilder
import com.siimkinks.sqlitemagic.internal.BulkPersistByColumnBuilder
import com.siimkinks.sqlitemagic.internal.BulkUpdateBuilder
import com.siimkinks.sqlitemagic.internal.BulkUpdateByColumnBuilder
import com.siimkinks.sqlitemagic.internal.DeleteBuilder
import com.siimkinks.sqlitemagic.internal.DeleteByColumnBuilder
import com.siimkinks.sqlitemagic.internal.DeleteTableBuilder
import com.siimkinks.sqlitemagic.internal.EntityAdapter
import com.siimkinks.sqlitemagic.internal.EntityDefaultIdentityAdapter
import com.siimkinks.sqlitemagic.internal.EntityGeneratedIdAdapter
import com.siimkinks.sqlitemagic.internal.EntityIdentityAdapter
import com.siimkinks.sqlitemagic.internal.EntityIdentityStatementBinder
import com.siimkinks.sqlitemagic.internal.EntityProperty
import com.siimkinks.sqlitemagic.internal.EntityRecursiveAdapter
import com.siimkinks.sqlitemagic.internal.EntityRelationshipOperations
import com.siimkinks.sqlitemagic.internal.EntityStatementBinder
import com.siimkinks.sqlitemagic.internal.GeneratedForeignKey
import com.siimkinks.sqlitemagic.internal.GeneratedSchema
import com.siimkinks.sqlitemagic.internal.GeneratedView
import com.siimkinks.sqlitemagic.internal.InsertBuilder
import com.siimkinks.sqlitemagic.internal.MutableScatterMap
import com.siimkinks.sqlitemagic.internal.MutableScatterSet
import com.siimkinks.sqlitemagic.internal.PersistBuilder
import com.siimkinks.sqlitemagic.internal.PersistByColumnBuilder
import com.siimkinks.sqlitemagic.internal.RelatedEntities
import com.siimkinks.sqlitemagic.internal.RelationshipRead
import com.siimkinks.sqlitemagic.internal.ReplaceAllBuilder
import com.siimkinks.sqlitemagic.internal.ReplaceAllByColumnBuilder
import com.siimkinks.sqlitemagic.internal.SqlStorage
import com.siimkinks.sqlitemagic.internal.SqlUtil
import com.siimkinks.sqlitemagic.internal.TableRelationship
import com.siimkinks.sqlitemagic.internal.UpdateBuilder
import com.siimkinks.sqlitemagic.internal.UpdateByColumnBuilder
import com.siimkinks.sqlitemagic.internal.ViewBlock
import com.squareup.kotlinpoet.ANY
import com.squareup.kotlinpoet.ARRAY
import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.AnnotationSpec.UseSiteTarget.FILE
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.LONG
import com.squareup.kotlinpoet.MAP
import com.squareup.kotlinpoet.MemberName
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.STRING
import com.squareup.kotlinpoet.asClassName

internal object WriterTypes {
  val GENERATED_DATABASE = GeneratedDatabase::class.asClassName()
  val GENERATED_SCHEMA = GeneratedSchema::class.asClassName()
  val TABLE = Table::class.asClassName()
  val TABLE_RELATIONSHIP = TableRelationship::class.asClassName()
  val RELATIONSHIP_READ = RelationshipRead::class.asClassName()
  val RELATED_ENTITIES = RelatedEntities::class.asClassName()
  val COLUMN = Column::class.asClassName()
  val FTS4_COLUMN = Fts4Column::class.asClassName()
  val FTS4_TABLE = Fts4Table::class.asClassName()
  val FTS5_COLUMN = Fts5Column::class.asClassName()
  val FTS5_TABLE = Fts5Table::class.asClassName()
  val ENCODED_SQL_EXPRESSION = EncodedSqlExpression::class.asClassName()
  val ENCODING_TYPE = EncodingType::class.asClassName()
  val SQL_TYPE = SqlType::class.asClassName()
  val SQL_STORAGE = SqlStorage::class.asClassName()
  val REQUIRED = Required::class.asClassName()
  val SQL_NULLABLE = SqlNullable::class.asClassName()

  fun nullnessType(nullable: Boolean) = when {
    nullable -> SQL_NULLABLE
    else -> REQUIRED
  }

  val UNIQUE_COLUMN = UniqueColumn::class.asClassName()
  val UNIQUE = Unique::class.asClassName()
  val SQL_UTIL = SqlUtil::class.asClassName()
  val GENERATED_VIEW = GeneratedView::class.asClassName()
  val GENERATED_FOREIGN_KEY = GeneratedForeignKey::class.asClassName()
  val FOREIGN_KEY_ACTION = ForeignKeyAction::class.asClassName()
  val VIEW_BLOCK = ViewBlock::class.asClassName()
  val ENTITY_PROPERTY = EntityProperty::class.asClassName()

  val ENTITY_INSERT_BUILDER = EntityInsertBuilder::class.asClassName()
  val ENTITY_UPDATE_BUILDER = EntityUpdateBuilder::class.asClassName()
  val ENTITY_UPDATE_BY_COLUMN_BUILDER = EntityUpdateByColumnBuilder::class.asClassName()
  val ENTITY_PERSIST_BUILDER = EntityPersistBuilder::class.asClassName()
  val ENTITY_PERSIST_BY_COLUMN_BUILDER = EntityPersistByColumnBuilder::class.asClassName()
  val ENTITY_DELETE_BUILDER = EntityDeleteBuilder::class.asClassName()
  val ENTITY_DELETE_BY_COLUMN_BUILDER = EntityDeleteByColumnBuilder::class.asClassName()
  val ENTITY_DELETE_TABLE_BUILDER = EntityDeleteTableBuilder::class.asClassName()
  val ENTITY_BULK_INSERT_BUILDER = EntityBulkInsertBuilder::class.asClassName()
  val ENTITY_BULK_UPDATE_BUILDER = EntityBulkUpdateBuilder::class.asClassName()
  val ENTITY_BULK_UPDATE_BY_COLUMN_BUILDER = EntityBulkUpdateByColumnBuilder::class.asClassName()
  val ENTITY_BULK_PERSIST_BUILDER = EntityBulkPersistBuilder::class.asClassName()
  val ENTITY_BULK_PERSIST_BY_COLUMN_BUILDER = EntityBulkPersistByColumnBuilder::class.asClassName()
  val ENTITY_REPLACE_ALL_BUILDER = EntityReplaceAllBuilder::class.asClassName()
  val ENTITY_REPLACE_ALL_BY_COLUMN_BUILDER = EntityReplaceAllByColumnBuilder::class.asClassName()
  val ENTITY_BULK_DELETE_BUILDER = EntityBulkDeleteBuilder::class.asClassName()
  val ENTITY_BULK_DELETE_BY_COLUMN_BUILDER = EntityBulkDeleteByColumnBuilder::class.asClassName()
  val INSERT_BUILDER = InsertBuilder::class.asClassName()
  val BULK_INSERT_BUILDER = BulkInsertBuilder::class.asClassName()
  val UPDATE_BUILDER = UpdateBuilder::class.asClassName()
  val UPDATE_BY_COLUMN_BUILDER = UpdateByColumnBuilder::class.asClassName()
  val BULK_UPDATE_BUILDER = BulkUpdateBuilder::class.asClassName()
  val BULK_UPDATE_BY_COLUMN_BUILDER = BulkUpdateByColumnBuilder::class.asClassName()
  val PERSIST_BUILDER = PersistBuilder::class.asClassName()
  val PERSIST_BY_COLUMN_BUILDER = PersistByColumnBuilder::class.asClassName()
  val BULK_PERSIST_BUILDER = BulkPersistBuilder::class.asClassName()
  val BULK_PERSIST_BY_COLUMN_BUILDER = BulkPersistByColumnBuilder::class.asClassName()
  val REPLACE_ALL_BUILDER = ReplaceAllBuilder::class.asClassName()
  val REPLACE_ALL_BY_COLUMN_BUILDER = ReplaceAllByColumnBuilder::class.asClassName()
  val DELETE_BUILDER = DeleteBuilder::class.asClassName()
  val DELETE_BY_COLUMN_BUILDER = DeleteByColumnBuilder::class.asClassName()
  val BULK_DELETE_BUILDER = BulkDeleteBuilder::class.asClassName()
  val BULK_DELETE_BY_COLUMN_BUILDER = BulkDeleteByColumnBuilder::class.asClassName()
  val DELETE_TABLE_BUILDER = DeleteTableBuilder::class.asClassName()
  val ENTITY_ADAPTER = EntityAdapter::class.asClassName()
  val ENTITY_IDENTITY_ADAPTER = EntityIdentityAdapter::class.asClassName()
  val ENTITY_DEFAULT_IDENTITY_ADAPTER = EntityDefaultIdentityAdapter::class.asClassName()
  val ENTITY_GENERATED_ID_ADAPTER = EntityGeneratedIdAdapter::class.asClassName()
  val ENTITY_STATEMENT_BINDER = EntityStatementBinder::class.asClassName()
  val ENTITY_IDENTITY_STATEMENT_BINDER = EntityIdentityStatementBinder::class.asClassName()
  val ENTITY_RECURSIVE_ADAPTER = EntityRecursiveAdapter::class.asClassName()
  val ENTITY_RELATIONSHIP_OPERATIONS = EntityRelationshipOperations::class.asClassName()
  val OPERATION_FAILED_EXCEPTION = OperationFailedException::class.asClassName()

  val BIND_VALUES_MAP = MutableScatterMap::class
    .asClassName()
    .parameterizedBy(STRING, ANY)
  val GENERATED_RELATIONSHIP_IDS = MAP.parameterizedBy(STRING, LONG)
  val STRING_ARRAY = ARRAY.parameterizedBy(STRING)
  val STRING_SCATTER_SET = MutableScatterSet::class
    .asClassName()
    .parameterizedBy(STRING)

  val SQLITE_STATEMENT = ClassName("androidx.sqlite", "SQLiteStatement")
  val SQLITE_CONNECTION = ClassName("androidx.sqlite", "SQLiteConnection")
  val EXEC_SQL = MemberName("androidx.sqlite", "execSQL", isExtension = true)

  val THROW_SQL_EXCEPTION = MemberName(PACKAGE_INTERNAL, "throwSqlException")
  val CHECK_NOT_NULL = MemberName("kotlin", "checkNotNull")
  val BIND_BLOB_OR_NULL = MemberName(PACKAGE_INTERNAL, "bindBlobOrNull", isExtension = true)
  val BIND_BOOLEAN_OR_NULL = MemberName(PACKAGE_INTERNAL, "bindBooleanOrNull", isExtension = true)
  val BIND_INTEGER_OR_NULL = MemberName(PACKAGE_INTERNAL, "bindIntegerOrNull", isExtension = true)
  val BIND_REAL_OR_NULL = MemberName(PACKAGE_INTERNAL, "bindRealOrNull", isExtension = true)
  val BIND_TEXT_OR_NULL = MemberName(PACKAGE_INTERNAL, "bindTextOrNull", isExtension = true)
  val PUT_NOT_NULL = MemberName(PACKAGE_INTERNAL, "putNotNull", isExtension = true)
  val NULLABLE_READ_TYPE = MemberName(PACKAGE_INTERNAL, "nullableReadType")
  val GET_TEXT_OR_NULL = MemberName(PACKAGE_INTERNAL, "getTextOrNull", isExtension = true)
  val GET_BLOB_OR_NULL = MemberName(PACKAGE_INTERNAL, "getBlobOrNull", isExtension = true)
  val GET_LONG_OR_NULL = MemberName(PACKAGE_INTERNAL, "getLongOrNull", isExtension = true)
  val GET_REQUIRED_LONG = MemberName(PACKAGE_INTERNAL, "getRequiredLong", isExtension = true)
  val GET_REQUIRED_DOUBLE = MemberName(PACKAGE_INTERNAL, "getRequiredDouble", isExtension = true)
  val GET_REQUIRED_TEXT = MemberName(PACKAGE_INTERNAL, "getRequiredText", isExtension = true)
  val GET_REQUIRED_BLOB = MemberName(PACKAGE_INTERNAL, "getRequiredBlob", isExtension = true)
  val NULL_BYPASS_PARAMETER_ENCODING = MemberName(PACKAGE_INTERNAL, "nullBypassParameterEncoding")
  val PARAMETER_ENCODING_FACTORY = MemberName(PACKAGE_INTERNAL, "parameterEncoding")
  val REQUIRED_READ_TYPE = MemberName(PACKAGE_INTERNAL, "requiredReadType")

  val OPT_IN_INTERNAL_API = AnnotationSpec
    .builder(ClassName("kotlin", "OptIn"))
    .useSiteTarget(FILE)
    .addMember("%T::class", ClassName(PACKAGE_INTERNAL, "InternalSqliteMagicApi"))
    .build()
}
