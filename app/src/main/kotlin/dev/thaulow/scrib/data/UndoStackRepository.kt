package dev.thaulow.scrib.data

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.CheckedOutputStream

/**
 * [file] holds a format number, the current index, the entries (see [UndoHistory.writeTo]) and a
 * checksum of it all. Up to v0.3.0 it was JSON, in a file next to it that the first save removes.
 */
class UndoStackRepository(
  private val file: File,
) {
  private val legacyFile = File("${file.path}.json")
  private val legacyFiles = listOf(legacyFile, File("${legacyFile.path}.tmp"))

  fun hasLegacyFiles(): Boolean = legacyFiles.any { it.exists() }

  /**
   * The saved history that ends up at [note], the text in the note file. The JSON goes first: it is
   * only there next to [file] when v0.3.0 has run since, or when the save replacing it was cut short.
   */
  fun load(note: String?): UndoStackDto? {
    val saved = listOfNotNull(readLegacy(), read())
    return saved.firstOrNull { note != null && it.entries[it.index].isSavedAs(note) } ?: saved.firstOrNull()
  }

  fun save(dto: UndoStackDto) {
    file.writeAtomically { tmp ->
      val checksum = CRC32()
      DataOutputStream(CheckedOutputStream(tmp.outputStream().buffered(), checksum)).use { out ->
        out.writeInt(FORMAT)
        out.writeInt(dto.index)
        dto.entries.writeTo(out)
        out.writeLong(checksum.value)
      }
    }
    legacyFiles.forEach { check(it.delete() || !it.exists()) { "Could not delete $it" } }
  }

  private fun read(): UndoStackDto? =
    runCatching {
      val checksum = CRC32()
      DataInputStream(CheckedInputStream(file.inputStream().buffered(), checksum)).use { input ->
        require(input.readInt() == FORMAT)
        val index = input.readInt()
        val entries = UndoHistory.readFrom(input, maxBytes = file.length())
        val expected = checksum.value
        require(input.readLong() == expected && input.read() == -1 && index in entries.indices)
        UndoStackDto(entries, index)
      }
    }.getOrNull()

  @OptIn(ExperimentalSerializationApi::class)
  private fun readLegacy(): UndoStackDto? =
    runCatching {
      val json = Json { ignoreUnknownKeys = true }
      val stack = legacyFile.inputStream().use { json.decodeFromStream(LegacyStack.serializer(), it) }
      UndoStackDto(UndoHistory(stack.entries), stack.index.coerceIn(stack.entries.indices))
    }.getOrNull()

  @Serializable
  private class LegacyStack(
    val entries: List<Snapshot>,
    val index: Int,
  )

  private companion object {
    /** "Scr" and the version. */
    const val FORMAT = 0x53637201
  }
}
