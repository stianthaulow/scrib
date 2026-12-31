package dev.thaulow.scrib.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable

@Composable
fun ClearHistoryDialog(
  onConfirm: () -> Unit,
  onDismiss: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Clear all history?") },
    text = {
      Text("This removes all undo and redo steps. Your current note is kept. This can't be undone.")
    },
    confirmButton = {
      TextButton(onClick = onConfirm) { Text("Clear all") }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text("Cancel") }
    },
  )
}
