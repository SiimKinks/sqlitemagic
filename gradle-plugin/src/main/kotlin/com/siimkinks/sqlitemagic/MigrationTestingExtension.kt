package com.siimkinks.sqlitemagic

/**
 * Configures local JVM migration tests, enabled by default in Android application, shared and desktop modules.
 * All tested variants of an Android application module use the shared history of one selected release variant.
 */
open class MigrationTestingExtension {
  /**
   * Enables selected-release export and generated JVM test sources/resources. Defaults to true; false opts out.
   * Tests and explicit release publication trigger this work; ordinary application assembly has no such dependencies.
   */
  var enabled = true

  /**
   * Selects the release variant whose compiled schema and shared history the tests validate.
   * Null selects the first registered eligible non-debug variant; an explicit name must match a registered variant.
   * Has no effect in shared and desktop modules, which have a single release history.
   */
  var releaseVariant: String? = null
}
