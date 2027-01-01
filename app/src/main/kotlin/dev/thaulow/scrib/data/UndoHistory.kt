package dev.thaulow.scrib.data

import java.io.DataInput
import java.io.DataOutput
import java.nio.ByteBuffer
import java.util.zip.Deflater
import java.util.zip.Inflater

private const val MERGE_WINDOW_MS = 2000L
private const val MAX_ENTRIES = 100

/**
 * The undo and redo steps of the note, oldest first, and the one it is at now. Keeps only what each
 * step changed from the one before, compressed when long, so a long note is not held once per step.
 */
class UndoHistory private constructor(
  private val clock: () -> Long,
) {
  /** Every entry but the newest, which stays plain because typing keeps replacing it. */
  private val steps = ArrayList<Step>()
  private lateinit var newest: Snapshot
  private var textBeforeNewest: String? = null
  private var position = 0

  /** When the current step was last typed in; null when the next edit must not be merged into it. */
  private var lastTypedAt: Long? = null

  /** At the newest of [snapshots] unless told otherwise. */
  constructor(
    snapshots: List<Snapshot>,
    position: Int = snapshots.lastIndex,
    clock: () -> Long = System::currentTimeMillis,
  ) : this(clock) {
    require(position in snapshots.indices)
    newest = snapshots.first()
    snapshots.drop(1).forEach(::append)
    this.position = position
  }

  val current: Snapshot get() = get(position)
  val canUndo: Boolean get() = position > 0
  val canRedo: Boolean get() = position < steps.size

  /** Adds [snapshot] as a step of its own, in place of everything that could be redone. */
  fun add(snapshot: Snapshot) {
    if (canRedo) makeNewest(position)
    append(snapshot)
    while (steps.size >= MAX_ENTRIES) removeOldest()
    position = steps.size
    lastTypedAt = null
  }

  /** Like [add], but typing that follows closely on other typing stays in the same step. */
  fun type(snapshot: Snapshot) {
    val now = clock()
    val last = lastTypedAt
    if (last != null && now - last < MERGE_WINDOW_MS) newest = snapshot else add(snapshot)
    lastTypedAt = now
  }

  /** Changes the cursor of the current step. */
  fun moveCursor(
    start: Int,
    end: Int,
  ) {
    if (canRedo) {
      steps[position] = steps[position].copy(cursorStart = start, cursorEnd = end)
    } else {
      newest = newest.copy(cursorStart = start, cursorEnd = end)
    }
  }

  /** The step it moved to, or null when there is nothing to undo. */
  fun undo(): Snapshot? = if (canUndo) moveTo(position - 1) else null

  /** The step it moved to, or null when there is nothing to redo. */
  fun redo(): Snapshot? = if (canRedo) moveTo(position + 1) else null

  private fun moveTo(index: Int): Snapshot {
    position = index
    lastTypedAt = null
    return current
  }

  /** Drops every step but the current one. */
  fun clear() {
    newest = current
    steps.clear()
    textBeforeNewest = null
    position = 0
    lastTypedAt = null
  }

  /**
   * Makes [note] the current text, and returns whether it was not already: by an undo or a redo when
   * that leads to it, or else as a new step.
   */
  fun catchUpWith(note: String): Boolean {
    if (current.isSavedAs(note)) return false
    val neighbour = listOf(position - 1, position + 1).firstOrNull { it in 0..steps.size && get(it).isSavedAs(note) }
    if (neighbour != null) moveTo(neighbour) else add(current.copy(text = note))
    return true
  }

  private fun get(index: Int): Snapshot {
    if (index == steps.size) return newest
    val step = steps[index]
    var from = index
    while (!steps[from].isWhole) from--
    val text = StringBuilder()
    for (i in from..index) steps[i].applyTo(text)
    return Snapshot(text.toString(), step.cursorStart, step.cursorEnd)
  }

  private fun append(snapshot: Snapshot) {
    steps.add(stepBetween(textBeforeNewest, newest))
    textBeforeNewest = newest.text
    newest = snapshot
  }

  private fun removeOldest() {
    steps[1] = stepBetween(null, get(1))
    steps.removeAt(0)
  }

  private fun makeNewest(index: Int) {
    val snapshot = get(index)
    textBeforeNewest = if (index > 0) get(index - 1).text else null
    steps.subList(index, steps.size).clear()
    newest = snapshot
  }

  fun writeTo(out: DataOutput) {
    out.writeInt(position)
    out.writeInt(steps.size + 1)
    steps.forEach { it.writeTo(out) }
    stepBetween(textBeforeNewest, newest).writeTo(out)
  }

  /**
   * Replaces [removed] characters from [start] in the previous text with [length] new ones.
   * [data] holds those as UTF-16, which keeps half a surrogate pair intact, and is deflated when
   * it is shorter than that.
   */
  private data class Step(
    val start: Int,
    val removed: Int,
    val cursorStart: Int,
    val cursorEnd: Int,
    val length: Int,
    val data: ByteArray,
  ) {
    val isWhole: Boolean get() = removed == WHOLE

    fun applyTo(text: StringBuilder) {
      if (isWhole) text.setLength(0)
      text.replace(start, if (isWhole) 0 else start + removed, unpack(data, length))
    }

    fun writeTo(out: DataOutput) {
      out.writeInt(start)
      out.writeInt(removed)
      out.writeInt(cursorStart)
      out.writeInt(cursorEnd)
      out.writeInt(length)
      out.writeInt(data.size)
      out.write(data)
    }
  }

  companion object {
    private const val WHOLE = -1
    private const val MIN_DEFLATE_BYTES = 256
    private const val MAX_DEFLATE_RATIO = 1032L

    /** Reads what [writeTo] wrote; throws when it does not add up. [maxBytes] is the size of the file. */
    fun readFrom(
      input: DataInput,
      maxBytes: Long,
    ): UndoHistory {
      val history = UndoHistory(System::currentTimeMillis)
      history.position = input.readInt()
      val count = input.readInt()
      require(history.position in 0 until count)
      var textLength = 0L
      repeat(count) { i ->
        val start = input.readInt()
        val removed = input.readInt()
        val cursorStart = input.readInt()
        val cursorEnd = input.readInt()
        val length = input.readInt()
        val dataSize = input.readInt()
        if (removed == WHOLE) {
          require(start == 0)
          textLength = 0
        } else {
          require(i > 0 && start >= 0 && removed >= 0 && start + removed.toLong() <= textLength)
          textLength -= removed
        }
        // Checked before anything of that size is allocated.
        require(dataSize in 0..minOf(maxBytes, length * 2L) && length * 2L <= dataSize * MAX_DEFLATE_RATIO)
        textLength += length
        val data = ByteArray(dataSize).also(input::readFully)
        history.steps.add(Step(start, removed, cursorStart, cursorEnd, length, data))
      }
      history.makeNewest(count - 1)
      return history
    }

    /** Whole when little is shared with [before]; that also shortens the walk in [get]. */
    private fun stepBetween(
      before: String?,
      snapshot: Snapshot,
    ): Step {
      val text = snapshot.text
      val shortest = minOf(before?.length ?: 0, text.length)
      var prefix = 0
      while (prefix < shortest && before!![prefix] == text[prefix]) prefix++
      var suffix = 0
      while (suffix < shortest - prefix && before!![before.length - 1 - suffix] == text[text.length - 1 - suffix]) suffix++
      if (before == null || prefix + suffix < text.length / 2) {
        return Step(0, WHOLE, snapshot.cursorStart, snapshot.cursorEnd, text.length, pack(text))
      }
      val inserted = text.substring(prefix, text.length - suffix)
      val removed = before.length - prefix - suffix
      return Step(prefix, removed, snapshot.cursorStart, snapshot.cursorEnd, inserted.length, pack(inserted))
    }

    private fun pack(text: String): ByteArray {
      val raw = ByteArray(text.length * 2)
      ByteBuffer.wrap(raw).asCharBuffer().put(text)
      if (raw.size < MIN_DEFLATE_BYTES) return raw
      val deflater = Deflater(Deflater.BEST_SPEED)
      try {
        deflater.setInput(raw)
        deflater.finish()
        val deflated = ByteArray(raw.size - 1)
        val size = deflater.deflate(deflated)
        return if (deflater.finished()) deflated.copyOf(size) else raw
      } finally {
        deflater.end()
      }
    }

    private fun unpack(
      data: ByteArray,
      length: Int,
    ): String {
      if (data.size == length * 2) return ByteBuffer.wrap(data).asCharBuffer().toString()
      val raw = ByteArray(length * 2)
      val inflater = Inflater()
      try {
        inflater.setInput(data)
        check(inflater.inflate(raw) == raw.size)
      } finally {
        inflater.end()
      }
      return ByteBuffer.wrap(raw).asCharBuffer().toString()
    }
  }
}
