package com.siimkinks.sqlitemagic

import androidx.annotation.CheckResult

@CheckResult
actual fun SqliteMagic.testBuilder() = unitTestBuilder(newTestDirectory())
