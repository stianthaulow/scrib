package dev.thaulow.scrib

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectionOrAllTest {
  @Test
  fun `no selection gives the whole note`() {
    assertEquals("hello world", TextFieldValue("hello world", TextRange(5)).selectionOrAll())
  }

  @Test
  fun `selection gives only the selected text`() {
    assertEquals("world", TextFieldValue("hello world", TextRange(6, 11)).selectionOrAll())
  }

  @Test
  fun `selection dragged backwards gives the same text`() {
    assertEquals("world", TextFieldValue("hello world", TextRange(11, 6)).selectionOrAll())
  }

  @Test
  fun `text is not trimmed or cleaned`() {
    val text = "  \"quoted\" https://example.com\n"
    assertEquals(text, TextFieldValue(text).selectionOrAll())
  }
}

class ShareShortcutTest {
  private fun matches(
    key: Key = Key.S,
    ctrl: Boolean = true,
    shift: Boolean = true,
    alt: Boolean = false,
    meta: Boolean = false,
  ) = isShareShortcut(key, ctrl, shift, alt, meta)

  @Test
  fun `ctrl shift s matches`() {
    assertTrue(matches())
  }

  @Test
  fun `both modifiers are required`() {
    assertFalse(matches(shift = false))
    assertFalse(matches(ctrl = false))
  }

  @Test
  fun `extra modifiers do not match`() {
    assertFalse(matches(alt = true))
    assertFalse(matches(meta = true))
  }

  @Test
  fun `other keys do not match`() {
    assertFalse(matches(key = Key.A))
  }
}
