package com.siimkinks.sqlitemagic.coroutines

import com.siimkinks.sqlitemagic.DbConnection
import com.siimkinks.sqlitemagic.internal.LeaseOwner
import com.siimkinks.sqlitemagic.internal.ReactiveAdapterSupport
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.native.concurrent.ThreadLocal

internal actual val installsOwnerOnEveryThread get() = false

internal actual class TransactionElement actual constructor(
  actual val connection: DbConnection,
  actual val owner: LeaseOwner
) : CoroutineContext.Element, CoroutineContext.Key<TransactionElement> {
  actual override val key: CoroutineContext.Key<*> get() = this
}

internal actual fun CoroutineDispatcher.installing(
  connection: DbConnection,
  owner: LeaseOwner,
  context: CoroutineContext
): CoroutineDispatcher {
  val current = continuing(context)
  val installed = ReactiveAdapterSupport.installedTransactionOwner(connection)
  return when {
    current is OwnerDispatcher && owner in current.owners && installed === owner -> current
    else -> OwnerDispatcher(
      dispatcher = this,
      owners = context.fold(emptyList<LeaseOwner>()) { owners, element ->
        when (element) {
          is TransactionElement -> owners + element.owner
          else -> owners
        }
      } + owner
    )
  }
}

internal actual fun CoroutineDispatcher.continuing(context: CoroutineContext) =
  (context[ContinuationInterceptor] as? OwnerDispatcher)
    ?.takeIf { it.dispatcher == this }
    ?: this

internal actual fun CoroutineDispatcher.runsInPlace(context: CoroutineContext) = when (this) {
  is OwnerDispatcher -> !dispatcher.isDispatchNeeded(context)
  else -> !isDispatchNeeded(context)
}

@ThreadLocal
private var inPlaceTasks: ArrayDeque<Runnable>? = null

private class OwnerDispatcher(
  val dispatcher: CoroutineDispatcher,
  val owners: List<LeaseOwner>
) : CoroutineDispatcher() {
  override fun isDispatchNeeded(context: CoroutineContext) = true

  override fun dispatch(context: CoroutineContext, block: Runnable) {
    val owned = Runnable {
      runOwned(
        block = block,
        ownerIndex = 0
      )
    }
    when {
      dispatcher.isDispatchNeeded(context) -> dispatcher.dispatch(context, owned)
      else -> runInPlace(owned)
    }
  }

  private fun runOwned(
    block: Runnable,
    ownerIndex: Int
  ) {
    if (ownerIndex == owners.size) {
      block.run()
      return
    }
    val owner = owners[ownerIndex]
    val previous = ReactiveAdapterSupport.installLeaseOwner(owner)
    try {
      runOwned(
        block = block,
        ownerIndex = ownerIndex + 1
      )
    } finally {
      ReactiveAdapterSupport.restoreLeaseOwner(
        owner = owner,
        previous = previous
      )
    }
  }

  private fun runInPlace(task: Runnable) {
    val running = inPlaceTasks
    if (running != null) {
      running += task
      return
    }
    val tasks = ArrayDeque(listOf(task))
    inPlaceTasks = tasks
    try {
      while (tasks.isNotEmpty()) {
        tasks.removeFirst().run()
      }
    } finally {
      inPlaceTasks = null
    }
  }
}
