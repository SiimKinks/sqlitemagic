package com.siimkinks.sqlitemagic

import androidx.annotation.CheckResult
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSUserDomainMask

/**
 * Create a new database connection configuration builder that keeps the database files in the application's
 * Application Support directory.
 *
 * @return A new database connection configuration builder
 */
@CheckResult
fun SqliteMagic.builder() = builder(
  directory = NSSearchPathForDirectoriesInDomains(
    directory = NSApplicationSupportDirectory,
    domainMask = NSUserDomainMask,
    expandTilde = true
  ).first() as String
)
