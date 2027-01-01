package dev.thaulow.scrib.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.CRC32

class SavedNoteTest {
  @get:Rule
  val tmp = TemporaryFolder()

  private val note by lazy { File(tmp.root, "scrib.txt") }
  private val history by lazy { File(tmp.root, "scrib.undo") }
  private val oldJson by lazy { File(tmp.root, "scrib.undo.json") }
  private val savedNote by lazy { SavedNote(tmp.root) }

  private fun historyOf(
    vararg texts: String,
    index: Int = texts.lastIndex,
  ) = UndoHistory(texts.map { Snapshot(it, 1, 2) }, index)

  private fun writeOldJson(
    vararg texts: String,
    index: Int = texts.lastIndex,
  ) {
    val entries = texts.joinToString(",") { """{"text":"$it","cursorStart":1,"cursorEnd":2}""" }
    oldJson.writeText("""{"entries":[$entries],"index":$index}""")
  }

  private fun SavedNote.Loaded.contents() = history.contents()

  /** The history cannot be read, so all there is is the note. */
  private fun assertOnlyNote(message: String) {
    val loaded = savedNote.load()
    assertEquals(message, listOf(note.readText()), loaded.contents().texts)
    assertTrue(message, loaded.needsSave)
  }

  @Test
  fun `without files there is an empty note to save`() {
    val loaded = savedNote.load()
    assertEquals(Contents(listOf(Snapshot("", 0, 0)), 0), loaded.contents())
    assertTrue(loaded.needsSave)
  }

  @Test
  fun `save and load roundtrip preserves all fields`() {
    val saved = Contents(listOf(Snapshot("bl\u00E5b\u00E6r", 3, 3), Snapshot("hello world", 11, 4)), 0)
    savedNote.save(UndoHistory(saved.steps, saved.undos))
    assertEquals("bl\u00E5b\u00E6r", note.readText())
    assertEquals(setOf("scrib.txt", "scrib.undo"), tmp.root.list()!!.toSet())
    val loaded = savedNote.load()
    assertEquals(saved, loaded.contents())
    assertFalse(loaded.needsSave)
  }

  @Test
  fun `short, long, wide and incompressible texts survive a roundtrip`() {
    val noise = String(CharArray(5_000) { (it * 7919 % 65_536).toChar() })
    val long = "\uD83D\uDE00\u00E5\n\"\u201D".repeat(20_000)
    val saved = historyOf("", "a", long, "x$long", "", noise, "$noise!", "\uD83D", "\uD83D\uDE00", "\uD83D\uDE01", long)
    savedNote.save(saved)
    assertEquals(saved.contents(), savedNote.load().contents())
  }

  @Test
  fun `a small edit in a long note adds little to the file`() {
    val long = (1..20_000).joinToString(" ")
    savedNote.save(historyOf(long))
    val before = history.length()
    savedNote.save(historyOf(*Array(100) { long + "!".repeat(it) }))
    assertTrue(history.length() - before < 100 * 30)
  }

  @Test
  fun `the format of the history does not change by accident`() {
    savedNote.save(historyOf("ab", "abc", index = 0))
    val expected =
      ByteBuffer
        .allocate(70)
        .putInt(0x53637201) // format
        .putInt(0) // index
        .putInt(2) // entries
    for (n in listOf(0, -1, 1, 2, 2, 4)) expected.putInt(n) // start, removed, cursor, length, bytes
    expected.putChar('a').putChar('b')
    for (n in listOf(2, 0, 1, 2, 1, 2)) expected.putInt(n)
    expected.putChar('c')
    val body = expected.array().copyOf(expected.position())
    val checksum = CRC32().apply { update(body) }.value
    assertEquals((body + ByteBuffer.allocate(8).putLong(checksum).array()).toList(), history.readBytes().toList())
    assertEquals("ab", note.readText())
  }

  @Test
  fun `a history cut at any point is unreadable`() {
    savedNote.save(historyOf("one", "one two", "x".repeat(500)))
    val whole = history.readBytes()
    for (size in whole.indices) {
      history.writeBytes(whole.copyOf(size))
      assertOnlyNote("cut at $size")
    }
    history.writeBytes(whole + 0)
    assertOnlyNote("with an extra byte")
    history.delete()
    assertOnlyNote("missing")
  }

  @Test
  fun `a history with any byte changed is unreadable`() {
    savedNote.save(historyOf("one", "one two", "x".repeat(500)))
    val whole = history.readBytes()
    for (i in whole.indices) {
      for (change in listOf(1, 0x80, 0xFF)) {
        history.writeBytes(whole.copyOf().also { it[i] = (it[i].toInt() xor change).toByte() })
        assertOnlyNote("byte $i")
      }
    }
  }

