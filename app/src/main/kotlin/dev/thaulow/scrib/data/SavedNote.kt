package dev.thaulow.scrib.data

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.CheckedOutputStream

/**
 * The note as plain text in [dir], and its undo history in a file next to it: a format number, the
 * history (see [UndoHistory.writeTo]) and a checksum of it all.
 *
 * The note is written before the history, so when a crash between the two leaves them different, the
 * note is the newer one.
 */
class SavedNote(
  dir: File,
) {
  private val noteFile = File(dir, "scrib.txt")
  private val historyFile = File(dir, "scrib.undo")
  private val oldJson = OldJsonHistory(dir)

  /** [needsSave] is whether the files must be written again to hold just [history]. */
  class Loaded(
    val history: UndoHistory,
    val needsSave: Boolean,
  )

  /**
   * The saved history at the note, or a new one when it cannot be read. The old JSON goes first: it is
   * only there when v0.3.0 has run since the last save, or when the save replacing it was cut short.
   */
  fun load(): Loaded {
    val note = if (noteFile.exists()) noteFile.readText() else null
    val readable = listOfNotNull(oldJson.read(), readHistory())
    val saved = readable.firstOrNull { note != null && it.current.isSavedAs(note) } ?: readable.firstOrNull()
    val history = saved ?: UndoHistory(listOf(Snapshot(note.orEmpty(), 0, 0)))
    val noteIsNewer = note != null && history.catchUpWith(note)
    return Loaded(history, needsSave = saved == null || noteIsNewer || oldJson.exists())
  }

  /** Throws when it fails, which loses nothing saved before. */
  fun save(history: UndoHistory) {
    noteFile.writeAtomically(history.current.text)
    historyFile.writeAtomically { tmp ->
      val checksum = CRC32()
      DataOutputStream(CheckedOutputStream(tmp.outputStream().buffered(), checksum)).use { out ->
        out.writeInt(FORMAT)
        history.writeTo(out)
        out.writeLong(checksum.value)
      }
    }
    oldJson.delete()
  }

  private fun readHistory(): UndoHistory? =
    runCatching {
      val checksum = CRC32()
      DataInputStream(CheckedInputStream(historyFile.inputStream().buffered(), checksum)).use { input ->
        require(input.readInt() == FORMAT)
        val history = UndoHistory.readFrom(input, maxBytes = historyFile.length())
        val expected = checksum.value
        require(input.readLong() == expected && input.read() == -1)
        history
      }
    }.getOrNull()

  private companion object {
    /** "Scr" and the version. */
    const val FORMAT = 0x53637201
  }
}
