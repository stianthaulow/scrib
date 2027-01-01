package dev.thaulow.scrib

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.thaulow.scrib.data.NoteRepository
import dev.thaulow.scrib.data.Snapshot
import dev.thaulow.scrib.data.UndoHistory
import dev.thaulow.scrib.data.UndoStackDto
import dev.thaulow.scrib.data.UndoStackRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

private const val COALESCE_WINDOW_MS = 2000L
private const val MAX_HISTORY = 100

class MainViewModel(
  private val noteRepo: NoteRepository,
  private val undoRepo: UndoStackRepository,
  private val savedStateHandle: SavedStateHandle,
) : ViewModel() {
  var value by mutableStateOf(TextFieldValue("", TextRange.Zero))
    private set

  val canUndo: Boolean get() = index > 0
  val canRedo: Boolean get() = index < entries.lastIndex

  private var entries = UndoHistory(listOf(Snapshot("", 0, 0)))
  private var index: Int = 0
  private var lastCoalesceAt: Long = 0L
  private var hasLocalChanges = false
  private var hasPendingPersistence = false
  private val _saveError = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
  val saveError: SharedFlow<Unit> = _saveError.asSharedFlow()

  val pendingShareFlow: StateFlow<String?> =
    savedStateHandle.getStateFlow(PENDING_SHARE_KEY, null)
  var pendingShare: String?
    get() = pendingShareFlow.value
    private set(value) {
      savedStateHandle[PENDING_SHARE_KEY] = value
    }

  val pendingTextSourceFlow: StateFlow<TextSource?> =
    savedStateHandle
      .getStateFlow<String?>(PENDING_TEXT_SOURCE_KEY, null)
      .map { name -> enumValues<TextSource>().firstOrNull { it.name == name } }
      .stateIn(viewModelScope, SharingStarted.Eagerly, null)

  init {
    viewModelScope.launch {
      val loaded = withContext(Dispatchers.IO) { loadInitialState() }
      if (hasLocalChanges) return@launch
      entries = loaded.entries
      index = loaded.index
      value = loaded.current.toTextFieldValue()
      if (loaded.isNewEntry) pushSnapshotFromValue()
      hasPendingPersistence = loaded.needsSave
    }
  }

  /**
   * The note file is written before the history, so when a crash between the two leaves them
   * different, the note is the newer one.
   */
  private fun loadInitialState(): InitialState {
    val note = noteRepo.load()
    val dto = undoRepo.load(note)
    if (dto == null) {
      val seed = Snapshot(note.orEmpty(), 0, 0)
      return InitialState(UndoHistory(listOf(seed)), 0, seed, needsSave = true)
    }
    val (entries, index) = dto
    val current = entries[index]
    if (note == null || current.isSavedAs(note)) {
      return InitialState(entries, index, current, needsSave = undoRepo.hasLegacyFiles())
    }
    // Cut short while saving an undo or a redo.
    for (i in listOf(index - 1, index + 1)) {
      val entry = entries.getOrNull(i) ?: continue
      if (entry.isSavedAs(note)) return InitialState(entries, i, entry, needsSave = true)
    }
    return InitialState(entries, index, current.copy(text = note), needsSave = true, isNewEntry = true)
  }

  fun onValueChange(new: TextFieldValue) {
    hasLocalChanges = true
    val textChanged = new.text != value.text
    value = new
    if (!textChanged) {
      // cursor-only move: update current snapshot's cursor without a new history entry
      entries.moveCursor(index, new.selection.start, new.selection.end)
      hasPendingPersistence = true
      return
    }
    val now = System.currentTimeMillis()
    val coalesce = now - lastCoalesceAt < COALESCE_WINDOW_MS && index == entries.lastIndex
    if (coalesce) {
      entries.replaceLast(Snapshot(new.text, new.selection.start, new.selection.end))
    } else {
      pushSnapshotFromValue()
    }
    lastCoalesceAt = now
    hasPendingPersistence = true
  }

  fun handleSharedText(
    text: String,
    key: String,
    forceHandle: Boolean = false,
    source: TextSource = TextSource.SHARE,
  ) {
    if (!forceHandle && isShareHandled(key)) return
    pendingShare = text
    savedStateHandle[PENDING_TEXT_SOURCE_KEY] = source.name
    savedStateHandle[LAST_HANDLED_SHARE_KEY] = key
  }

  fun markShareHandled(
    key: String,
    forceHandle: Boolean = false,
  ) {
    if (!forceHandle && isShareHandled(key)) return
    savedStateHandle[LAST_HANDLED_SHARE_KEY] = key
  }

  fun clearPendingShare() {
    pendingShare = null
    savedStateHandle[PENDING_TEXT_SOURCE_KEY] = null
  }

  fun clear() {
    if (value.text.isEmpty()) return
    setValueAndPush(TextFieldValue("", TextRange.Zero))
  }

  /** Removes the selection, or the whole note when nothing is selected; matches [selectionOrAll]. */
  fun cut() {
    val sel = value.selection
    if (sel.collapsed) return clear()
    setValueAndPush(TextFieldValue(value.text.removeRange(sel.min, sel.max), TextRange(sel.min)))
  }

  fun replaceWith(pasted: String) {
    val normalized = normalize(pasted)
    if (normalized == value.text) return
    setValueAndPush(TextFieldValue(normalized, TextRange(normalized.length)))
  }

  fun append(pasted: String) {
    val normalized = normalize(pasted)
    if (normalized.isEmpty()) return
    val combined = if (value.text.isEmpty()) normalized else "${value.text}\n\n$normalized"
    setValueAndPush(TextFieldValue(combined, TextRange(combined.length)))
  }

  fun undo() {
    if (!canUndo) return
    index -= 1
    value = entries[index].toTextFieldValue()
    lastCoalesceAt = 0L
    hasPendingPersistence = true
    flushPendingSave()
  }

  fun redo() {
    if (!canRedo) return
    index += 1
    value = entries[index].toTextFieldValue()
    lastCoalesceAt = 0L
    hasPendingPersistence = true
    flushPendingSave()
  }

  /** Drops every undo and redo step but keeps the note, and saves at once so no old text stays on disk. */
  fun clearHistory() {
    if (!canUndo && !canRedo) return
    hasLocalChanges = true // a late initial load must not bring the old history back
    entries = UndoHistory(listOf(Snapshot(value.text, value.selection.start, value.selection.end)))
    index = 0
    lastCoalesceAt = 0L
    hasPendingPersistence = true
    flushPendingSave()
  }

  fun moveCursor(delta: Int) {
    val len = value.text.length
    val sel = value.selection
    val newPos =
      when {
        !sel.collapsed && delta < 0 -> sel.min
        !sel.collapsed && delta > 0 -> sel.max
        else -> (sel.end + delta).coerceIn(0, len)
      }
    onValueChange(value.copy(selection = TextRange(newPos)))
  }

  fun moveCursorToLine(
    delta: Int,
    layout: TextLayoutResult,
  ) {
    val cursor = value.selection.end
    val currentLine = layout.getLineForOffset(cursor)
    val targetLine = currentLine + delta
    if (targetLine < 0 || targetLine >= layout.lineCount) return
    val x = layout.getHorizontalPosition(cursor, true)
    val y = (layout.getLineTop(targetLine) + layout.getLineBottom(targetLine)) / 2f
    val newPos = layout.getOffsetForPosition(Offset(x, y))
    onValueChange(value.copy(selection = TextRange(newPos)))
  }

  fun moveLine(delta: Int) {
    val moved = moveLines(value.text, value.selection, delta) ?: return
    setValueAndPush(moved)
  }

  fun selectCurrentWord() {
    val text = value.text
    if (text.isEmpty()) return
    val caret = value.selection.end
    val isWord: (Char) -> Boolean = { it.isLetterOrDigit() || it == '_' }
    val pivot =
      when {
        caret < text.length && isWord(text[caret]) -> caret
        caret > 0 && isWord(text[caret - 1]) -> caret - 1
        else -> return
      }
    var start = pivot
    while (start > 0 && isWord(text[start - 1])) start--
    var end = pivot + 1
    while (end < text.length && isWord(text[end])) end++
    onValueChange(value.copy(selection = TextRange(start, end)))
  }

  fun selectCurrentLine() {
    val lines = selectLines(value.text, value.selection) ?: return
    onValueChange(value.copy(selection = lines))
  }

  fun flushPendingSave() {
    if (!hasPendingPersistence) return
    val success = runBlocking(Dispatchers.IO) { persist() }
    hasPendingPersistence = false
    if (!success) _saveError.tryEmit(Unit)
  }

  private fun setValueAndPush(new: TextFieldValue) {
    value = new
    pushSnapshotFromValue()
    lastCoalesceAt = 0L
    hasPendingPersistence = true
  }

  private fun pushSnapshotFromValue() {
    // truncate redo tail
    entries.removeAfter(index)
    entries.add(Snapshot(value.text, value.selection.start, value.selection.end))
    // cap
    while (entries.size > MAX_HISTORY) {
      entries.removeOldest()
    }
    index = entries.lastIndex
  }

  /** The history is only saved after its note, see [loadInitialState]. */
  private fun persist(): Boolean =
    runCatching {
      noteRepo.save(value.text)
      undoRepo.save(UndoStackDto(entries, index))
    }.isSuccess

  private fun isShareHandled(key: String): Boolean = savedStateHandle.get<String>(LAST_HANDLED_SHARE_KEY) == key

  private data class InitialState(
    val entries: UndoHistory,
    val index: Int,
    val current: Snapshot,
    val needsSave: Boolean,
    val isNewEntry: Boolean = false,
  )

  private companion object {
    const val PENDING_SHARE_KEY = "pending_share"
    const val PENDING_TEXT_SOURCE_KEY = "pending_text_source"
    const val LAST_HANDLED_SHARE_KEY = "last_handled_share"
  }

  private fun normalize(s: String): String = if ('\r' in s) s.replace("\r\n", "\n").replace('\r', '\n') else s

  private fun Snapshot.toTextFieldValue(): TextFieldValue {
    val len = text.length
    val start = cursorStart.coerceIn(0, len)
    val end = cursorEnd.coerceIn(0, len)
    return TextFieldValue(text, TextRange(start, end))
  }
}

