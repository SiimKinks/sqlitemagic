package com.siimkinks.sqlitemagic.entity

import androidx.annotation.CheckResult
import com.siimkinks.sqlitemagic.ConflictAlgorithm

interface EntityOperationBuilder<R> : ConnectionProvidedOperation<R> {
  /**
   * Configure this operation to use provided conflict algorithm.
   *
   * @param conflictAlgorithm One of [ConflictAlgorithm] CONFLICT_* constant values
   * @return Operation builder
   */
  @CheckResult
  fun conflictAlgorithm(@ConflictAlgorithm conflictAlgorithm: Int): R
}
