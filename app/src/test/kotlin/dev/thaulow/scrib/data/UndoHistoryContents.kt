package dev.thaulow.scrib.data

/** Every step in an [UndoHistory], and how many undos it is at from the oldest. */
internal data class Contents(
  val steps: List<Snapshot>,
  val undos: Int,
) {
  val texts: List<String> get() = steps.map { it.text }
}

/** Found by walking with undo and redo, which ends where it started but starts a new merge window. */
internal fun UndoHistory.contents(): Contents {
  var undos = 0
  while (undo() != null) undos++
  val steps = mutableListOf(current)
  while (canRedo) steps += redo()!!
  repeat(steps.lastIndex - undos) { undo() }
  return Contents(steps, undos)
}
