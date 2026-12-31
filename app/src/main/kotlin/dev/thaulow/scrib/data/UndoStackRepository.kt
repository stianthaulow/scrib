package dev.thaulow.scrib.data

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import java.io.File

/** Streams the file: with a long note it is far larger than the note, too large to hold as one string. */
@OptIn(ExperimentalSerializationApi::class)
class UndoStackRepository(
  private val file: File,
) {
  private val json = Json { ignoreUnknownKeys = true }

  fun load(): UndoStackDto? {
    if (!file.exists()) return null
    return runCatching { file.inputStream().use { json.decodeFromStream(UndoStackDto.serializer(), it) } }
      .getOrNull()
  }

  /** Writes the JSON of [dto] one entry at a time; quicker than encodeToStream, and this runs on every pause. */
  fun save(dto: UndoStackDto) {
    file.writeAtomically { tmp ->
      tmp.bufferedWriter().use { out ->
        out.write("{\"entries\":[")
        dto.entries.forEachIndexed { i, entry ->
          if (i > 0) out.write(",")
          out.write(json.encodeToString(Snapshot.serializer(), entry))
        }
        out.write("],\"index\":${dto.index}}")
      }
    }
  }
}
