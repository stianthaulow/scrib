package dev.thaulow.scrib.data

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import java.io.File

/** The undo history as it was saved up to v0.3.0. Only read, and removed by the first save. */
internal class OldJsonHistory(
  dir: File,
) {
  private val file = File(dir, "scrib.undo.json")
  private val files = listOf(file, File(dir, "scrib.undo.json.tmp"))

  fun exists(): Boolean = files.any { it.exists() }

  @OptIn(ExperimentalSerializationApi::class)
  fun read(): UndoHistory? =
    runCatching {
      val json = Json { ignoreUnknownKeys = true }
      val stack = file.inputStream().use { json.decodeFromStream(Stack.serializer(), it) }
      val snapshots = stack.entries.map { Snapshot(it.text, it.cursorStart, it.cursorEnd) }
      UndoHistory(snapshots, stack.index.coerceIn(snapshots.indices))
    }.getOrNull()

  fun delete() = files.forEach { check(it.delete() || !it.exists()) { "Could not delete $it" } }

  @Serializable
  private class Stack(
    val entries: List<Entry>,
    val index: Int,
  )

  @Serializable
  private class Entry(
    val text: String,
    val cursorStart: Int,
    val cursorEnd: Int,
  )
}
