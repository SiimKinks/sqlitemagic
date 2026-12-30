package com.siimkinks.sqlitemagic.writer

import com.siimkinks.sqlitemagic.GeneratedNames.METHOD_OBJECT_FROM_ROW
import com.siimkinks.sqlitemagic.GeneratedNames.METHOD_OBJECT_FROM_SELECTED_POSITIONS
import com.siimkinks.sqlitemagic.SqlStorageType
import com.siimkinks.sqlitemagic.WriterTypes.GET_LONG_OR_NULL
import com.siimkinks.sqlitemagic.WriterTypes.RELATED_ENTITIES
import com.siimkinks.sqlitemagic.WriterTypes.SQLITE_STATEMENT
import com.siimkinks.sqlitemagic.WriterTypes.THROW_SQL_EXCEPTION
import com.siimkinks.sqlitemagic.element.ParsedType
import com.siimkinks.sqlitemagic.model.ModelConstruction
import com.siimkinks.sqlitemagic.model.ModelConstructionStrategy.MUTABLE_PROPERTIES
import com.siimkinks.sqlitemagic.model.ModelConstructionStrategy.PRIMARY_CONSTRUCTOR
import com.siimkinks.sqlitemagic.model.PropertyAccess
import com.siimkinks.sqlitemagic.model.PropertyMetadata
import com.siimkinks.sqlitemagic.transformer.TransformerElement
import com.siimkinks.sqlitemagic.utils.callCode
import com.siimkinks.sqlitemagic.utils.endControlFlowExpression
import com.siimkinks.sqlitemagic.utils.namedArgument
import com.siimkinks.sqlitemagic.writer.RowReadNode.Embedded
import com.siimkinks.sqlitemagic.writer.RowReadNode.PersistedRelationship
import com.siimkinks.sqlitemagic.writer.RowReadNode.Related
import com.siimkinks.sqlitemagic.writer.RowReadNode.Scalar
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.INT
import com.squareup.kotlinpoet.INT_ARRAY
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.buildCodeBlock

internal data class RowReadTree(
  val type: TypeName,
  val construction: ModelConstruction,
  val nodes: List<RowReadNode>
)

internal data class RowReadProperty(
  override val access: PropertyAccess,
  override val deserializedType: ParsedType,
  override val isNullable: Boolean
) : PropertyMetadata

internal fun PropertyMetadata.toRowReadProperty() = RowReadProperty(
  access = access,
  deserializedType = deserializedType,
  isNullable = isNullable
)

internal sealed interface RowReadNode : PropertyMetadata {
  val source: RowReadProperty

  data class Scalar(
    override val source: RowReadProperty,
    val position: ColumnPosition,
    val storageType: SqlStorageType,
    val transformer: TransformerElement?,
    val isSqlNullable: Boolean,
    val requiresPresentValue: Boolean,
    val isLongKey: Boolean,
    val missingMessage: String,
    val nullMessage: String
  ) : RowReadNode, PropertyMetadata by source {
    val decodesSqlNull get() = isSqlNullable && transformer?.decoderInputNullable == true
  }

  data class Embedded(
    override val source: RowReadProperty,
    val tree: RowReadTree,
    val positions: List<ColumnPosition>
  ) : RowReadNode, PropertyMetadata by source

  data class PersistedRelationship(
    override val source: RowReadProperty,
    val position: ColumnPosition,
    val read: CodeBlock,
    val isSqlNullable: Boolean,
    val nullMessage: String
  ) : RowReadNode, PropertyMetadata by source

  data class Related(
    override val source: RowReadProperty,
    val read: CodeBlock?,
    val keepsInitializer: Boolean = false
  ) : RowReadNode, PropertyMetadata by source
}

internal fun RowReadTree.descendantPositions(): List<ColumnPosition> = nodes.flatMap { node ->
  when (node) {
    is Scalar -> listOf(node.position)
    is Embedded -> node.tree.descendantPositions()
    is PersistedRelationship -> listOf(node.position)
    is Related -> emptyList()
  }
}

internal fun <K> startIndexReader(
  returnType: TypeName,
  readsRelated: Boolean,
  columns: List<K>,
  tree: (Map<K, ColumnPosition>) -> RowReadTree
): FunSpec {
  val positions = ColumnPositions()
  val columnPositions = columns
    .withIndex()
    .associate { (index, column) ->
      column to positions.positional(
        code = when (index) {
          0 -> CodeBlock.of("startIndex")
          else -> CodeBlock.of("startIndex + %L", index)
        },
        nullCheckName = "column${index}IsNull"
      )
    }
  return FunSpec
    .builder(METHOD_OBJECT_FROM_ROW)
    .addParameter(name = "statement", type = SQLITE_STATEMENT)
    .addParameter(name = "startIndex", type = INT)
    .readingRelated(readsRelated)
    .returns(returnType)
    .returnRead(positions = positions) { tree(columnPositions) }
}

