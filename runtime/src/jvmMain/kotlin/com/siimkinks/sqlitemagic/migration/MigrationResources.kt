package com.siimkinks.sqlitemagic.migration

import java.io.FileNotFoundException
import java.io.InputStream

/** Source of migration scripts, such as the application's assets. */
fun interface MigrationResources {
  /**
   * Open a migration script.
   *
   * @param resource The script to open
   * @return Stream of the script's UTF-8 text, which the caller closes
   * @throws FileNotFoundException if the script does not exist
   */
  fun open(resource: MigrationResource): InputStream
}
