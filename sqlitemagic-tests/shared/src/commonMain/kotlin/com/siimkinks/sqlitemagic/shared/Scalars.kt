package com.siimkinks.sqlitemagic.shared

import com.siimkinks.sqlitemagic.annotation.Id
import com.siimkinks.sqlitemagic.annotation.Table

@Table
class Scalars(
  @Id(autoIncrement = false) val id: Long,
  val text: String?,
  val long: Long?,
  val int: Int?,
  val short: Short?,
  val byte: Byte?,
  val boolean: Boolean?,
  val double: Double?,
  val float: Float?,
  val bytes: ByteArray?
) {
  fun values() = listOf(
    id,
    text,
    long,
    int,
    short,
    byte,
    boolean,
    double,
    float,
    bytes?.toList()
  )
}
