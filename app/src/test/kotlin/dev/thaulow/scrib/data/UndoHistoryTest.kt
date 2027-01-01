package dev.thaulow.scrib.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import kotlin.random.Random

class UndoHistoryTest {
  private var now = 0L

  /** The history as it comes back from disk. */
  private fun UndoHistory.reloaded(): UndoHistory {
    val bytes = ByteArrayOutputStream().also { writeTo(DataOutputStream(it)) }.toByteArray()
    return UndoHistory.readFrom(DataInputStream(bytes.inputStream()), bytes.size.toLong())
  }

  private fun snapshot(text: String) = Snapshot(text, text.length, text.length)

  private fun historyOf(vararg texts: String) = UndoHistory(texts.map(::snapshot), clock = { now })

  private fun UndoHistory.type(text: String) = type(snapshot(text))

  private fun UndoHistory.add(text: String) = add(snapshot(text))

  @Test
  fun `rebuilds every kind of edit`() {
    val texts =
      listOf("", "aaaa", "aaaaaa", "aaa", "aaa", "xaaay", "", "one\ntwo", "two\none", "\uD83D\uDE00abc", "\uD83D\uDE01abc")
    assertEquals(texts, historyOf(*texts.toTypedArray()).contents().texts)
  }

  @Test
  fun `the latest text is not copied`() {
    val text = "latest".repeat(10)
    assertSame(text, historyOf("old", text).current.text)
  }

  @Test
  fun `undo and redo stop at the ends`() {
    val history = historyOf("a", "b")
    assertFalse(history.canRedo)
    assertNull(history.redo())
    assertEquals("a", history.undo()?.text)
    assertFalse(history.canUndo)
    assertNull(history.undo())
    assertEquals("a", history.current.text)
    assertEquals("b", history.redo()?.text)
  }

  @Test
  fun `typing is merged until it pauses for two seconds`() {
    val history = historyOf("")
    history.type("a")
    now += 1_999
    history.type("ab")
    now += 1_999
    history.moveCursor(0, 0)
    history.type("abc")
    now += 2_000
    history.type("abcd")
    assertEquals(listOf("", "abc", "abcd"), history.contents().texts)
  }

  @Test
  fun `nothing but typing is merged with typing`() {
    val others =
      mapOf<String, UndoHistory.() -> Unit>(
        "add" to { add("added") },
        "undo and redo" to {
          undo()
          redo()
        },
        "clear" to { clear() },
      )
    for ((name, other) in others) {
      val history = historyOf("")
      history.type("typed")
      history.other()
      val before = history.contents()
      history.type("more")
      assertEquals(name, before.texts + "more", history.contents().texts)
    }
  }

  @Test
  fun `a loaded history does not merge the first typing`() {
    val history = historyOf("").apply { type("a") }.reloaded()
    history.type("ab")
    assertEquals(listOf("", "a", "ab"), history.contents().texts)
  }

  @Test
  fun `an edit drops what could be redone`() {
    val edits = listOf<UndoHistory.() -> Unit>({ type("new") }, { add("new") })
    for (edit in edits) {
      val history = historyOf("a", "b", "c")
      history.undo()
      history.undo()
      history.edit()
      assertFalse(history.canRedo)
      assertEquals(listOf("a", "new"), history.contents().texts)
    }
  }

  @Test
  fun `keeps the 100 newest entries`() {
    val history = historyOf("text 0")
    for (i in 1..150) history.add("text $i")
    assertEquals(Contents((51..150).map { snapshot("text $it") }, 99), history.contents())
  }

  @Test
  fun `catches up with a note by undo, redo or a new step`() {
    fun caughtUp(note: String) = historyOf("a", "b", "c", "d").apply { undo() }.also { assertTrue(it.catchUpWith(note)) }.contents()
    val steps = listOf("a", "b", "c", "d").map(::snapshot)
    assertEquals(Contents(steps, 1), caughtUp("b"))
    assertEquals(Contents(steps, 3), caughtUp("d"))
    assertEquals(listOf("a", "b", "c", "a"), caughtUp("a").texts)
    assertFalse(historyOf("a", "b").catchUpWith("b"))
  }

  @Test
  fun `behaves like a list of full snapshots under random edits`() {
    val random = Random(1)
    repeat(200) {
      var expected = Contents(listOf(Snapshot("", 0, 0)), 0)
      var actual = UndoHistory(expected.steps)
      repeat(60) {
        val (steps, undos) = expected
        val text = steps[undos].text
        val from = random.nextInt(text.length + 1)
        val to = random.nextInt(from, text.length + 1)
        val length = if (random.nextInt(10) == 0) 300 else random.nextInt(6)
        val inserted = String(CharArray(length) { "ab\u00E5\uD83D\uDE00"[random.nextInt(5)] })
        val edited = Snapshot(text.replaceRange(from, to, inserted), from, to)
        when (random.nextInt(12)) {
          in 0..2 -> {
            if (undos > 0) expected = expected.copy(undos = undos - 1)
            actual.undo()
          }

          3 -> {
            if (undos < steps.lastIndex) expected = expected.copy(undos = undos + 1)
            actual.redo()
          }

          4 -> {
            val moved = steps[undos].copy(cursorStart = from, cursorEnd = to)
            expected = expected.copy(steps = steps.take(undos) + moved + steps.drop(undos + 1))
            actual.moveCursor(from, to)
          }

          5 -> {
            if (random.nextInt(5) == 0) {
              expected = Contents(listOf(steps[undos]), 0)
              actual.clear()
            }
          }

          6 -> {
            actual = actual.reloaded()
          }

          else -> {
            expected = Contents(steps.take(undos + 1) + edited, undos + 1)
            // Typed in two goes, which are merged.
            actual.type(Snapshot("$inserted$text", 0, 0))
            actual.type(edited)
          }
        }
        assertEquals(expected, actual.contents())
      }
    }
  }
}
