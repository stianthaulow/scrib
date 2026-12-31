package dev.thaulow.scrib.data

import kotlinx.serialization.Serializable

@Serializable // only to read the old JSON history
data class Snapshot(
  val text: String,
  val cursorStart: Int,
  val cursorEnd: Int,
) {
  /** Whether [note] is what saving this text gives; half a surrogate pair is saved as '?'. */
  fun isSavedAs(note: String): Boolean = text == note || text.toByteArray().decodeToString() == note
}

data class UndoStackDto(
  val entries: UndoHistory,
  val index: Int,
)
