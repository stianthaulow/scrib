package dev.thaulow.scrib

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.SavedStateHandle
import dev.thaulow.scrib.data.Contents
import dev.thaulow.scrib.data.NoteRepository
import dev.thaulow.scrib.data.Snapshot
import dev.thaulow.scrib.data.UndoHistory
import dev.thaulow.scrib.data.UndoStackRepository
import dev.thaulow.scrib.data.contents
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

@OptIn(ExperimentalCoroutinesApi::class)
class UndoPersistenceTest {
  @get:Rule
  val tmp = TemporaryFolder()

  private val noteRepo by lazy { NoteRepository(File(tmp.root, "note.txt")) }
  private val undoRepo by lazy { UndoStackRepository(File(tmp.root, "undo")) }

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

  @Test
  fun `undo is saved without a further edit`() {
    viewModelWithUnsavedEdits().apply {
      flushPendingSave()
      undo()
    }
    assertEquals("first", noteRepo.load())
    assertEquals(1, undoRepo.load(null)?.contents()?.undos)
  }

  @Test
  fun `redo is saved without a further edit`() {
    viewModelWithUnsavedEdits().apply {
      undo() // also saves the pending edits, so only redo is left to save
      redo()
    }
    assertEquals("second", noteRepo.load())
    assertEquals(2, undoRepo.load(null)?.contents()?.undos)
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
    assertEquals(Contents(listOf(Snapshot("second", 1, 4)), 0), undoRepo.load(null)?.contents())
  }

