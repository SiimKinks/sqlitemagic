package com.siimkinks.sqlitemagic.manager

import com.google.devtools.ksp.processing.CodeGenerator
import com.siimkinks.sqlitemagic.Const.GENERATION_COMMENT
import com.siimkinks.sqlitemagic.GeneratedNames.CLASS_NAME_SUFFIX_MIGRATION_SCRIPTS
import com.siimkinks.sqlitemagic.GeneratedNames.FIELD_GENERATED_VIEW
import com.siimkinks.sqlitemagic.GeneratedNames.FIELD_TABLE_SCHEMA
import com.siimkinks.sqlitemagic.GeneratedNames.METHOD_APPLY_SCHEMA_PRAGMAS
import com.siimkinks.sqlitemagic.GeneratedNames.METHOD_CLEAR_DATA
import com.siimkinks.sqlitemagic.GeneratedNames.METHOD_CLEAR_TABLES
import com.siimkinks.sqlitemagic.GeneratedNames.METHOD_COLLECT_FOREIGN_KEYS
import com.siimkinks.sqlitemagic.GeneratedNames.METHOD_COLLECT_GENERATED_VIEWS
import com.siimkinks.sqlitemagic.GeneratedNames.METHOD_CREATE_SCHEMA
import com.siimkinks.sqlitemagic.GeneratedNames.METHOD_CREATE_SCHEMA_INDEXES
import com.siimkinks.sqlitemagic.GeneratedNames.METHOD_CREATE_SCHEMA_TABLES
import com.siimkinks.sqlitemagic.GeneratedNames.METHOD_CREATE_TEMPORARY_SCHEMA
import com.siimkinks.sqlitemagic.GeneratedNames.METHOD_GET_NR_OF_TABLES
import com.siimkinks.sqlitemagic.GeneratedNames.METHOD_MIGRATE_VIEWS
import com.siimkinks.sqlitemagic.GeneratedNames.METHOD_MIGRATION_SCRIPT
import com.siimkinks.sqlitemagic.GeneratedNames.PROPERTY_DB_NAME
import com.siimkinks.sqlitemagic.GeneratedNames.PROPERTY_DB_VERSION
import com.siimkinks.sqlitemagic.GeneratedNames.PROPERTY_DEBUG_DB_VERSION
import com.siimkinks.sqlitemagic.GeneratedNames.PROPERTY_IS_DEBUG
import com.siimkinks.sqlitemagic.GeneratedNames.PROPERTY_SUBMODULE_NAMES
import com.siimkinks.sqlitemagic.WriterTypes.EXEC_SQL
import com.siimkinks.sqlitemagic.WriterTypes.FOREIGN_KEY_ACTION
import com.siimkinks.sqlitemagic.WriterTypes.GENERATED_DATABASE
import com.siimkinks.sqlitemagic.WriterTypes.GENERATED_FOREIGN_KEY
import com.siimkinks.sqlitemagic.WriterTypes.GENERATED_SCHEMA
import com.siimkinks.sqlitemagic.WriterTypes.GENERATED_VIEW
import com.siimkinks.sqlitemagic.WriterTypes.OPT_IN_INTERNAL_API
import com.siimkinks.sqlitemagic.WriterTypes.SQLITE_CONNECTION
import com.siimkinks.sqlitemagic.WriterTypes.SQL_UTIL
import com.siimkinks.sqlitemagic.WriterTypes.STRING_ARRAY
import com.siimkinks.sqlitemagic.WriterTypes.STRING_SCATTER_SET
import com.siimkinks.sqlitemagic.annotation.ForeignKeyAction
import com.siimkinks.sqlitemagic.annotation.ForeignKeyAction.NO_ACTION
import com.siimkinks.sqlitemagic.annotation.ForeignKeyAction.RESTRICT
import com.siimkinks.sqlitemagic.foreignkey.ForeignKeyElement
import com.siimkinks.sqlitemagic.fulltext.FullTextIndexElement
import com.siimkinks.sqlitemagic.index.IndexElement
import com.siimkinks.sqlitemagic.internal.SqliteSchema.TEMPORARY
import com.siimkinks.sqlitemagic.model.TableElement
import com.siimkinks.sqlitemagic.utils.callCode
import com.siimkinks.sqlitemagic.utils.namedArgument
import com.siimkinks.sqlitemagic.utils.qualifiedSqlIdentifier
import com.squareup.kotlinpoet.BOOLEAN
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FileSpec
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.INT
import com.squareup.kotlinpoet.LIST
import com.squareup.kotlinpoet.KModifier.CONST
import com.squareup.kotlinpoet.KModifier.OVERRIDE
import com.squareup.kotlinpoet.KModifier.PUBLIC
import com.squareup.kotlinpoet.MUTABLE_LIST
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.STRING
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.buildCodeBlock
import com.squareup.kotlinpoet.joinToCode
import com.squareup.kotlinpoet.ksp.writeTo

