package com.siimkinks.sqlitemagic.sample.ui

internal fun interface OnWrite {
  fun write(
    operation: suspend () -> Unit,
    onSuccess: () -> Unit
  )

  operator fun invoke(
    onSuccess: () -> Unit = {},
    operation: suspend () -> Unit
  ) = write(
    operation = operation,
    onSuccess = onSuccess
  )
}