  @Test
  fun `a history with numbers that do not add up is unreadable, even with a valid checksum`() {
    note.writeText("abab")

    fun load(
      vararg numbers: Int,
      format: Int = 0x53637201,
    ): List<String> {
      val body = ByteBuffer.allocate(4 + numbers.size * 4).putInt(format)
      numbers.forEach(body::putInt)
      val checksum = CRC32().apply { update(body.array()) }.value
      history.writeBytes(body.array() + ByteBuffer.allocate(8).putLong(checksum).array())
      return savedNote.load().contents().texts
    }
    // Index, count, then start, removed, cursor, length, bytes and data per entry.
    val ab = 'a'.code shl 16 or 'b'.code
    val first = intArrayOf(0, -1, 0, 0, 2, 4, ab)
    assertEquals(listOf("ab", "abab"), load(1, 2, *first, 2, 0, 0, 0, 2, 4, ab))
    val unreadable = listOf("abab")
    assertEquals("format", unreadable, load(0, 1, *first, format = 0x53637202))
    assertEquals("no entries", unreadable, load(0, 0))
    assertEquals("negative count", unreadable, load(0, -1))
    assertEquals("huge count", unreadable, load(0, Int.MAX_VALUE, *first))
    assertEquals("index", unreadable, load(1, 1, *first))
    assertEquals("negative index", unreadable, load(-1, 1, *first))
    assertEquals("edit without a text", unreadable, load(0, 1, 0, 0, 0, 0, 2, 4, ab))
    for (bad in listOf(
      intArrayOf(3, 0, 0, 0, 2, 4, ab), // start past the end
      intArrayOf(-1, 0, 0, 0, 2, 4, ab),
      intArrayOf(1, 2, 0, 0, 2, 4, ab), // removes past the end
      intArrayOf(1, Int.MAX_VALUE, 0, 0, 2, 4, ab),
      intArrayOf(0, -2, 0, 0, 2, 4, ab),
      intArrayOf(1, -1, 0, 0, 2, 4, ab), // whole, but not from the start
      intArrayOf(0, 0, 0, 0, -1, 4, ab),
      intArrayOf(0, 0, 0, 0, Int.MAX_VALUE, 4, ab),
      intArrayOf(0, 0, 0, 0, 1, 4, ab), // more bytes than characters
      intArrayOf(0, 0, 0, 0, 2, -4, ab),
      intArrayOf(0, 0, 0, 0, Int.MAX_VALUE, Int.MAX_VALUE, ab),
      intArrayOf(0, 0, 0, 0, 3, 4, ab), // not deflated data
    )) {
      assertEquals(bad.joinToString(), unreadable, load(1, 2, *first, *bad))
    }
  }

  @Test
  fun `a history without its note is used as it is`() {
    savedNote.save(historyOf("a", "b", "c", index = 1))
    note.delete()
    assertEquals(historyOf("a", "b", "c", index = 1).contents(), savedNote.load().contents())
  }

  @Test
  fun `a newer note is a step of its own, also in a full history`() {
    val texts = List(100) { "text $it" }
    savedNote.save(historyOf(*texts.toTypedArray()))
    note.writeText("newer")
    val loaded = savedNote.load()
    assertEquals(texts.drop(1) + "newer", loaded.contents().texts)
    assertTrue(loaded.needsSave)
  }

  @Test
  fun `half a surrogate pair does not make note and history differ`() {
    val saved = historyOf("a", "\uD83D", "b", index = 1)
    savedNote.save(saved)
    assertEquals("?", note.readText())
    val loaded = savedNote.load()
    assertEquals(saved.contents(), loaded.contents())
    assertFalse(loaded.needsSave)
  }

  @Test
  fun `a note that cannot be saved leaves the history as it was`() {
    savedNote.save(historyOf("a", "b"))
    File(tmp.root, "scrib.txt.tmp").mkdir() // in the way of the temp file
    assertTrue(runCatching { savedNote.save(historyOf("a", "b", "c")) }.isFailure)
    val loaded = savedNote.load()
    assertEquals(historyOf("a", "b").contents(), loaded.contents())
    assertFalse(loaded.needsSave)
  }

  @Test
  fun `a history that cannot be saved still saves the note, and keeps the last good history`() {
    val writeOld = listOf({ savedNote.save(historyOf("a", "b")) }, { writeOldJson("a", "b") })
    for (write in writeOld) {
      write()
      File(tmp.root, "scrib.undo.tmp").mkdir() // in the way of the temp file
      assertTrue(runCatching { savedNote.save(historyOf("a", "b", "c", "d")) }.isFailure)
      assertEquals("d", note.readText())
      assertEquals(listOf("a", "b", "d"), savedNote.load().contents().texts)
      history.delete()
    }
  }

  @Test
  fun `reads the old json file and replaces it on save`() {
    val half = File(tmp.root, "scrib.undo.json.tmp").also { it.writeText("old text") }
    note.writeText("bl\u00E5b\u00E6r \uD83D\uDE00")
    writeOldJson("line \\\"1\\\"\\n", "bl\u00E5b\u00E6r \uD83D\uDE00", "", index = 1)
    val expected = historyOf("line \"1\"\n", "bl\u00E5b\u00E6r \uD83D\uDE00", "", index = 1).contents()
    val loaded = savedNote.load()
    assertEquals(expected, loaded.contents())
    assertTrue(loaded.needsSave)
    assertTrue("loading must not touch it", oldJson.exists() && half.exists())
    savedNote.save(loaded.history)
    assertEquals(setOf("scrib.txt", "scrib.undo"), tmp.root.list()!!.toSet())
    assertEquals(expected, savedNote.load().contents())
  }

