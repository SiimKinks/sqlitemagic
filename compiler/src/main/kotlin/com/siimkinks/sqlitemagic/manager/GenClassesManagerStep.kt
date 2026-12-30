package com.siimkinks.sqlitemagic.manager

import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.symbol.KSDeclaration
import com.google.devtools.ksp.symbol.KSFile
import com.siimkinks.sqlitemagic.AnnotationNames.DATABASE_ANNOTATION
import com.siimkinks.sqlitemagic.AnnotationNames.DB_VALUE_TO_OBJECT_ANNOTATION
import com.siimkinks.sqlitemagic.AnnotationNames.OBJECT_TO_DB_VALUE_ANNOTATION
import com.siimkinks.sqlitemagic.AnnotationNames.SUBMODULE_DATABASE_ANNOTATION
import com.siimkinks.sqlitemagic.AnnotationNames.TABLE_ANNOTATION
import com.siimkinks.sqlitemagic.AnnotationNames.VIEW_ANNOTATION
import com.siimkinks.sqlitemagic.Environment
import com.siimkinks.sqlitemagic.processing.ProcessingStep
import com.siimkinks.sqlitemagic.processing.ProcessingStepResult
import com.siimkinks.sqlitemagic.processing.ProcessingStepResult.Continue
import com.siimkinks.sqlitemagic.processing.ProcessingStepResult.Failed
import java.io.File
import java.io.IOException

internal class GenClassesManagerStep(
  private val environment: Environment
) : ProcessingStep {
  // Paths are kept because KSP2 invalidates KSFiles after their round.
  private val originatingFilePaths = linkedSetOf<String>()

  override fun process(resolver: Resolver): ProcessingStepResult {
    val originatingFiles = MANAGER_ROOT_ANNOTATIONS
      .asSequence()
      .flatMap(resolver::getSymbolsWithAnnotation)
      .filterIsInstance<KSDeclaration>()
      .mapNotNull(KSDeclaration::containingFile)
      .distinctBy(KSFile::filePath)
      .toList()
    originatingFiles.mapTo(
      destination = originatingFilePaths,
      transform = KSFile::filePath
    )
    val managerSources = environment.incrementalProcessing.managerSources(
      resolver = resolver,
      annotatedFiles = originatingFiles
    )
    if (managerSources.isNotEmpty()) {
      val databaseClassName = environment.getGenClassesManagerClassName()
      // finish() must write every associated manager. Otherwise incremental KSP fails when restoring the
      // never-written manager from its backups.
      environment.codeGenerator.associate(
        sources = managerSources,
        packageName = databaseClassName.packageName,
        fileName = databaseClassName.simpleName
      )
    }
    return Continue
  }

  override fun finish(): ProcessingStepResult {
    val database = environment.generatedDatabaseElement()
    val stagingDirectory = environment
      .options
      .structureOutputDirectory
      ?.let(::File)
    if (!database.shouldGenerate) {
      if (originatingFilePaths.isEmpty()) {
        stagingDirectory?.let(::clearStagedStructure)
        return Continue
      }
      environment.logger.error(
        message = buildString {
          append("SqliteMagic annotations require at least one @Table or @View in the same module ")
          append("(or @Database submodules). Remove the annotations or move them to a module with tables: ")
          append(originatingFilePaths.joinToString())
        }
      )
      return Failed
    }
    return try {
      val orderedTables = CreationOrderedTables.from(database.tables)
      val currentStructure = DatabaseStructure.from(
        orderedTables = orderedTables,
        indexes = database.indices,
        views = database.views
      )
      val structure = configuredStructure(
        environment = environment,
        database = database,
        currentStructure = currentStructure
      ) ?: return Failed
      database
        .foreignKeyWarnings()
        .forEach(environment.logger::warn)
      stagingDirectory?.let { directory ->
        stageStructure(
          directory = directory,
          database = database,
          structure = structure
        )
      }
      environment.incrementalProcessing.writeManager {
        GenClassesManagerWriter(environment.codeGenerator)
          .write(
            database = database,
            orderedTables = orderedTables,
            hasTemporarySchema = structure.hasTemporaryObjects ||
                stagingDirectory == null && database.submodules.isNotEmpty()
          )
      }
      Continue
    } catch (exception: IOException) {
      environment.logger.exception(exception)
      Failed
    }
  }

  private companion object {
    val MANAGER_ROOT_ANNOTATIONS = listOf(
      DATABASE_ANNOTATION,
      SUBMODULE_DATABASE_ANNOTATION,
      TABLE_ANNOTATION,
      VIEW_ANNOTATION,
      OBJECT_TO_DB_VALUE_ANNOTATION,
      DB_VALUE_TO_OBJECT_ANNOTATION
    )
  }
}
