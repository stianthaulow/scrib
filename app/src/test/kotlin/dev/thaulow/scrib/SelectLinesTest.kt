package dev.thaulow.scrib

import androidx.compose.ui.text.TextRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SelectLinesTest {
  private val text = "one\ntwo\nthree"

  /** Cursor at [at], no selection. */
  private fun caret(at: Int) = TextRange(at)

  @Test
  fun `middle line is selected without its line break`() {
    assertEquals(TextRange(4, 7), selectLines(text, caret(5)))
  }

  @Test
  fun `first line is selected`() {
    assertEquals(TextRange(0, 3), selectLines(text, caret(1)))
  }

  @Test
  fun `last line is selected`() {
    assertEquals(TextRange(8, 13), selectLines(text, caret(10)))
  }

  @Test
  fun `text without line breaks is selected whole`() {
    assertEquals(TextRange(0, 8), selectLines("only one", caret(3)))
  }

  @Test
  fun `cursor at the start of a line selects that line`() {
    assertEquals(TextRange(0, 3), selectLines(text, caret(0)))
    assertEquals(TextRange(4, 7), selectLines(text, caret(4)))
  }

  @Test
  fun `cursor at the end of a line selects that line`() {
    assertEquals(TextRange(4, 7), selectLines(text, caret(7)))
    assertEquals(TextRange(8, 13), selectLines(text, caret(13)))
  }

  @Test
  fun `empty line has nothing to select`() {
    assertNull(selectLines("\na", caret(0)))
    assertNull(selectLines("a\n\nb", caret(2)))
    assertNull(selectLines("a\n", caret(2)))
  }

  @Test
  fun `empty text has nothing to select`() {
    assertNull(selectLines("", caret(0)))
  }

  @Test
  fun `selection within a line extends to the whole line`() {
    assertEquals(TextRange(4, 7), selectLines(text, TextRange(5, 6)))
  }

  @Test
  fun `selection spanning lines extends to all of them`() {
    assertEquals(TextRange(0, 7), selectLines(text, TextRange(2, 5)))
  }

  @Test
  fun `reversed selection covers the same lines`() {
    assertEquals(TextRange(0, 7), selectLines(text, TextRange(5, 2)))
  }
}
