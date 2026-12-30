package com.siimkinks.sqlitemagic.coroutines

import com.siimkinks.sqlitemagic.DbConnection
import com.siimkinks.sqlitemagic.internal.LeaseOwner
import com.siimkinks.sqlitemagic.internal.ReactiveAdapterSupport
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ThreadContextElement
import kotlin.coroutines.CoroutineContext

internal actual val installsOwnerOnEveryThread get() = true

internal actual class TransactionElement actual constructor(
  actual val connection: DbConnection,
  actual val owner: LeaseOwner
) : ThreadContextElement<LeaseOwner?>, CoroutineContext.Key<TransactionElement> {
  actual override val key: CoroutineContext.Key<*> get() = this

  override fun updateThreadContext(context: CoroutineContext) = ReactiveAdapterSupport.installLeaseOwner(owner)

  override fun restoreThreadContext(context: CoroutineContext, oldState: LeaseOwner?) =
    ReactiveAdapterSupport.restoreLeaseOwner(
      owner = owner,
      previous = oldState
    )
}

internal actual fun CoroutineDispatcher.installing(
  connection: DbConnection,
  owner: LeaseOwner,
  context: CoroutineContext
) = this

internal actual fun CoroutineDispatcher.runsInPlace(context: CoroutineContext) = !isDispatchNeeded(context)

internal actual fun CoroutineDispatcher.continuing(context: CoroutineContext) = this
