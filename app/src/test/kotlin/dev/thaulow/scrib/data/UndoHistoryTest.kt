package dev.thaulow.scrib.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import kotlin.random.Random

class UndoHistoryTest {
  private fun assertMatches(
    expected: List<Snapshot>,
    actual: UndoHistory,
  ) {
    assertEquals(expected.size, actual.size)
    assertEquals(expected, actual.toList())
  }

  /** The history as it comes back from disk. */
  private fun UndoHistory.reloaded(): UndoHistory {
    val bytes = ByteArrayOutputStream().also { writeTo(DataOutputStream(it)) }.toByteArray()
    return UndoHistory.readFrom(DataInputStream(bytes.inputStream()), bytes.size.toLong())
  }

  private fun historyOf(vararg texts: String) = UndoHistory(texts.map { Snapshot(it, 0, 0) })

  @Test
  fun `rebuilds every kind of edit`() {
    val texts =
      listOf("", "aaaa", "aaaaaa", "aaa", "aaa", "xaaay", "", "one\ntwo", "two\none", "\uD83D\uDE00abc", "\uD83D\uDE01abc")
    assertMatches(texts.map { Snapshot(it, 0, 0) }, historyOf(*texts.toTypedArray()))
  }

  @Test
  fun `last entry can be replaced repeatedly before the next one is added`() {
    val history = historyOf("a long first text", "a long first text!")
    history.replaceLast(Snapshot("a long text", 1, 2))
    history.replaceLast(Snapshot("a long text?", 3, 4))
    history.add(Snapshot("a long text?!", 0, 0))
    assertMatches(
      listOf(Snapshot("a long first text", 0, 0), Snapshot("a long text?", 3, 4), Snapshot("a long text?!", 0, 0)),
      history,
    )
  }

  @Test
  fun `the latest text is not copied`() {
    val text = "latest".repeat(10)
    assertSame(text, historyOf("old", text).last().text)
  }

  @Test
  fun `behaves like a list of full snapshots under random edits`() {
    val random = Random(1)
    repeat(200) {
      val expected = mutableListOf(Snapshot("", 0, 0))
      var actual = UndoHistory(expected)
      repeat(60) {
        val index = random.nextInt(expected.size)
        val last = expected.last().text
        val from = random.nextInt(last.length + 1)
        val to = random.nextInt(from, last.length + 1)
        val length = if (random.nextInt(10) == 0) 300 else random.nextInt(6)
        val inserted = String(CharArray(length) { "ab\u00E5\uD83D\uDE00"[random.nextInt(5)] })
        val edited = Snapshot(last.replaceRange(from, to, inserted), from, to)
        when (random.nextInt(9)) {
          0 -> {
            while (expected.lastIndex > index) expected.removeAt(expected.lastIndex)
            actual.removeAfter(index)
          }

          1 -> {
            if (expected.size > 1) {
              expected.removeAt(0)
              actual.removeOldest()
            }
          }

          2 -> {
            expected[index] = expected[index].copy(cursorStart = from, cursorEnd = to)
            actual.moveCursor(index, from, to)
          }

          3 -> {
            expected[expected.lastIndex] = edited
            actual.replaceLast(edited)
          }

          4 -> {
            actual = actual.reloaded()
          }

          else -> {
            expected.add(edited)
            actual.add(edited)
          }
        }
        assertMatches(expected, actual)
      }
    }
  }
}