/** A negative position in `positions` is a column the query did not select. */
internal fun <K> selectedPositionsReader(
  returnType: TypeName,
  readsRelated: Boolean,
  columns: List<K>,
  mayBeMissing: (K) -> Boolean,
  tree: (Map<K, ColumnPosition>) -> RowReadTree
): FunSpec {
  val positions = ColumnPositions()
  val columnPositions = columns
    .withIndex()
    .associate { (index, column) ->
      column to positions.indexed(
        indexName = "columnIndex$index",
        code = CodeBlock.of("positions[%L]", index),
        mayBeMissing = mayBeMissing(column)
      )
    }
  return FunSpec
    .builder(METHOD_OBJECT_FROM_SELECTED_POSITIONS)
    .addParameter(name = "statement", type = SQLITE_STATEMENT)
    .addParameter(name = "positions", type = INT_ARRAY)
    .readingRelated(readsRelated)
    .returns(returnType)
    .returnRead(positions = positions) { tree(columnPositions) }
}

private fun FunSpec.Builder.readingRelated(readsRelated: Boolean) = apply {
  if (readsRelated) {
    addParameter(name = "related", type = RELATED_ENTITIES)
  }
}

private fun FunSpec.Builder.returnRead(
  positions: ColumnPositions,
  tree: () -> RowReadTree
): FunSpec {
  val result = positions.generate { construct(tree()) }
  positions.addDeclarations(this)
  return this
    .addCode("return %L\n", result)
    .build()
}

private fun construct(tree: RowReadTree) = when (tree.construction.strategy) {
  PRIMARY_CONSTRUCTOR -> {
    // Reverse iteration keeps the first node when duplicate paths overwrite an index entry.
    val nodesByPath = tree.nodes
      .asReversed()
      .associateBy { it.access.path }
    callCode(
      callee = CodeBlock.of("%T", tree.type.copy(nullable = false)),
      arguments = tree.construction.constructorParameters
        .mapNotNull(nodesByPath::get)
        .map { namedArgument(it.access.path.propertyName, "%L", value(it)) }
    )
  }
  MUTABLE_PROPERTIES -> buildCodeBlock {
    beginControlFlow("%T().apply", tree.type.copy(nullable = false))
    tree.nodes
      .mapNotNull(::mutableAssignment)
      .forEach { add("%L\n", it) }
    endControlFlowExpression()
  }
}

private fun mutableAssignment(node: RowReadNode) = when (node) {
  is Scalar -> guardedAssignment(
    node = node,
    guard = when {
      node.isNullable && !node.decodesSqlNull -> node.position.nullCheck()
      // A required mutable value whose column a partial read did not select keeps its initializer.
      node.position.mayBeMissing -> node.position.missingCheck()
      else -> null
    }
  )
  is Embedded -> guardedAssignment(
    node = node,
    guard = when {
      node.isNullable -> absent(node.positions)
      node.positions.allMayBeMissing() -> ColumnCheck.all(node.positions.map(ColumnPosition::missingCheck))
      else -> null
    }
  )
  is PersistedRelationship -> guardedAssignment(
    node = node,
    guard = when {
      node.isNullable -> node.position.nullCheck()
      else -> null
    }
  )
  is Related -> node.read?.let { read ->
    when {
      node.isNullable || node.keepsInitializer -> CodeBlock.of(
        "(%L)?.let { this.%N = it }",
        read,
        node.access.path.propertyName
      )
      else -> CodeBlock.of("this.%N = %L", node.access.path.propertyName, read)
    }
  }
}

private fun guardedAssignment(
  node: RowReadNode,
  guard: ColumnCheck?
): CodeBlock {
  val assignment = CodeBlock.of(
    "this.%N = %L",
    node.access.path.propertyName,
    value(
      node = node,
      guarded = guard != null
    )
  )
  return when (guard) {
    null -> assignment
    else -> CodeBlock.of("if (%L) %L", guard.negation, assignment)
  }
}

private fun value(
  node: RowReadNode,
  guarded: Boolean = false
) = when (node) {
  is Scalar -> scalarValue(
    node = node,
    guarded = guarded
  )
  is Embedded -> embeddedValue(
    node = node,
    guarded = guarded
  )
  is PersistedRelationship -> relationshipValue(
    node = node,
    guarded = guarded
  )
  is Related -> node.read ?: CodeBlock.of("null")
}

