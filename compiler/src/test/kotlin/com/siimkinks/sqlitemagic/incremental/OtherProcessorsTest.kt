package com.siimkinks.sqlitemagic.incremental

import com.google.common.truth.Truth.assertThat
import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.processing.SymbolProcessorProvider
import com.siimkinks.sqlitemagic.SqliteMagicSymbolProcessorProvider
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.URLClassLoader

internal class OtherProcessorsTest {
  @TempDir
  lateinit var directory: File

  @Test
  fun `finds processors other than SqliteMagic among the registered ones`() {
    val processors = directory.resolve("META-INF/services/${SymbolProcessorProvider::class.qualifiedName}")
    processors.parentFile.mkdirs()
    val classLoader = URLClassLoader(arrayOf(directory.toURI().toURL()), javaClass.classLoader)

    val actual = listOf(
      SqliteMagicSymbolProcessorProvider::class.java,
      OtherProcessorProvider::class.java
    ).map { provider ->
      processors.writeText(provider.name)
      classLoader.hasOtherProcessors()
    }

    assertThat(actual)
      .containsExactly(false, true)
      .inOrder()
  }

  class OtherProcessorProvider : SymbolProcessorProvider {
    override fun create(environment: SymbolProcessorEnvironment): SymbolProcessor =
      error("The lookup must not create processors")
  }
}