  @Test
  fun `clearing history removes old text from disk even when nothing was pending`() {
    fun filesWith(text: String) =
      tmp.root.listFiles()!!.filter { file ->
        listOf(Charsets.UTF_8, Charsets.UTF_16BE).any { text in file.readBytes().toString(it) }
      }
    viewModelWithUnsavedEdits().apply {
      flushPendingSave()
      for (name in listOf("undo.json", "undo.json.tmp", "undo.tmp", "note.txt.tmp")) {
        File(tmp.root, name).writeText("first")
      }
      assertEquals(5, filesWith("first").size)
      clearHistory()
    }
    assertEquals(emptyList<File>(), filesWith("first"))
    assertEquals(setOf("note.txt", "undo"), tmp.root.list()!!.toSet())
    assertEquals(listOf("second"), undoRepo.load(null)?.contents()?.texts)
    assertEquals("second", noteRepo.load())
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
    assertEquals(listOf("first"), undoRepo.load(null)?.contents()?.texts)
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
    MainViewModel(noteRepo, undoRepo, SavedStateHandle()).apply {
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
    MainViewModel(noteRepo, undoRepo, SavedStateHandle()).apply {
      handleSharedText("shared", key = "key")
      awaitInitialLoad(mainDispatcher)
      assertEquals("shared", pendingShare)
      append(pendingShare!!)
      assertEquals("second\n\nshared", value.text)
    }
  }

  private fun restarted() = MainViewModel(noteRepo, undoRepo, SavedStateHandle()).apply { awaitInitialLoad(mainDispatcher) }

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

  private fun writeLegacy(
    vararg texts: String,
    index: Int = texts.lastIndex,
  ) {
    val entries = texts.joinToString(",") { """{"text":"$it","cursorStart":1,"cursorEnd":2}""" }
    File(tmp.root, "undo.json").writeText("""{"entries":[$entries],"index":$index}""")
  }

  @Test
  fun `the old json history is converted on the first pause, without an edit`() {
    noteRepo.save("two")
    writeLegacy("one", "two", "three", index = 1)
    restarted().apply {
      assertEquals("two", value.text)
      assertEquals(TextRange(1, 2), value.selection)
      flushPendingSave()
    }
    assertEquals(setOf("note.txt", "undo"), tmp.root.list()!!.toSet())
    restarted().apply {
      assertEquals("two", value.text)
      assertEquals(listOf("one", "two", "three"), allTexts())
    }
  }

  @Test
  fun `an old json history cannot override a newer note`() {
    viewModelWithUnsavedEdits().flushPendingSave()
    writeLegacy("one", "two")
    assertEquals("second", restarted().value.text)
    File(tmp.root, "undo").delete()
    restarted().apply {
      assertEquals("second", value.text)
      assertEquals(listOf("one", "two", "second"), allTexts())
    }
  }

  @Test
  fun `history written by the old version after a downgrade is picked up again`() {
    viewModelWithUnsavedEdits().flushPendingSave()
    noteRepo.save("second, edited")
    writeLegacy("second", "second, edited")
    assertEquals(listOf("second", "second, edited"), restarted().allTexts())
  }

  @Test
  fun `an unreadable history falls back to the note and is replaced on the next pause`() {
    noteRepo.save("note")
    File(tmp.root, "undo").writeText("old text")
    restarted().apply {
      assertEquals("note", value.text)
      assertFalse(canUndo)
      flushPendingSave()
    }
    assertEquals(listOf("note"), undoRepo.load(null)?.contents()?.texts)
  }

  @Test
  fun `a note that cannot be saved leaves the history as it was`() {
    viewModelWithUnsavedEdits().apply {
      flushPendingSave()
      replaceWith("third")
      File(tmp.root, "note.txt.tmp").mkdir() // in the way of the temp file
      flushPendingSave()
    }
    restarted().apply {
      assertEquals("second", value.text)
      assertEquals(listOf("", "first", "second"), allTexts())
    }
  }

  @Test
  fun `a history that cannot be saved still saves the note, which is a step of its own after a restart`() {
    viewModelWithUnsavedEdits().apply {
      flushPendingSave()
      replaceWith("third")
      replaceWith("fourth")
      File(tmp.root, "undo.tmp").mkdir() // in the way of the temp file
      flushPendingSave()
    }
    assertEquals("fourth", noteRepo.load())
    assertEquals(listOf("", "first", "second", "fourth"), restarted().allTexts())
  }

  @Test
  fun `a history without its note is used as it is`() {
    viewModelWithUnsavedEdits().undo()
    File(tmp.root, "note.txt").delete()
    restarted().apply {
      assertEquals("first", value.text)
      assertEquals(listOf("", "first", "second"), allTexts())
    }
  }

  @Test
  fun `only what differs from the files after loading is saved on the first pause`() {
    fun savedWithoutAnEdit(): Boolean {
      val viewModel = restarted()
      tmp.root.listFiles()!!.forEach { it.delete() }
      viewModel.flushPendingSave()
      return tmp.root.list()!!.isNotEmpty()
    }
    assertTrue("nothing saved yet", savedWithoutAnEdit())
    viewModelWithUnsavedEdits().flushPendingSave()
    assertFalse("unchanged", savedWithoutAnEdit())
    viewModelWithUnsavedEdits().flushPendingSave()
    noteRepo.save("newer")
    assertTrue("newer note", savedWithoutAnEdit())
    viewModelWithUnsavedEdits().flushPendingSave()
    File(tmp.root, "undo.json.tmp").writeText("old text")
    assertTrue("half an old json file", savedWithoutAnEdit())
  }

  @Test
  fun `half a surrogate pair does not make note and history differ`() {
    viewModelWithUnsavedEdits().apply {
      replaceWith("\uD83D")
      flushPendingSave()
    }
    restarted().apply {
      assertEquals("\uD83D", value.text)
      assertFalse(canRedo)
      assertEquals(4, allTexts().size)
    }
  }

  @Test
  fun `a full history stays at the cap when the note is newer`() {
    val texts = List(100) { "text $it" }
    undoRepo.save(UndoHistory(texts.map { Snapshot(it, 0, 0) }))
    noteRepo.save("newer")
    assertEquals(texts.drop(1) + "newer", restarted().allTexts())
  }

  /**
   * Runs [change] on [before], then replays its save with a kill at every step. The note must be the
   * old or the new one, and the history must be the old or the new one, or the old one plus the note.
   */
  private fun assertSurvivesKills(
    before: () -> Unit,
    change: MainViewModel.() -> Unit,
  ) {
    fun files() = tmp.root.listFiles()!!.associate { it.name to it.readBytes() }

    fun restore(files: Map<String, ByteArray>) {
      tmp.root.listFiles()!!.forEach { it.delete() }
      files.forEach { (name, bytes) -> File(tmp.root, name).writeBytes(bytes) }
    }
    restore(emptyMap())
    before()
    val old = files()
    val oldTexts = restarted().run { value.text to allTexts() }
    restore(old)
    restarted().change()
    val new = files()
    val newTexts = restarted().run { value.text to allTexts() }

    val kills = mutableListOf(old)

    fun replace(name: String) {
      val bytes = new.getValue(name)
      for (size in listOf(0, bytes.size / 2, bytes.size)) kills += kills.last() + ("$name.tmp" to bytes.copyOf(size))
      kills += kills.last() - "$name.tmp" + (name to bytes)
    }
    replace("note.txt")
    replace("undo")
    kills += kills.last() - "undo.json"
    kills.forEachIndexed { i, files ->
      restore(files)
      val (note, texts) = restarted().run { value.text to allTexts() }
      assertEquals("kill $i", if (files["note.txt"].contentEquals(old["note.txt"])) oldTexts.first else newTexts.first, note)
      assertTrue("kill $i: $texts", texts in listOf(oldTexts.second, newTexts.second, oldTexts.second + note))
    }
    assertEquals(new.keys, kills.last().keys)
  }

  private val savedByThisVersion = { viewModelWithUnsavedEdits().flushPendingSave() }

  private val savedByOldVersion = {
    noteRepo.save("second")
    writeLegacy("", "first", "second")
  }

  @Test
  fun `a kill while saving an edit loses nothing saved before`() {
    val edit: MainViewModel.() -> Unit = {
      replaceWith("third")
      flushPendingSave()
    }
    assertSurvivesKills(savedByThisVersion, edit)
    assertSurvivesKills(savedByOldVersion, edit)
  }

  @Test
  fun `a kill while saving an undo or redo loses nothing`() {
    assertSurvivesKills(savedByThisVersion) { undo() }
    assertSurvivesKills(savedByOldVersion) { undo() }
    assertSurvivesKills({ viewModelWithUnsavedEdits().undo() }) { redo() }
  }

  @Test
  fun `a kill while converting or clearing the history loses nothing else`() {
    assertSurvivesKills(savedByOldVersion) { flushPendingSave() }
    assertSurvivesKills(savedByOldVersion) { clearHistory() }
    assertSurvivesKills(savedByThisVersion) { clearHistory() }
  }
}
