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
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class CutTest {
  @get:Rule
  val tmp = TemporaryFolder()

  // Never advanced, so the view model's initial load can't race with the test's edits.
  @Before
  fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

  @After
  fun tearDown() = Dispatchers.resetMain()

  private fun emptyViewModel() =
    MainViewModel(
      NoteRepository(File(tmp.root, "note.txt")),
      UndoStackRepository(File(tmp.root, "undo.json")),
      SavedStateHandle(),
    )

  private fun viewModelWith(
    text: String,
    selection: TextRange,
  ) = emptyViewModel().apply {
    replaceWith(text)
    onValueChange(value.copy(selection = selection))
  }

  @Test
  fun `cuts the selection and leaves the cursor in its place`() {
    viewModelWith("one two three", TextRange(4, 8)).apply {
      cut()
      assertEquals(TextFieldValue("one three", TextRange(4)), value)
    }
  }

  @Test
  fun `a reversed selection cuts the same text`() {
    viewModelWith("one two three", TextRange(8, 4)).apply {
      cut()
      assertEquals(TextFieldValue("one three", TextRange(4)), value)
    }
  }

  @Test
  fun `no selection cuts the whole note`() {
    viewModelWith("one two three", TextRange(4)).apply {
      cut()
      assertEquals(TextFieldValue("", TextRange.Zero), value)
    }
  }

  @Test
  fun `cutting an empty note adds no history`() {
    emptyViewModel().apply {
      cut()
      assertFalse(canUndo)
    }
  }

  @Test
  fun `one undo restores the text and selection`() {
    viewModelWith("one two three", TextRange(4, 8)).apply {
      cut()
      undo()
      assertEquals(TextFieldValue("one two three", TextRange(4, 8)), value)
    }
  }

  @Test
  fun `a cut right after typing is its own undo step`() {
    emptyViewModel().apply {
      onValueChange(TextFieldValue("typed", TextRange(5)))
      cut()
      assertEquals("", value.text)
      undo()
      assertEquals("typed", value.text)
    }
  }

  @Test
  fun `typing right after a cut is its own undo step`() {
    emptyViewModel().apply {
      // Typed just before cutting, so only a reset coalesce window makes the next edit a new step.
      onValueChange(TextFieldValue("one two", TextRange(3, 7)))
      cut()
      onValueChange(TextFieldValue("one!", TextRange(4)))
      undo()
      assertEquals("one", value.text)
      undo()
      assertEquals("one two", value.text)
    }
  }
}
