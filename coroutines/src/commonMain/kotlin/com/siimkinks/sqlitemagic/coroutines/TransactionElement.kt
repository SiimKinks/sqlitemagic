package com.siimkinks.sqlitemagic.coroutines

import com.siimkinks.sqlitemagic.DbConnection
import com.siimkinks.sqlitemagic.internal.LeaseOwner
import kotlinx.coroutines.CoroutineDispatcher
import kotlin.coroutines.CoroutineContext

internal expect val installsOwnerOnEveryThread: Boolean

internal expect class TransactionElement(
  connection: DbConnection,
  owner: LeaseOwner
) : CoroutineContext.Element {
  val connection: DbConnection
  val owner: LeaseOwner

  override val key: CoroutineContext.Key<*>
}

internal expect fun CoroutineDispatcher.installing(
  connection: DbConnection,
  owner: LeaseOwner,
  context: CoroutineContext
): CoroutineDispatcher

internal expect fun CoroutineDispatcher.runsInPlace(context: CoroutineContext): Boolean

internal expect fun CoroutineDispatcher.continuing(context: CoroutineContext): CoroutineDispatcher
