package com.siimkinks.sqlitemagic.incremental

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest

@Serializable
internal data class GeneratedFile(
  val name: String,
  val text: String
)

@Serializable
internal data class GeneratedUnit(
  val sources: Set<String>,
  val fingerprint: String,
  val files: List<GeneratedFile>,
  val isDetached: Boolean
)

@Serializable
internal data class IncrementalState(
  val externalState: String,
  val sources: Map<String, String>,
  val isReusable: Boolean,
  val transformerDescriptors: Map<String, Boolean>,
  val units: Map<String, GeneratedUnit>,
  val manager: GeneratedFile
)

internal class IncrementalStateStore(directory: File) {
  private val stateFile = File(directory, "state.json")

  fun read(): IncrementalState? = stateFile
    .takeIf(File::isFile)
    ?.readText()
    ?.let(Json::decodeFromString)

  fun write(state: IncrementalState) {
    stateFile.parentFile.mkdirs()
    val pending = File(stateFile.path + ".tmp")
    pending.writeText(Json.encodeToString(state))
    Files.move(pending.toPath(), stateFile.toPath(), REPLACE_EXISTING)
  }

  fun clear() {
    Files.deleteIfExists(stateFile.toPath())
  }
}

internal fun fingerprintOf(parts: Iterable<String>): String {
  val digest = MessageDigest.getInstance("SHA-256")
  parts.forEach { part ->
    val bytes = part.toByteArray()
    digest.update("${bytes.size}:".toByteArray())
    digest.update(bytes)
  }
  return digest
    .digest()
    .toHexString()
}