  @Test
  fun `half an old json file is removed by the next save`() {
    savedNote.save(historyOf("a"))
    File(tmp.root, "scrib.undo.json.tmp").writeText("old text")
    val loaded = savedNote.load()
    assertTrue(loaded.needsSave)
    savedNote.save(loaded.history)
    assertFalse(savedNote.load().needsSave)
  }

  @Test
  fun `an old json file that cannot be read is ignored`() {
    note.writeText("note")
    val whole = """{"entries":[{"text":"hi","cursorStart":2,"cursorEnd":2,"future":"x"}],"index":7}"""
    oldJson.writeText(whole)
    assertEquals("the index is kept in range", listOf("hi", "note"), savedNote.load().contents().texts)
    for (size in whole.indices) {
      oldJson.writeText(whole.take(size))
      assertOnlyNote("cut at $size")
    }
    oldJson.writeText("""{"entries":[],"index":0}""")
    assertOnlyNote("no entries")
    savedNote.save(historyOf("a", "new"))
    oldJson.writeText("not json {{{")
    assertEquals(historyOf("a", "new").contents(), savedNote.load().contents())
  }

  @Test
  fun `with both files present the one that ends at the note is used`() {
    savedNote.save(historyOf("a", "new"))
    writeOldJson("b", "old")
    assertEquals(historyOf("a", "new").contents(), savedNote.load().contents())
    // As after a downgrade to v0.3.0.
    note.writeText("old")
    assertEquals(historyOf("b", "old").contents(), savedNote.load().contents())
    note.writeText("newer than both")
    assertEquals(listOf("b", "old", "newer than both"), savedNote.load().contents().texts)
  }

  /**
   * Runs [change] on [before], then replays its save with a kill at every step. The note must be the
   * old or the new one, and the history must be the old or the new one, or the old one plus the note.
   */
  private fun assertSurvivesKills(
    before: () -> Unit,
    change: UndoHistory.() -> Unit,
  ) {
    fun files() = tmp.root.listFiles()!!.associate { it.name to it.readBytes() }

    fun restore(files: Map<String, ByteArray>) {
      tmp.root.listFiles()!!.forEach { it.delete() }
      files.forEach { (name, bytes) -> File(tmp.root, name).writeBytes(bytes) }
    }

    fun load() = savedNote.load().history.let { it.current.text to it.contents().texts }
    restore(emptyMap())
    before()
    val old = files()
    val (oldNote, oldTexts) = load()
    savedNote.save(savedNote.load().history.apply(change))
    val new = files()
    val (newNote, newTexts) = load()

    val kills = mutableListOf(old)

    fun replace(name: String) {
      val bytes = new.getValue(name)
      for (size in listOf(0, bytes.size / 2, bytes.size)) kills += kills.last() + ("$name.tmp" to bytes.copyOf(size))
      kills += kills.last() - "$name.tmp" + (name to bytes)
    }
    replace("scrib.txt")
    replace("scrib.undo")
    kills += kills.last() - "scrib.undo.json"
    kills.forEachIndexed { i, files ->
      restore(files)
      val (note, texts) = load()
      assertEquals("kill $i", if (files["scrib.txt"].contentEquals(old["scrib.txt"])) oldNote else newNote, note)
      assertTrue("kill $i: $texts", texts in listOf(oldTexts, newTexts, oldTexts + note))
    }
    assertEquals(new.keys, kills.last().keys)
  }

  private val savedByThisVersion = { savedNote.save(historyOf("", "first", "second")) }

  private val savedByOldVersion = {
    note.writeText("second")
    writeOldJson("", "first", "second")
  }

  @Test
  fun `a kill while saving an edit loses nothing saved before`() {
    val edit: UndoHistory.() -> Unit = { add(Snapshot("third", 0, 0)) }
    assertSurvivesKills(savedByThisVersion, edit)
    assertSurvivesKills(savedByOldVersion, edit)
  }

  @Test
  fun `a kill while saving an undo or redo loses nothing`() {
    assertSurvivesKills(savedByThisVersion) { undo() }
    assertSurvivesKills(savedByOldVersion) { undo() }
    assertSurvivesKills({ savedNote.save(historyOf("", "first", "second", index = 1)) }) { redo() }
  }

  @Test
  fun `a kill while converting or clearing the history loses nothing else`() {
    assertSurvivesKills(savedByOldVersion) {}
    assertSurvivesKills(savedByOldVersion) { clear() }
    assertSurvivesKills(savedByThisVersion) { clear() }
  }
}