private fun scalarValue(
  node: Scalar,
  guarded: Boolean
): CodeBlock {
  val required = !node.isNullable && node.requiresPresentValue
  val readChecksNull = required && !guarded && !node.position.mayBeMissing && !node.position.sharesNullCheck()
  val databaseValue = when {
    readChecksNull -> requiredDatabaseValueGetter(
      storageType = node.storageType,
      index = node.position.code,
      nullMessage = node.nullMessage
    )
    else -> databaseValueGetter(
      storageType = node.storageType,
      index = node.position.code
    )
  }
  val databaseValueOrNull = when {
    node.isLongKey -> CodeBlock.of("statement.%M(%L)", GET_LONG_OR_NULL, node.position.code)
    else -> nullableDatabaseValueGetter(
      storageType = node.storageType,
      index = node.position.code
    )
  }
  val input = when {
    node.decodesSqlNull && !required -> when {
      databaseValueOrNull != null && !node.position.mayBeMissing -> databaseValueOrNull
      else -> CodeBlock.of(
        "if (%L) null else %L",
        node.position.presentNullCheck().condition,
        databaseValue
      )
    }
    else -> databaseValue
  }
  val transformedValue = node.transformer?.deserializedValueGetter(input) ?: databaseValue
  val value = when {
    !node.isNullable && node.transformer?.deserializedType?.typeName?.isNullable == true ->
      node.transformer.requiredDeserializedValue(
        value = transformedValue,
        propertyName = node.access.path.displayName
      )
    else -> transformedValue
  }
  return when {
    node.isNullable && node.decodesSqlNull -> when {
      node.position.mayBeMissing && !guarded -> CodeBlock.of(
        "if (%L) null else %L",
        node.position.missingCheck().condition,
        value
      )
      else -> value
    }
    node.isNullable && !guarded && databaseValueOrNull != null -> {
      val valueOrNull = node.transformer?.nullableDeserializedValueGetter(databaseValueOrNull) ?: databaseValueOrNull
      when {
        node.position.mayBeMissing -> CodeBlock.of(
          "if (%L) null else %L",
          node.position.missingCheck().condition,
          valueOrNull
        )
        else -> valueOrNull
      }
    }
    node.isNullable && !guarded -> CodeBlock.of(
      "if (%L) null else %L",
      node.position.nullCheck().condition,
      value
    )
    required && !readChecksNull -> requiredValue(
      position = node.position,
      value = value,
      missingMessage = node.missingMessage,
      nullMessage = node.nullMessage,
      presenceChecked = guarded
    )
    else -> value
  }
}

private fun embeddedValue(
  node: Embedded,
  guarded: Boolean
): CodeBlock {
  val construction = construct(node.tree)
  return when {
    !node.isNullable || guarded -> construction
    else -> CodeBlock.of("if (%L) null else %L", absent(node.positions).condition, construction)
  }
}

private fun relationshipValue(
  node: PersistedRelationship,
  guarded: Boolean
) = when {
  !node.isNullable && node.isSqlNullable -> CodeBlock.of(
    "if (%L) %M(%S) else %L",
    node.position.presentNullCheck().condition,
    THROW_SQL_EXCEPTION,
    node.nullMessage,
    node.read
  )
  !node.isNullable || guarded -> node.read
  else -> CodeBlock.of("if (%L) null else %L", node.position.nullCheck().condition, node.read)
}

private fun absent(positions: List<ColumnPosition>): ColumnCheck {
  val nullCheck = ColumnCheck.all(positions.map(ColumnPosition::presentNullCheck))
  return when {
    positions.allMayBeMissing() -> ColumnCheck.either(
      first = ColumnCheck.all(positions.map(ColumnPosition::missingCheck)),
      second = nullCheck
    )
    else -> nullCheck
  }
}

private fun List<ColumnPosition>.allMayBeMissing() = isNotEmpty() && all(ColumnPosition::mayBeMissing)

private fun requiredValue(
  position: ColumnPosition,
  value: CodeBlock,
  missingMessage: String,
  nullMessage: String,
  presenceChecked: Boolean
) = when {
  position.mayBeMissing && !presenceChecked -> buildCodeBlock {
    beginControlFlow("if (%L)", position.missingCheck().condition)
    add("%M(%S)\n", THROW_SQL_EXCEPTION, missingMessage)
    nextControlFlow("else if (%L)", position.presentNullCheck().condition)
    add("%M(%S)\n", THROW_SQL_EXCEPTION, nullMessage)
    nextControlFlow("else")
    add("%L\n", value)
    endControlFlowExpression()
  }
  else -> CodeBlock.of(
    "if (%L) %M(%S) else %L",
    position.presentNullCheck().condition,
    THROW_SQL_EXCEPTION,
    nullMessage,
    value
  )
}
