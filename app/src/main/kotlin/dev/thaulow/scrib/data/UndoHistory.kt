package dev.thaulow.scrib.data

import java.io.DataInput
import java.io.DataOutput
import java.nio.ByteBuffer
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * The undo stack, oldest first. Reads as a list of full snapshots, but keeps only what each one
 * changed from the one before, compressed when long, so a long note is not held once per entry.
 */
class UndoHistory(
  snapshots: Iterable<Snapshot> = emptyList(),
) : AbstractList<Snapshot>() {
  /** Every entry but the newest, which stays plain because typing keeps replacing it. */
  private val steps = ArrayList<Step>()
  private var newest: Snapshot? = null
  private var textBeforeNewest: String? = null

  init {
    snapshots.forEach(::add)
  }

  override val size: Int get() = steps.size + if (newest == null) 0 else 1

  override fun get(index: Int): Snapshot {
    if (index == steps.size) newest?.let { return it }
    val step = steps[index]
    var from = index
    while (!steps[from].isWhole) from--
    val text = StringBuilder()
    for (i in from..index) steps[i].applyTo(text)
    return Snapshot(text.toString(), step.cursorStart, step.cursorEnd)
  }

  fun add(snapshot: Snapshot) {
    newest?.let {
      steps.add(stepBetween(textBeforeNewest, it))
      textBeforeNewest = it.text
    }
    newest = snapshot
  }

  fun replaceLast(snapshot: Snapshot) {
    newest = snapshot
  }

  fun moveCursor(
    index: Int,
    start: Int,
    end: Int,
  ) {
    if (index == steps.size) {
      newest = newest?.copy(cursorStart = start, cursorEnd = end)
    } else {
      steps[index] = steps[index].copy(cursorStart = start, cursorEnd = end)
    }
  }

  fun removeAfter(index: Int) {
    if (index < lastIndex) makeNewest(index)
  }

  fun removeOldest() {
    if (steps.size > 1) steps[1] = stepBetween(null, get(1))
    if (steps.isEmpty()) newest = null else steps.removeAt(0)
    if (steps.isEmpty()) textBeforeNewest = null
  }

  private fun makeNewest(index: Int) {
    val snapshot = get(index)
    textBeforeNewest = if (index > 0) get(index - 1).text else null
    steps.subList(index, steps.size).clear()
    newest = snapshot
  }

  fun writeTo(out: DataOutput) {
    out.writeInt(size)
    steps.forEach { it.writeTo(out) }
    newest?.let { stepBetween(textBeforeNewest, it).writeTo(out) }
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
      val history = UndoHistory()
      val count = input.readInt()
      require(count > 0)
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
