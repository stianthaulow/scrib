package dev.thaulow.scrib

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

  // Never advanced, so the view model's initial load can't race with the test's edits.
  @Before
  fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

  @After
  fun tearDown() = Dispatchers.resetMain()

  private fun viewModelWithUnsavedEdits() =
    MainViewModel(noteRepo, undoRepo, SavedStateHandle()).apply {
      replaceWith("first")
      replaceWith("second")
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
}
