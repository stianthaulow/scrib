package dev.thaulow.scrib.data

import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.encoding.decodeStructure

/**
 * The undo stack, oldest first. Reads as a list of full snapshots, but keeps only what each one
 * changed from the one before, so a long note is not held in memory once per entry.
 *
 * [get] and [iterator] rebuild the text; use [iterator] to go through all of it.
 */
class UndoHistory(
  snapshots: Iterable<Snapshot> = emptyList(),
) : AbstractList<Snapshot>() {
  private val steps = ArrayList<Step>()

  /** Text of the second to last entry, or null when the last one needs no shrinking. */
  private var beforeLast: String? = null

  init {
    snapshots.forEach(::add)
  }

  override val size: Int get() = steps.size

  override fun get(index: Int): Snapshot {
    val step = steps[index]
    if (step.isWhole) return step.toSnapshot(step.inserted)
    var from = index
    while (!steps[from].isWhole) from--
    val text = StringBuilder()
    for (i in from..index) steps[i].applyTo(text)
    return step.toSnapshot(text.toString())
  }

  override fun iterator(): Iterator<Snapshot> =
    iterator {
      val text = StringBuilder()
      for (step in steps) {
        step.applyTo(text)
        yield(step.toSnapshot(text.toString()))
      }
    }

  fun add(snapshot: Snapshot) {
    val lastText = lastOrNull()?.text
    // The last entry stays whole while typing keeps replacing it, and is shrunk once it is final.
    beforeLast?.let { steps[lastIndex] = steps[lastIndex].relativeTo(it) }
    beforeLast = lastText
    steps.add(snapshot.toWholeStep())
  }

  fun replaceLast(snapshot: Snapshot) {
    steps[lastIndex] = snapshot.toWholeStep()
  }

  fun moveCursor(
    index: Int,
    start: Int,
    end: Int,
  ) {
    steps[index] = steps[index].copy(cursorStart = start, cursorEnd = end)
  }

  fun removeAfter(index: Int) {
    if (index >= lastIndex) return
    steps.subList(index + 1, steps.size).clear()
    beforeLast = null
  }

  fun removeOldest() {
    if (size > 1) steps[1] = get(1).toWholeStep()
    steps.removeAt(0)
    if (size < 2) beforeLast = null
  }

  /** Replaces [removed] characters from [start] in the previous text with [inserted]. */
  private data class Step(
    val start: Int,
    val removed: Int,
    val inserted: String,
    val cursorStart: Int,
    val cursorEnd: Int,
  ) {
    val isWhole: Boolean get() = removed == WHOLE

    fun applyTo(text: StringBuilder) {
      if (isWhole) text.setLength(0)
      text.replace(start, if (isWhole) 0 else start + removed, inserted)
    }

    fun toSnapshot(text: String) = Snapshot(text, cursorStart, cursorEnd)

    /** Stays whole when little is shared with [before]; that also shortens the walk in [get]. */
    fun relativeTo(before: String): Step {
      if (!isWhole) return this
      val shortest = minOf(before.length, inserted.length)
      var prefix = 0
      while (prefix < shortest && before[prefix] == inserted[prefix]) prefix++
      var suffix = 0
      while (
        suffix < shortest - prefix &&
        before[before.length - 1 - suffix] == inserted[inserted.length - 1 - suffix]
      ) {
        suffix++
      }
      if (prefix + suffix < inserted.length / 2) return this
      return copy(
        start = prefix,
        removed = before.length - prefix - suffix,
        inserted = inserted.substring(prefix, inserted.length - suffix),
      )
    }
  }

  private companion object {
    const val WHOLE = -1

    fun Snapshot.toWholeStep() = Step(0, WHOLE, text, cursorStart, cursorEnd)
  }
}

/** Same format as a plain list of [Snapshot], read and written one entry at a time. */
internal object UndoHistorySerializer : KSerializer<UndoHistory> {
  private val list = ListSerializer(Snapshot.serializer())

  // Not wrapped under its own name: that pulls serializers for every primitive type into the APK.
  override val descriptor = list.descriptor

  override fun serialize(
    encoder: Encoder,
    value: UndoHistory,
  ) = list.serialize(encoder, value)

  override fun deserialize(decoder: Decoder): UndoHistory =
    decoder.decodeStructure(descriptor) {
      val history = UndoHistory()
      while (true) {
        val index = decodeElementIndex(descriptor)
        if (index == CompositeDecoder.DECODE_DONE) break
        history.add(decodeSerializableElement(descriptor, index, Snapshot.serializer()))
      }
      history
    }
}