/** The logical `\n` line(s) touched by [selection], without the line break that ends the last one. */
private fun lineBlock(
  text: String,
  selection: TextRange,
): TextRange {
  val start = text.lastIndexOf('\n', selection.min - 1) + 1
  val newlineAfter = text.indexOf('\n', selection.max)
  return TextRange(start, if (newlineAfter == -1) text.length else newlineAfter)
}

/** Extends [selection] to cover its logical line(s) in full, or returns null on an empty line. */
internal fun selectLines(
  text: String,
  selection: TextRange,
): TextRange? = lineBlock(text, selection).takeUnless { it.collapsed }

/**
 * Swaps the logical line(s) covered by [selection] with the neighbouring line, [delta] being -1
 * for up and +1 for down. Returns null when there is no such neighbour, i.e. the block already
 * sits at that end of the text.
 *
 * Deliberately works on logical `\n` lines rather than the visual, wrap-aware lines that
 * [MainViewModel.moveCursorToLine] steps through: half of a wrapped paragraph is not something
 * you can reorder. The selection travels with the text so the action can be repeated to carry a
 * line several positions.
 */
internal fun moveLines(
  text: String,
  selection: TextRange,
  delta: Int,
): TextFieldValue? {
  if (delta != -1 && delta != 1) return null

  val lines = lineBlock(text, selection)
  val blockStart = lines.start
  val blockEnd = lines.end
  val block = text.substring(blockStart, blockEnd)

  val moved: String
  val shift: Int
  if (delta < 0) {
    if (blockStart == 0) return null
    // -2 skips the newline that terminates the previous line; a negative index yields -1, which
    // correctly puts prevStart at 0 when the previous line is the first one.
    val prevStart = text.lastIndexOf('\n', blockStart - 2) + 1
    val prevLine = text.substring(prevStart, blockStart - 1)
    moved = text.substring(0, prevStart) + block + "\n" + prevLine + text.substring(blockEnd)
    shift = -(blockStart - prevStart)
  } else {
    if (blockEnd == text.length) return null
    val newlineAfterNext = text.indexOf('\n', blockEnd + 1)
    val nextEnd = if (newlineAfterNext == -1) text.length else newlineAfterNext
    val nextLine = text.substring(blockEnd + 1, nextEnd)
    moved = text.substring(0, blockStart) + nextLine + "\n" + block + text.substring(nextEnd)
    shift = nextEnd - blockEnd
  }

  // Reordering only permutes the text, so the shifted selection always stays in range.
  val start = (selection.start + shift).coerceIn(0, moved.length)
  val end = (selection.end + shift).coerceIn(0, moved.length)
  return TextFieldValue(moved, TextRange(start, end))
}
