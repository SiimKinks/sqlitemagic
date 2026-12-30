package android.database

/** Replaces the class of the `android.jar` for unit tests, whose exceptions have no message and no cause. */
open class SQLException : RuntimeException {
  constructor() : super()

  constructor(error: String?) : super(error)

  constructor(error: String?, cause: Throwable?) : super(error, cause)
}
