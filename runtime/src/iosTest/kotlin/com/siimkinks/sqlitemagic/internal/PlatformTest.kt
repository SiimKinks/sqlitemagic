package com.siimkinks.sqlitemagic.internal

import kotlin.test.Test
import kotlin.test.assertEquals

internal class PlatformTest {
  @Test
  fun `a logged message is not read as a format`() =
    PlatformLog.info("SELECT * FROM note WHERE title LIKE '%s%@%n'")

  @Test
  fun `characters outside the basic plane are letters and digits as on the JVM`() {
    val characters = listOf("𝒜", "𠀀", "𝟘", "🙂", "\uD805\uDCBF")

    assertEquals(
      expected = listOf(true, true, true, false, false),
      actual = characters.map {
        isLetterOrDigit(
          high = it[0],
          low = it[1]
        )
      }
    )
  }
}
