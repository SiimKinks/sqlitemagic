package com.siimkinks.sqlitemagic.incremental

import com.google.devtools.ksp.processing.CodeGenerator
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.symbol.KSFile
import com.siimkinks.sqlitemagic.GeneratedNames.PACKAGE_ROOT
import java.io.ByteArrayOutputStream
import java.io.OutputStream

internal class CapturingCodeGenerator(
  private val delegate: CodeGenerator
) : CodeGenerator by delegate {
  private val ownFileNames = hashSetOf<String>()
  private var capturedFiles: MutableList<GeneratedFile>? = null

  override fun createNewFile(
    dependencies: Dependencies,
    packageName: String,
    fileName: String,
    extensionName: String
  ): OutputStream = when (val files = capturedFiles) {
    null -> {
      if (packageName == PACKAGE_ROOT) ownFileNames += "$fileName.$extensionName"
      delegate.createNewFile(
        dependencies = dependencies,
        packageName = packageName,
        fileName = fileName,
        extensionName = extensionName
      )
    }
    else -> CapturedOutput(
      name = fileName,
      files = files
    )
  }

  fun capture(generate: () -> Unit): List<GeneratedFile> {
    val files = mutableListOf<GeneratedFile>()
    capturedFiles = files
    try {
      generate()
    } finally {
      capturedFiles = null
    }
    return files
  }

  fun write(
    file: GeneratedFile,
    dependencies: Dependencies
  ) = createNewFile(
    dependencies = dependencies,
    packageName = PACKAGE_ROOT,
    fileName = file.name,
    extensionName = "kt"
  )
    .bufferedWriter()
    .use { it.write(file.text) }

  fun isOwnOutput(file: KSFile) = file.packageName.asString() == PACKAGE_ROOT && file.fileName in ownFileNames

  private class CapturedOutput(
    private val name: String,
    private val files: MutableList<GeneratedFile>
  ) : ByteArrayOutputStream() {
    private var isClosed = false

    override fun close() {
      if (isClosed) return
      isClosed = true
      files += GeneratedFile(
        name = name,
        text = toString(Charsets.UTF_8)
      )
    }
  }
}
