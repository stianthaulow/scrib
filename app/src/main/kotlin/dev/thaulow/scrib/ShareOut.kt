package dev.thaulow.scrib

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.text.input.TextFieldValue

/**
 * Longest text handed to the share sheet. Intents travel through a ~1 MB buffer shared by the whole
 * process, and the chooser carries several copies of the text; past this the system can drop the
 * share without telling us. Same limit the platform uses for its own text selection actions.
 */
internal const val MAX_SHARE_LENGTH = 100_000

/** The selection, or everything when nothing is selected. */
internal fun TextFieldValue.selectionOrAll(): String = if (selection.collapsed) text else text.substring(selection.min, selection.max)

internal fun KeyEvent.isShareShortcut(): Boolean =
  isShareShortcut(key, ctrl = isCtrlPressed, shift = isShiftPressed, alt = isAltPressed, meta = isMetaPressed)

internal fun isShareShortcut(
  key: Key,
  ctrl: Boolean,
  shift: Boolean,
  alt: Boolean,
  meta: Boolean,
): Boolean = key == Key.S && ctrl && shift && !alt && !meta

internal fun shareText(
  context: Context,
  text: String,
) {
  if (text.isBlank()) {
    Toast.makeText(context, "Nothing to share", Toast.LENGTH_SHORT).show()
    return
  }
  if (text.length > MAX_SHARE_LENGTH) {
    Toast.makeText(context, "Too much text to share", Toast.LENGTH_SHORT).show()
    return
  }
  val send =
    Intent(Intent.ACTION_SEND)
      .setType("text/plain")
      .putExtra(Intent.EXTRA_TEXT, text)
  val chooser =
    Intent
      .createChooser(send, null)
      // Scrib accepts shared text itself; sharing the note back into the note is never useful.
      .putExtra(
        Intent.EXTRA_EXCLUDE_COMPONENTS,
        arrayOf(ComponentName(context, MainActivity::class.java)),
      )
  context.startActivity(chooser)
}
