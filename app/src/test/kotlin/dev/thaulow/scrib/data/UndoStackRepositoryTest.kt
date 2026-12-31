package dev.thaulow.scrib.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class UndoStackRepositoryTest {
  @get:Rule
  val tmp = TemporaryFolder()

  @Test
  fun `load returns null when file does not exist`() {
    assertNull(UndoStackRepository(File(tmp.root, "undo.json")).load())
  }

  @Test
  fun `save and load roundtrip preserves all fields`() {
    val repo = UndoStackRepository(File(tmp.root, "undo.json"))
    val dto =
      UndoStackDto(
        entries =
          UndoHistory(
            listOf(
              Snapshot("hello", 3, 3),
              Snapshot("hello world", 11, 11),
            ),
          ),
        index = 1,
      )
    repo.save(dto)
    assertEquals(dto, repo.load())
  }

  @Test
  fun `file format is a plain list of full snapshots`() {
    val file = File(tmp.root, "undo.json")
    val texts = listOf("line \"1\"\n", "line \"1\"\nblåbær \uD83D\uDE00", "line \"1\"\nblåbær \uD83D\uDE01")
    val json =
      texts.joinToString(",", prefix = "{\"entries\":[", postfix = "],\"index\":1}") {
        val escaped = it.replace("\"", "\\\"").replace("\n", "\\n")
        "{\"text\":\"$escaped\",\"cursorStart\":2,\"cursorEnd\":3}"
      }
    file.writeText(json)
    val loaded = UndoStackRepository(file).load()
    assertEquals(texts.map { Snapshot(it, 2, 3) }, loaded?.entries?.toList())
    file.delete()
    UndoStackRepository(file).save(loaded!!)
    assertEquals(json, file.readText())
  }

  @Test
  fun `long texts survive a roundtrip whatever lands on a buffer boundary`() {
    val repo = UndoStackRepository(File(tmp.root, "undo.json"))
    val long = "\uD83D\uDE00\u00E5\n\"".repeat(20_000)
    val texts = (0..7).map { "x".repeat(it) + long }
    repo.save(UndoStackDto(UndoHistory(texts.map { Snapshot(it, 0, 0) }), 7))
    assertEquals(texts, repo.load()?.entries?.map { it.text })
  }

  @Test
  fun `load returns null for a truncated file`() {
    val file = File(tmp.root, "undo.json")
    UndoStackRepository(file).save(UndoStackDto(UndoHistory(listOf(Snapshot("a", 0, 0), Snapshot("ab", 0, 0))), 1))
    file.writeText(file.readText().dropLast(15))
    assertNull(UndoStackRepository(file).load())
  }

  @Test
  fun `load returns null for corrupted json`() {
    val file = tmp.newFile("undo.json").also { it.writeText("not valid json {{{") }
    assertNull(UndoStackRepository(file).load())
  }

  @Test
  fun `load ignores unknown keys`() {
    val file =
      tmp.newFile("undo.json").also {
        it.writeText("""{"entries":[{"text":"hi","cursorStart":2,"cursorEnd":2,"future":"x"}],"index":0}""")
      }
    assertEquals(
      "hi",
      UndoStackRepository(file)
        .load()
        ?.entries
        ?.first()
        ?.text,
    )
  }
}
