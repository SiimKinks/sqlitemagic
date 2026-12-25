package com.siimkinks.sqlitemagic.internal

/**
 * Connection that keeps one state of the database for the reads of several statements without `BEGIN` and `COMMIT`.
 */
interface SnapshotReads {
  /**
   * Keep the state of the database that the next read sees until [endSnapshot]. Called only on a connection that does
   * not write. Snapshots nest: the outermost one decides the state.
   */
  fun beginSnapshot()

  /**
   * End the snapshot of the last [beginSnapshot].
   */
  fun endSnapshot()
}
