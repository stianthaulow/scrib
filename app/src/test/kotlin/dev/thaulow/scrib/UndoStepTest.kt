package dev.thaulow.scrib

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.SavedStateHandle
import dev.thaulow.scrib.data.NoteRepository
import dev.thaulow.scrib.data.UndoStackRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** What each edit does to the note, and which edits are undo steps of their own. */
@OptIn(ExperimentalCoroutinesApi::class)
class UndoStepTest {
  @get:Rule
  val tmp = TemporaryFolder()

  private val mainDispatcher = StandardTestDispatcher()

  @Before
  fun setUp() = Dispatchers.setMain(mainDispatcher)

  @After
  fun tearDown() = Dispatchers.resetMain()

  private fun viewModel() =
    MainViewModel(
      NoteRepository(File(tmp.root, "note.txt")),
      UndoStackRepository(File(tmp.root, "undo")),
      SavedStateHandle(),
    ).apply { awaitInitialLoad(mainDispatcher) }

  private fun MainViewModel.type(text: String) = onValueChange(TextFieldValue(text, TextRange(text.length)))

  private fun MainViewModel.undoAll(): List<String> =
    buildList {
      while (canUndo) {
        undo()
        add(value.text)
      }
    }

  @Test
  fun `append goes after a blank line, with the cursor at the end`() {
    viewModel().apply {
      append("one\r\ntwo\rthree")
      assertEquals(TextFieldValue("one\ntwo\nthree", TextRange(13)), value)
      append("four")
      assertEquals(TextFieldValue("one\ntwo\nthree\n\nfour", TextRange(19)), value)
      append("")
      assertEquals(listOf("one\ntwo\nthree", ""), undoAll())
    }
  }

  @Test
  fun `replace puts the cursor at the end, and the same text is no step`() {
    viewModel().apply {
      replaceWith("one\r\ntwo")
      assertEquals(TextFieldValue("one\ntwo", TextRange(7)), value)
      replaceWith("one\ntwo")
      assertEquals(listOf(""), undoAll())
    }
  }

  @Test
  fun `append, replace, line move and clear are steps of their own in the middle of typing`() {
    viewModel().apply {
      type("a")
      append("b")
      type("a\n\nbc")
      replaceWith("d\ne")
      type("d\nef")
      moveLine(-1)
      type("ef\ndg")
      clear()
      type("h")
      assertEquals(listOf("", "ef\ndg", "ef\nd", "d\nef", "d\ne", "a\n\nbc", "a\n\nb", "a", ""), undoAll())
    }
  }

  @Test
  fun `moving the cursor updates the current step`() {
    viewModel().apply {
      replaceWith("one")
      replaceWith("two")
      moveCursor(-1)
      undo()
      onValueChange(value.copy(selection = TextRange(0, 2)))
      assertTrue(canRedo)
      redo()
      assertEquals(TextFieldValue("two", TextRange(2)), value)
      undo()
      assertEquals(TextFieldValue("one", TextRange(0, 2)), value)
      assertEquals(listOf(""), undoAll())
    }
  }

  @Test
  fun `quick typing is one step, and moving the cursor does not split it`() {
    viewModel().apply {
      type("a")
      type("ab")
      moveCursor(-1)
      type("abc")
      assertEquals(listOf(""), undoAll())
      redo()
      assertEquals("abc", value.text)
    }
  }

  @Test
  fun `typing after undo or redo is a new step`() {
    viewModel().apply {
      type("a")
      undo()
      redo()
      type("ab")
      assertEquals(listOf("a", ""), undoAll())
    }
  }

  @Test
  fun `an edit after undo drops what could be redone`() {
    viewModel().apply {
      replaceWith("one")
      replaceWith("two")
      undo()
      undo()
      type("three")
      assertFalse(canRedo)
      assertEquals(listOf(""), undoAll())
    }
  }

  @Test
  fun `keeps the 100 newest entries`() {
    viewModel().apply {
      repeat(150) { replaceWith("text $it") }
      assertEquals((148 downTo 50).map { "text $it" }, undoAll())
    }
  }
}
