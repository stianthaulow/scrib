package dev.thaulow.scrib

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import dev.thaulow.scrib.data.NoteRepository
import dev.thaulow.scrib.data.Snapshot
import dev.thaulow.scrib.data.UndoHistory
import dev.thaulow.scrib.data.UndoStackDto
import dev.thaulow.scrib.data.UndoStackRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.job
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

@OptIn(ExperimentalCoroutinesApi::class)
class UndoPersistenceTest {
  @get:Rule
  val tmp = TemporaryFolder()

  private val noteRepo by lazy { NoteRepository(File(tmp.root, "note.txt")) }
  private val undoRepo by lazy { UndoStackRepository(File(tmp.root, "undo.json")) }

  private val mainDispatcher = StandardTestDispatcher()

  // Only advanced by awaitInitialLoad, so the view model's initial load can't race with the test's edits.
  @Before
  fun setUp() = Dispatchers.setMain(mainDispatcher)

  @After
  fun tearDown() = Dispatchers.resetMain()

  private fun viewModelWithUnsavedEdits() =
    MainViewModel(noteRepo, undoRepo, SavedStateHandle()).apply {
      replaceWith("first")
      replaceWith("second")
    }

  private fun MainViewModel.awaitInitialLoad() {
    // The load is the last coroutine the view model starts, and reads the files on a real IO thread.
    val load =
      viewModelScope.coroutineContext.job.children
        .last()
    val deadline = System.nanoTime() + 5_000_000_000
    while (!load.isCompleted) {
      check(System.nanoTime() < deadline) { "Initial load did not finish" }
      mainDispatcher.scheduler.runCurrent()
      Thread.sleep(1)
    }
  }

  @Test
  fun `undo is saved without a further edit`() {
    viewModelWithUnsavedEdits().apply {
      flushPendingSave()
      undo()
    }
    assertEquals("first", noteRepo.load())
    assertEquals(1, undoRepo.load()?.index)
  }

  @Test
  fun `redo is saved without a further edit`() {
    viewModelWithUnsavedEdits().apply {
      undo() // also saves the pending edits, so only redo is left to save
      redo()
    }
    assertEquals("second", noteRepo.load())
    assertEquals(2, undoRepo.load()?.index)
  }

  @Test
  fun `clearing history keeps the text and selection`() {
    viewModelWithUnsavedEdits().apply {
      onValueChange(value.copy(selection = TextRange(1, 4)))
      clearHistory()
      assertEquals("second", value.text)
      assertEquals(TextRange(1, 4), value.selection)
      assertFalse(canUndo)
      assertFalse(canRedo)
    }
    assertEquals(UndoStackDto(UndoHistory(listOf(Snapshot("second", 1, 4))), 0), undoRepo.load())
  }

  @Test
  fun `clearing history removes old text from disk even when nothing was pending`() {
    val undoFile = File(tmp.root, "undo.json")
    viewModelWithUnsavedEdits().apply {
      flushPendingSave()
      assertTrue("first" in undoFile.readText())
      clearHistory()
    }
    assertFalse("first" in undoFile.readText())
    assertEquals("second", noteRepo.load())
  }

  @Test
  fun `cleared history stays gone after a restart`() {
    viewModelWithUnsavedEdits().clearHistory()
    MainViewModel(noteRepo, undoRepo, SavedStateHandle()).apply {
      awaitInitialLoad()
      assertEquals("second", value.text)
      assertFalse(canUndo)
      assertFalse(canRedo)
    }
  }

  @Test
  fun `clearing history from the middle of the stack drops undo and redo`() {
    viewModelWithUnsavedEdits().apply {
      undo()
      assertTrue(canUndo)
      assertTrue(canRedo)
      clearHistory()
      assertEquals("first", value.text)
      assertFalse(canUndo)
      assertFalse(canRedo)
    }
    assertEquals(listOf("first"), undoRepo.load()?.entries?.map { it.text })
  }

  @Test
  fun `typing after clearing history can be undone back to the kept note`() {
    viewModelWithUnsavedEdits().apply {
      // Typed just before clearing, so only a reset coalesce window makes the next edit a new step.
      onValueChange(TextFieldValue("second!"))
      clearHistory()
      onValueChange(TextFieldValue("second!?"))
      assertTrue(canUndo)
      undo()
      assertEquals("second!", value.text)
      assertFalse(canUndo)
    }
  }

  @Test
  fun `a late initial load does not bring cleared history back`() {
    viewModelWithUnsavedEdits().apply {
      clearHistory()
      // Stands in for a load that read the file before it was cleared.
      undoRepo.save(UndoStackDto(UndoHistory(listOf(Snapshot("old", 0, 0), Snapshot("older", 0, 0))), 1))
      awaitInitialLoad()
      assertEquals("second", value.text)
      assertFalse(canUndo)
      assertFalse(canRedo)
    }
  }
}
