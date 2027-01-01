package dev.thaulow.scrib

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.ShortText
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.KeyboardHide
import androidx.compose.material.icons.filled.PostAdd
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.thaulow.scrib.data.NoteRepository
import dev.thaulow.scrib.data.UndoStackRepository
import dev.thaulow.scrib.ui.BarAction
import dev.thaulow.scrib.ui.BottomBar
import dev.thaulow.scrib.ui.ClearHistoryDialog
import dev.thaulow.scrib.ui.IncomingTextDialog
import dev.thaulow.scrib.ui.ScribTheme
import dev.thaulow.scrib.ui.SwipeAction
import java.io.File

class MainActivity : ComponentActivity() {
  companion object {
    const val EXTRA_TILE_LAUNCH = "tile_launch"
  }

  private var pendingTileLaunch = false
  private var pendingTileForceHandle = false

  private val viewModel: MainViewModel by viewModels {
    viewModelFactory {
      initializer {
        MainViewModel(
          NoteRepository(File(filesDir, "scrib.txt")),
          UndoStackRepository(File(filesDir, "scrib.undo")),
          createSavedStateHandle(),
        )
      }
    }
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()

    captureShareIntent(intent)
    captureTileLaunch(intent)

    lifecycle.addObserver(
      LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_PAUSE) {
          viewModel.flushPendingSave()
        }
      },
    )

    setContent {
      ScribTheme {
        Surface(
          modifier = Modifier.fillMaxSize(),
          color = MaterialTheme.colorScheme.background,
        ) {
          EditorScreen(
            viewModel = viewModel,
          )
        }
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    captureShareIntent(intent, forceHandle = true)
    captureTileLaunch(intent, forceHandle = true)
  }

  override fun onWindowFocusChanged(hasFocus: Boolean) {
    super.onWindowFocusChanged(hasFocus)
    if (hasFocus) consumeTileLaunch()
  }

  /**
   * Records that we were launched from the tile, but deliberately does NOT read the clipboard yet:
   * since Android 10 the clipboard is only readable while the window holds focus, and neither
   * onCreate nor onNewIntent is guaranteed to run focused (the QS shade still owns focus while it
   * collapses). Reading here returns null on most devices. The actual read happens in
   * [consumeTileLaunch], once focus arrives.
   */
  private fun captureTileLaunch(
    intent: Intent?,
    forceHandle: Boolean = false,
  ) {
    if (intent?.getBooleanExtra(EXTRA_TILE_LAUNCH, false) != true) return
    pendingTileLaunch = true
    pendingTileForceHandle = forceHandle
    // Already focused (e.g. re-launch while resumed) means no focus change is coming.
    if (hasWindowFocus()) consumeTileLaunch()
  }

  private fun consumeTileLaunch() {
    if (!pendingTileLaunch) return
    pendingTileLaunch = false
    val forceHandle = pendingTileForceHandle
    pendingTileForceHandle = false
    // Drop the extra only once consumed, so a config change before focus re-arms it instead of
    // silently swallowing the prompt.
    intent?.removeExtra(EXTRA_TILE_LAUNCH)
    val raw = readClipboardAsText(this) ?: return
    val text = tileClipboardText(raw) ?: return
    viewModel.handleSharedText(text, key = tileLaunchKey(raw), forceHandle = forceHandle, source = TextSource.TILE)
  }

  private fun captureShareIntent(
    intent: Intent?,
    forceHandle: Boolean = false,
  ) {
    if (intent == null || intent.action != Intent.ACTION_SEND) return
    val raw = intent.getStringExtra(Intent.EXTRA_TEXT)
    val key = buildShareKey(intent, raw)
    if (intent.type != "text/plain") {
      viewModel.markShareHandled(key, forceHandle = forceHandle)
      return
    }
    if (raw == null) {
      viewModel.markShareHandled(key, forceHandle = forceHandle)
      return
    }
    val text = cleanSharedText(raw)
    if (text.isEmpty()) {
      viewModel.markShareHandled(key, forceHandle = forceHandle)
      return
    }
    viewModel.handleSharedText(text, key, forceHandle = forceHandle)
  }

  private fun buildShareKey(
    intent: Intent,
    raw: String?,
  ): String = "${intent.action}|${intent.type}|${intent.`package`}|${raw.orEmpty()}".hashCode().toString()
}

private val TRAILING_URL = Regex("\\s*https?://\\S+\\s*$")
private val QUOTE_PAIRS = listOf('"' to '"', '\u201C' to '\u201D', '\u00AB' to '\u00BB')

internal fun cleanSharedText(text: String): String = stripSurroundingQuotes(stripTrailingUrl(text)).trim()

/**
 * The cleaned clipboard text worth prompting about, or null when there is nothing to offer
 * (no clip, blank clip, or a clip that cleans down to nothing).
 */