internal class GenClassesManagerWriter(
  private val codeGenerator: CodeGenerator
) {
  fun write(
    database: GeneratedDatabaseElement,
    orderedTables: CreationOrderedTables,
    hasTemporarySchema: Boolean
  ) {
    val genClassesManager = with(database) {
      when {
        isSubmodule -> TypeSpec.objectBuilder(className)
        else -> TypeSpec
          .classBuilder(className)
          .addSuperinterface(GENERATED_DATABASE)
      }
        .addSuperinterface(GENERATED_SCHEMA)
        .addModifiers(PUBLIC)
        .addFunction(applySchemaPragmas())
        .addFunction(createSchemaTables(orderedTables))
        .addFunction(collectGeneratedViews())
        .addFunction(
          createSchemaIndexes(
            indexes = orderedTables.sortedIndexes(indices),
            fullTextIndexes = orderedTables.persistent.flatMap(TableElement::fullTextIndexes)
          )
        )
        .addFunction(clearTables())
        .addFunction(collectForeignKeys())
        .apply {
          if (!isSubmodule) {
            addFunction(
              createSchema(
                functionName = METHOD_CREATE_SCHEMA,
                temporary = false
              )
            )
            if (hasTemporarySchema) {
              addFunction(
                createSchema(
                  functionName = METHOD_CREATE_TEMPORARY_SCHEMA,
                  temporary = true
                )
              )
            }
            addFunction(clearData())
            addFunction(sqlUtilDelegation(METHOD_MIGRATE_VIEWS).build())
          }
        }
        .addFunction(getNrOfTables())
        .apply {
          if (hasEmbeddedScripts) addFunction(migrationScript())
        }
        .addTablePositions(database)
        .apply {
          if (!isSubmodule) {
            addProperty(submoduleNames())
            addProperty(dbVersion())
            if (isShared) addProperty(debugDbVersion())
            addProperty(dbName())
            addProperty(debug())
          }
        }
    }
    FileSpec
      .builder(database.className)
      .addFileComment("%L", GENERATION_COMMENT)
      .addAnnotation(OPT_IN_INTERNAL_API)
      .addType(genClassesManager.build())
      .build()
      .writeTo(
        codeGenerator = codeGenerator,
        aggregating = true
      )
  }

  private fun TypeSpec.Builder.addTablePositions(
    database: GeneratedDatabaseElement
  ) = apply {
    if (database.tables.isEmpty()) return@apply
    val positionOwner = when {
      database.isSubmodule -> this
      else -> TypeSpec.companionObjectBuilder()
    }
    database.tables.forEach { table ->
      positionOwner.addProperty(
        PropertySpec
          .builder(name = table.tablePositionPropertyName, type = INT)
          .addModifiers(CONST)
          .initializer("%L", table.declarationOrder)
          .build()
      )
    }
    if (!database.isSubmodule) addType(positionOwner.build())
  }

  private fun GeneratedDatabaseElement.applySchemaPragmas() =
    databaseFunction(METHOD_APPLY_SCHEMA_PRAGMAS)
      .addParameter(CONNECTION_PARAMETER)
      .apply {
        if (tables.any { it.foreignKeys.isNotEmpty() }) {
          addStatement("%L", execSql("PRAGMA foreign_keys = ON"))
        }
        if (tables.any { it.fullTextIndexes.isNotEmpty() }) {
          addStatement("%L", execSql("PRAGMA recursive_triggers = ON"))
        }
        submodules.forEach { addStatement("%T.%N(connection)", it.managerClassName, METHOD_APPLY_SCHEMA_PRAGMAS) }
      }
      .build()

  private fun createSchema(
    functionName: String,
    temporary: Boolean
  ) = sqlUtilDelegation(
    functionName = functionName,
    utilFunctionName = METHOD_CREATE_SCHEMA,
    arguments = listOf(namedArgument("temporary", "%L", temporary))
  ).build()

  private fun clearData() = sqlUtilDelegation(
    functionName = METHOD_CLEAR_DATA,
    arguments = listOf(namedArgument("tableCount", "%N(null)", METHOD_GET_NR_OF_TABLES))
  )
    .returns(STRING_SCATTER_SET)
    .build()

  private fun sqlUtilDelegation(
    functionName: String,
    utilFunctionName: String = functionName,
    arguments: List<CodeBlock> = emptyList()
  ) = FunSpec
    .builder(functionName)
    .addModifiers(OVERRIDE)
    .addParameter(CONNECTION_PARAMETER)
    .addStatement(
      "return %L",
      callCode(
        callee = CodeBlock.of("%T.%N", SQL_UTIL, utilFunctionName),
        arguments = listOf(
          namedArgument("connection", "connection"),
          namedArgument("schema", "this")
        ) + arguments
      )
    )

  private fun GeneratedDatabaseElement.createSchemaTables(
    orderedTables: CreationOrderedTables
  ) = schemaPartFunction(
    name = METHOD_CREATE_SCHEMA_TABLES,
    parameters = listOf(CONNECTION_PARAMETER, TEMPORARY_PARAMETER)
  )
    .addSchemaBranches(
      temporary = orderedTables.temporary.map(::createTable),
      persistent = orderedTables.persistent.map(::createTable)
    )
    .build()

  private fun createTable(table: TableElement) =
    execSql(CodeBlock.of("%T.%N", table.generationNames.adapterClassName, FIELD_TABLE_SCHEMA))

  private fun GeneratedDatabaseElement.collectGeneratedViews() = schemaPartFunction(
    name = METHOD_COLLECT_GENERATED_VIEWS,
    parameters = listOf(ParameterSpec(name = "views", type = MUTABLE_LIST.parameterizedBy(GENERATED_VIEW)))
  )
    .apply {
      views.forEach { addStatement("views.add(%T.%N)", it.generationNames.daoClassName, FIELD_GENERATED_VIEW) }
    }
    .build()

  private fun GeneratedDatabaseElement.createSchemaIndexes(
    indexes: List<IndexElement>,
    fullTextIndexes: List<FullTextIndexElement>
  ) = indexes
    .partition { it.schema == TEMPORARY }
    .let { (temporaryIndexes, persistentIndexes) ->
      schemaPartFunction(
        name = METHOD_CREATE_SCHEMA_INDEXES,
        parameters = listOf(CONNECTION_PARAMETER, TEMPORARY_PARAMETER)
      )
        .addSchemaBranches(
          temporary = temporaryIndexes.map(::createIndex),
          persistent = persistentIndexes.map(::createIndex) + fullTextIndexes
            .flatMap(FullTextIndexElement::createSql)
            .map(::execSql)
        )
        .build()
    }

  private fun createIndex(index: IndexElement) = execSql(index.createSql())

  private fun execSql(sql: String) = execSql(CodeBlock.of("%S", sql))

  private fun execSql(sql: CodeBlock) = CodeBlock.of("connection.%M(%L)", EXEC_SQL, sql)

  private fun GeneratedDatabaseElement.clearTables() = schemaPartFunction(
    name = METHOD_CLEAR_TABLES,
    parameters = listOf(CONNECTION_PARAMETER, ParameterSpec(name = "changedTables", type = STRING_SCATTER_SET))
  )
    .apply {
      val fullTextIndexes = tables.flatMap(TableElement::fullTextIndexes)
      fullTextIndexes
        .flatMap(FullTextIndexElement::dropTriggerSql)
        .forEach { addStatement("%L", execSql(it)) }
      tables
        .clearings()
        .forEach { clearing ->
          clearing.referenceClearings.forEach { addStatement("%L", execSql(it)) }
          clearing.tableNames.forEach { tableName ->
            addStatement("%L", execSql("DELETE FROM ${clearing.schema.qualifiedSqlIdentifier(tableName)}"))
            addStatement("changedTables.add(%S)", tableName)
          }
        }
      fullTextIndexes
        .flatMap(FullTextIndexElement::clearSql)
        .forEach { addStatement("%L", execSql(it)) }
      fullTextIndexes
        .flatMap(FullTextIndexElement::createTriggerSql)
        .forEach { addStatement("%L", execSql(it)) }
    }
    .build()

  private fun GeneratedDatabaseElement.collectForeignKeys() = schemaPartFunction(
    name = METHOD_COLLECT_FOREIGN_KEYS,
    parameters = listOf(
      ParameterSpec(
        name = "foreignKeys",
        type = MUTABLE_LIST.parameterizedBy(GENERATED_FOREIGN_KEY)
      )
    )
  )
    .apply {
      val tablesByType = tables.associateBy(TableElement::typeKey)
      tables
        .flatMap { table ->
          table.foreignKeys
            .filter { it.onDelete.changesRows || it.onUpdate.changesRows }
            .map { foreignKey ->
              foreignKey.generatedForeignKey(
                table = table,
                referencedTable = tablesByType.getValue(foreignKey.referencedTableTypeKey)
              )
            }
        }
        .distinct()
        .forEach { addStatement("foreignKeys.add(%L)", it) }
    }
    .build()

  private fun GeneratedDatabaseElement.getNrOfTables() = databaseFunction(METHOD_GET_NR_OF_TABLES)
    .addParameter(name = "moduleName", type = STRING.copy(nullable = true))
    .returns(INT)
    .apply {
      when {
        submodules.isEmpty() -> addStatement("return %L", tables.size)
        else -> {
          val total = buildCodeBlock {
            add("%L", tables.size)
            submodules.forEach { add(" + %T.%N(null)", it.managerClassName, METHOD_GET_NR_OF_TABLES) }
          }
          beginControlFlow("return when (moduleName)")
          addStatement("null -> %L", total)
          submodules.forEach {
            addStatement(
              "%S -> %T.%N(moduleName)",
              it.moduleName,
              it.managerClassName,
              METHOD_GET_NR_OF_TABLES
            )
          }
          addStatement("else -> %L", tables.size)
          endControlFlow()
        }
      }
    }
    .build()

  private fun GeneratedDatabaseElement.migrationScript() = databaseFunction(METHOD_MIGRATION_SCRIPT)
    .addParameter(name = "name", type = STRING)
    .addParameter(name = "isDebug", type = BOOLEAN)
    .returns(LIST.parameterizedBy(STRING).copy(nullable = true))
    .addStatement(
      "return %T.%N(name, isDebug)",
      embeddedScripts,
      METHOD_MIGRATION_SCRIPT
    )
    .build()

  private val GeneratedDatabaseElement.embeddedScripts
    get() = className.peerClass(className.simpleName + CLASS_NAME_SUFFIX_MIGRATION_SCRIPTS)

  private fun GeneratedDatabaseElement.submoduleNames() = PropertySpec
    .builder(name = PROPERTY_SUBMODULE_NAMES, type = STRING_ARRAY.copy(nullable = true))
    .addModifiers(OVERRIDE)
    .getter(
      FunSpec
        .getterBuilder()
        .apply {
          when {
            submodules.isEmpty() -> addStatement("return null")
            else -> addStatement(
              "return %L",
              callCode(
                callee = CodeBlock.of("arrayOf"),
                arguments = submodules.map { CodeBlock.of("%S", it.moduleName) }
              )
            )
          }
        }
        .build()
    )
    .build()

  private fun GeneratedDatabaseElement.dbVersion() = PropertySpec
    .builder(name = PROPERTY_DB_VERSION, type = INT)
    .addModifiers(OVERRIDE)
    .apply {
      when {
        isDebug -> initializer("%T.%N ?: %L", embeddedScripts, PROPERTY_DEBUG_DB_VERSION, databaseVersion)
        else -> initializer("%L", databaseVersion)
      }
    }
    .build()

  private fun GeneratedDatabaseElement.debugDbVersion() = PropertySpec
    .builder(name = PROPERTY_DEBUG_DB_VERSION, type = INT.copy(nullable = true))
    .addModifiers(OVERRIDE)
    .initializer("%T.%N", embeddedScripts, PROPERTY_DEBUG_DB_VERSION)
    .build()

  private fun GeneratedDatabaseElement.dbName() = PropertySpec
    .builder(name = PROPERTY_DB_NAME, type = STRING.copy(nullable = true))
    .addModifiers(OVERRIDE)
    .initializer("%S", databaseMetadata.dbName)
    .build()

  private fun GeneratedDatabaseElement.debug() = PropertySpec
    .builder(name = PROPERTY_IS_DEBUG, type = BOOLEAN)
    .addModifiers(OVERRIDE)
    .initializer("%L", isDebug)
    .build()

  private fun GeneratedDatabaseElement.databaseFunction(name: String) = FunSpec
    .builder(name)
    .addModifiers(
      when {
        isSubmodule -> PUBLIC
        else -> OVERRIDE
      }
    )

  private fun GeneratedDatabaseElement.schemaPartFunction(
    name: String,
    parameters: List<ParameterSpec>
  ) = FunSpec
    .builder(name)
    .addModifiers(OVERRIDE)
    .addParameters(parameters)
    .apply {
      submodules.forEach { submodule ->
        addCode(
          "%L\n",
          callCode(
            callee = CodeBlock.of("%T.%N", submodule.managerClassName, name),
            arguments = parameters.map { parameter -> namedArgument(parameter.name, "%N", parameter) }
          )
        )
      }
    }
}

