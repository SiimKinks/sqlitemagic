package com.siimkinks.sqlitemagic.internal

/** Failure of a call that needs a connection to a closed database. */
@InternalSqliteMagicApi
class ClosedConnectionException internal constructor() : IllegalStateException("DB connection closed")