internal fun tileClipboardText(raw: String?): String? {
  if (raw.isNullOrBlank()) return null
  return cleanSharedText(raw).ifEmpty { null }
}

/** Dedup key for a tile launch, derived from the raw clip so cleaning cannot collapse two clips into one. */
internal fun tileLaunchKey(raw: String): String = "tile|${raw.hashCode()}"

private fun stripTrailingUrl(text: String): String {
  val trimmed = text.trimEnd()
  val match = TRAILING_URL.find(trimmed) ?: return trimmed
  val before = trimmed.substring(0, match.range.first).trimEnd()
  return if (before.isEmpty()) trimmed else before
}

private fun stripSurroundingQuotes(text: String): String {
  val trimmed = text.trim()
  if (trimmed.length < 2) return trimmed
  for ((open, close) in QUOTE_PAIRS) {
    if (trimmed.first() == open && trimmed.last() == close) {
      return trimmed.substring(1, trimmed.length - 1)
    }
  }
  return trimmed
}

@Composable
private fun EditorScreen(viewModel: MainViewModel) {
  val context = LocalContext.current
  val focusRequester = remember { FocusRequester() }
  val keyboard = LocalSoftwareKeyboardController.current
  val density = LocalDensity.current
  val imeVisible = WindowInsets.ime.getBottom(density) > 0
  val pendingShare = viewModel.pendingShareFlow.collectAsStateWithLifecycle().value
  val pendingTextSource = viewModel.pendingTextSourceFlow.collectAsStateWithLifecycle().value
  var textLayout by remember { mutableStateOf<TextLayoutResult?>(null) }
  var confirmClearHistory by rememberSaveable { mutableStateOf(false) }

  LaunchedEffect(Unit) {
    focusRequester.requestFocus()
    keyboard?.show()
  }

  LaunchedEffect(viewModel) {
    viewModel.saveError.collect {
      Toast.makeText(context, "Failed to save — storage may be full", Toast.LENGTH_LONG).show()
    }
  }

  val onToggleKeyboard: () -> Unit = {
    if (imeVisible) {
      keyboard?.hide()
    } else {
      focusRequester.requestFocus()
      keyboard?.show()
    }
  }

  val onCopy: () -> Unit = {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    manager.setPrimaryClip(ClipData.newPlainText("Scrib", viewModel.value.selectionOrAll()))
  }

  val onCut: () -> Unit = {
    if (viewModel.value.text.isNotEmpty()) {
      onCopy() // before removing the text, so a failed copy cannot lose it
      viewModel.cut()
    }
  }

  val onShare: () -> Unit = { shareText(context, viewModel.value.selectionOrAll()) }

  val onReplace: () -> Unit = {
    val pasted = readClipboardAsText(context)
    if (pasted.isNullOrEmpty()) {
      Toast.makeText(context, "Clipboard is empty", Toast.LENGTH_SHORT).show()
    } else {
      viewModel.replaceWith(pasted)
    }
  }

  val onAppend: () -> Unit = {
    val pasted = readClipboardAsText(context)
    if (pasted.isNullOrEmpty()) {
      Toast.makeText(context, "Clipboard is empty", Toast.LENGTH_SHORT).show()
    } else {
      viewModel.append(pasted)
    }
  }

  val onClearHistory: () -> Unit = {
    if (viewModel.canUndo || viewModel.canRedo) {
      confirmClearHistory = true
    } else {
      Toast.makeText(context, "No history to clear", Toast.LENGTH_SHORT).show()
    }
  }

  val topRow =
    listOf(
      BarAction(
        label = "Replace with clipboard",
        contentDescription = "Replace note with clipboard",
        icon = Icons.Filled.ContentPaste,
        onInvoke = onReplace,
        swipeAction =
          SwipeAction(
            label = "Append clipboard",
            contentDescription = "Append clipboard to note",
            icon = Icons.Filled.PostAdd,
            onInvoke = onAppend,
          ),
      ),
      BarAction(
        label = "Cut to clipboard",
        contentDescription = "Cut note to clipboard",
        icon = Icons.Filled.ContentCut,
        onInvoke = onCut,
      ),
      BarAction(
        label = "Copy to clipboard",
        contentDescription = "Copy note to clipboard",
        icon = Icons.Filled.ContentCopy,
        onInvoke = onCopy,
        swipeAction =
          SwipeAction(
            label = "Share",
            contentDescription = "Share note",
            icon = Icons.Filled.Share,
            onInvoke = onShare,
          ),
      ),
      BarAction(
        label = "Select word",
        contentDescription = "Select word",
        icon = Icons.Filled.SelectAll,
        onInvoke = viewModel::selectCurrentWord,
        swipeAction =
          SwipeAction(
            label = "Select line",
            contentDescription = "Select line",
            icon = Icons.AutoMirrored.Filled.ShortText,
            onInvoke = viewModel::selectCurrentLine,
          ),
      ),
      BarAction(
        label = "Up",
        contentDescription = "Move cursor up",
        icon = Icons.Filled.KeyboardArrowUp,
        onInvoke = { textLayout?.let { viewModel.moveCursorToLine(-1, it) } },
        swipeAction =
          SwipeAction(
            label = "Move line up",
            contentDescription = "Move line up",
            icon = Icons.Filled.ArrowUpward,
            onInvoke = { viewModel.moveLine(-1) },
          ),
      ),
      BarAction(
        label = if (imeVisible) "Hide keyboard" else "Show keyboard",
        contentDescription = if (imeVisible) "Hide keyboard" else "Show keyboard",
        icon = if (imeVisible) Icons.Filled.KeyboardHide else Icons.Filled.Keyboard,
        onInvoke = onToggleKeyboard,
      ),
    )

  val bottomRow =
    listOf(
      BarAction(
        label = "Clear",
        contentDescription = "Clear note",
        icon = Icons.Filled.Delete,
        onInvoke = viewModel::clear,
        swipeAction =
          SwipeAction(
            label = "Clear history",
            contentDescription = "Clear undo history",
            icon = Icons.Filled.History,
            onInvoke = onClearHistory,
          ),
      ),
      BarAction(
        label = "Undo",
        contentDescription = "Undo",
        icon = Icons.AutoMirrored.Filled.Undo,
        onInvoke = viewModel::undo,
        enabled = viewModel.canUndo,
      ),
      BarAction(
        label = "Redo",
        contentDescription = "Redo",
        icon = Icons.AutoMirrored.Filled.Redo,
        onInvoke = viewModel::redo,
        enabled = viewModel.canRedo,
      ),
      BarAction(
        label = "Left",
        contentDescription = "Move cursor left",
        icon = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
        onInvoke = { viewModel.moveCursor(-1) },
      ),
      BarAction(
        label = "Down",
        contentDescription = "Move cursor down",
        icon = Icons.Filled.KeyboardArrowDown,
        onInvoke = { textLayout?.let { viewModel.moveCursorToLine(1, it) } },
        swipeAction =
          SwipeAction(
            label = "Move line down",
            contentDescription = "Move line down",
            icon = Icons.Filled.ArrowDownward,
            onInvoke = { viewModel.moveLine(1) },
          ),
      ),
      BarAction(
        label = "Right",
        contentDescription = "Move cursor right",
        icon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
        onInvoke = { viewModel.moveCursor(1) },
      ),
    )

  Column(
    modifier =
      Modifier
        .fillMaxSize()
        .statusBarsPadding()
        .onPreviewKeyEvent { event ->
          if (!event.isShareShortcut()) return@onPreviewKeyEvent false
          // Holding the keys repeats the key down; open one share sheet, not a stack of them.
          if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) onShare()
          true
        },
  ) {
    BasicTextField(
      value = viewModel.value,
      onValueChange = viewModel::onValueChange,
      modifier =
        Modifier
          .weight(1f)
          .fillMaxWidth()
          .padding(16.dp)
          .focusRequester(focusRequester),
      textStyle =
        TextStyle(
          fontSize = 16.sp,
          color = MaterialTheme.colorScheme.onBackground,
        ),
      cursorBrush = SolidColor(MaterialTheme.colorScheme.onBackground),
      onTextLayout = { textLayout = it },
    )
    BottomBar(
      topRow = topRow,
      bottomRow = bottomRow,
      modifier =
        Modifier
          .navigationBarsPadding()
          .imePadding(),
    )
  }

  // After process death the dialog is restored before the history has loaded; wait for it.
  if (confirmClearHistory && (viewModel.canUndo || viewModel.canRedo)) {
    ClearHistoryDialog(
      onConfirm = {
        viewModel.clearHistory()
        confirmClearHistory = false
      },
      onDismiss = { confirmClearHistory = false },
    )
  }

  if (pendingShare != null && viewModel.isLoaded) {
    val (dialogTitle, dialogBody) =
      when (pendingTextSource ?: TextSource.SHARE) {
        TextSource.TILE -> {
          "Clipboard text" to
            "You have text on the clipboard. Replace the note with it, or append it to the end?"
        }

        TextSource.SHARE -> {
          "Shared text" to
            "Replace the note with this text, or append it to the end?"
        }
      }
    IncomingTextDialog(
      title = dialogTitle,
      body = dialogBody,
      onReplace = {
        viewModel.replaceWith(pendingShare)
        viewModel.clearPendingShare()
      },
      onAppend = {
        viewModel.append(pendingShare)
        viewModel.clearPendingShare()
      },
      onDismiss = viewModel::clearPendingShare,
    )
  }
}

private fun readClipboardAsText(context: Context): String? {
  val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
  val clip = manager.primaryClip ?: return null
  if (clip.itemCount == 0) return null
  return clip.getItemAt(0).coerceToText(context)?.toString()
}