private fun ForeignKeyElement.generatedForeignKey(
  table: TableElement,
  referencedTable: TableElement
) = callCode(
  callee = CodeBlock.of("%T", GENERATED_FOREIGN_KEY),
  arguments = listOfNotNull(
    namedArgument("table", "%S", table.tableName),
    namedArgument("columns", "%L", columnNames.arrayCode()),
    namedArgument("referencedTable", "%S", referencedTableName),
    namedArgument("referencedColumns", "%L", referencedColumnNames.arrayCode()),
    onDelete.takeIf(ForeignKeyAction::changesRows)?.let { action ->
      namedArgument("onDelete", "%T.%N", FOREIGN_KEY_ACTION, action.name)
    },
    onUpdate.takeIf(ForeignKeyAction::changesRows)?.let { action ->
      namedArgument("onUpdate", "%T.%N", FOREIGN_KEY_ACTION, action.name)
    },
    CodeBlock
      .of("isKeySetByEntityUpdates = true")
      .takeIf { onUpdate.changesRows && isKeySetByEntityUpdates(referencedTable) }
  )
)

private val ForeignKeyAction.changesRows get() = this != NO_ACTION && this != RESTRICT

private fun List<String>.arrayCode() = CodeBlock.of(
  "arrayOf(%L)",
  map { CodeBlock.of("%S", it) }.joinToCode()
)

private val CONNECTION_PARAMETER = ParameterSpec(name = "connection", type = SQLITE_CONNECTION)
private val TEMPORARY_PARAMETER = ParameterSpec(name = "temporary", type = BOOLEAN)

private fun FunSpec.Builder.addSchemaBranches(
  temporary: List<CodeBlock>,
  persistent: List<CodeBlock>
) = apply {
  when {
    temporary.isEmpty() && persistent.isEmpty() -> Unit
    temporary.isEmpty() -> addBranch(
      condition = "!temporary",
      statements = persistent
    )
    persistent.isEmpty() -> addBranch(
      condition = "temporary",
      statements = temporary
    )
    else -> {
      beginControlFlow("if (temporary)")
      temporary.forEach { addStatement("%L", it) }
      nextControlFlow("else")
      persistent.forEach { addStatement("%L", it) }
      endControlFlow()
    }
  }
}

private fun FunSpec.Builder.addBranch(
  condition: String,
  statements: List<CodeBlock>
) = apply {
  beginControlFlow("if (%L)", condition)
  statements.forEach { addStatement("%L", it) }
  endControlFlow()
}
