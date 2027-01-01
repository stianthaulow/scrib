package dev.thaulow.scrib

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import dev.thaulow.scrib.data.Contents
import dev.thaulow.scrib.data.SavedNote
import dev.thaulow.scrib.data.Snapshot
import dev.thaulow.scrib.data.contents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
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

  private val savedNote by lazy { SavedNote(tmp.root) }

  private val mainDispatcher = StandardTestDispatcher()

  // Only advanced by awaitInitialLoad, so the view model's initial load can't race with the test's edits.
  @Before
  fun setUp() = Dispatchers.setMain(mainDispatcher)

  @After
  fun tearDown() = Dispatchers.resetMain()

  private fun viewModelWithUnsavedEdits() =
    restarted().apply {
      replaceWith("first")
      replaceWith("second")
    }

  private val steps = listOf(Snapshot("", 0, 0), Snapshot("first", 5, 5), Snapshot("second", 6, 6))

  /** What is on disk, where the note and the history must agree. */
  private fun saved(): Contents {
    val loaded = savedNote.load()
    assertFalse(loaded.needsSave)
    return loaded.history.contents()
  }

  @Test
  fun `undo is saved without a further edit`() {
    viewModelWithUnsavedEdits().apply {
      flushPendingSave()
      undo()
    }
    assertEquals(Contents(steps, 1), saved())
  }

  @Test
  fun `redo is saved without a further edit`() {
    viewModelWithUnsavedEdits().apply {
      undo() // also saves the pending edits, so only redo is left to save
      redo()
    }
    assertEquals(Contents(steps, 2), saved())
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
    assertEquals(Contents(listOf(Snapshot("second", 1, 4)), 0), saved())
  }

  @Test
  fun `clearing history removes old text from disk even when nothing was pending`() {
    fun filesWith(text: String) =
      tmp.root.listFiles()!!.filter { file ->
        listOf(Charsets.UTF_8, Charsets.UTF_16BE).any { text in file.readBytes().toString(it) }
      }
    viewModelWithUnsavedEdits().apply {
      flushPendingSave()
      for (name in listOf("scrib.undo.json", "scrib.undo.json.tmp", "scrib.undo.tmp", "scrib.txt.tmp")) {
        File(tmp.root, name).writeText("first")
      }
      assertEquals(5, filesWith("first").size)
      clearHistory()
    }
    assertEquals(emptyList<File>(), filesWith("first"))
    assertEquals(setOf("scrib.txt", "scrib.undo"), tmp.root.list()!!.toSet())
    assertEquals(listOf("second"), saved().texts)
  }

  @Test
  fun `cleared history stays gone after a restart`() {
    viewModelWithUnsavedEdits().clearHistory()
    restarted().apply {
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
    assertEquals(listOf("first"), saved().texts)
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
  fun `edits are ignored until the saved note has loaded`() {
    viewModelWithUnsavedEdits().undo()
    MainViewModel(savedNote, SavedStateHandle()).apply {
      onValueChange(TextFieldValue("typed"))
      replaceWith("replaced")
      append("appended")
      clear()
      undo()
      clearHistory()
      flushPendingSave()
      assertEquals("", value.text)
      assertFalse(isLoaded)
      awaitInitialLoad(mainDispatcher)
      assertTrue(isLoaded)
      assertEquals("first", value.text)
      assertEquals(listOf("", "first", "second"), allTexts())
    }
  }

  @Test
  fun `text shared before the note has loaded is kept for after it`() {
    viewModelWithUnsavedEdits().flushPendingSave()
    MainViewModel(savedNote, SavedStateHandle()).apply {
      handleSharedText("shared", key = "key")
      awaitInitialLoad(mainDispatcher)
      assertEquals("shared", pendingShare)
      append(pendingShare!!)
      assertEquals("second\n\nshared", value.text)
    }
  }

  private fun restarted() = MainViewModel(savedNote, SavedStateHandle()).apply { awaitInitialLoad(mainDispatcher) }

  private fun MainViewModel.allTexts(): List<String> {
    while (canUndo) undo()
    return buildList {
      add(value.text)
      while (canRedo) {
        redo()
        add(value.text)
      }
    }
  }

  @Test
  fun `the old json history is converted on the first pause, without an edit`() {
    val entries = listOf("one", "two", "three").joinToString(",") { """{"text":"$it","cursorStart":1,"cursorEnd":2}""" }
    File(tmp.root, "scrib.txt").writeText("two")
    File(tmp.root, "scrib.undo.json").writeText("""{"entries":[$entries],"index":1}""")
    restarted().apply {
      assertEquals("two", value.text)
      assertEquals(TextRange(1, 2), value.selection)
      flushPendingSave()
    }
    assertEquals(setOf("scrib.txt", "scrib.undo"), tmp.root.list()!!.toSet())
    restarted().apply {
      assertEquals("two", value.text)
      assertEquals(listOf("one", "two", "three"), allTexts())
    }
  }

  @Test
  fun `loading leaves nothing to save when the files are up to date`() {
    viewModelWithUnsavedEdits().flushPendingSave()
    restarted().apply {
      tmp.root.listFiles()!!.forEach { it.delete() }
      flushPendingSave()
    }
    assertEquals(0, tmp.root.list()!!.size)
  }

  @Test
  fun `a failed save is reported and tried again on every pause until it succeeds`() {
    val inTheWay = File(tmp.root, "scrib.txt.tmp/file")
    viewModelWithUnsavedEdits().apply {
      var errors = 0
      viewModelScope.launch(Dispatchers.Unconfined) { saveError.collect { errors++ } }
      inTheWay.mkdirs() // not empty, or the failed save would remove it
      flushPendingSave()
      assertEquals(1, errors)
      flushPendingSave()
      assertEquals(2, errors)
      inTheWay.parentFile!!.deleteRecursively()
      flushPendingSave()
      assertEquals(2, errors)
    }
    assertEquals(Contents(steps, 2), saved())
  }
}
