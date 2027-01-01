package dev.thaulow.scrib.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.CRC32

class UndoStackRepositoryTest {
  @get:Rule
  val tmp = TemporaryFolder()

  private val file by lazy { File(tmp.root, "undo") }
  private val legacyFile by lazy { File(tmp.root, "undo.json") }
  private val repo by lazy { UndoStackRepository(file) }

  private fun stackOf(
    vararg texts: String,
    index: Int = texts.lastIndex,
  ) = UndoHistory(texts.map { Snapshot(it, 1, 2) }, index)

  private fun writeLegacy(
    vararg texts: String,
    index: Int = texts.lastIndex,
  ) {
    val entries = texts.joinToString(",") { """{"text":"$it","cursorStart":1,"cursorEnd":2}""" }
    legacyFile.writeText("""{"entries":[$entries],"index":$index}""")
  }

  @Test
  fun `load returns null when no file exists`() {
    assertNull(repo.load("note"))
  }

  @Test
  fun `save and load roundtrip preserves all fields`() {
    val saved = Contents(listOf(Snapshot("hello", 3, 3), Snapshot("hello world", 11, 4)), 0)
    repo.save(UndoHistory(saved.steps, saved.undos))
    assertEquals(saved, repo.load("hello")?.contents())
  }

  @Test
  fun `short, long, wide and incompressible texts survive a roundtrip`() {
    val noise = String(CharArray(5_000) { (it * 7919 % 65_536).toChar() })
    val long = "\uD83D\uDE00\u00E5\n\"\u201D".repeat(20_000)
    val history = stackOf("", "a", long, "x$long", "", noise, "$noise!", "\uD83D", "\uD83D\uDE00", "\uD83D\uDE01", long)
    repo.save(history)
    assertEquals(history.contents(), repo.load(long)?.contents())
  }

  @Test
  fun `a small edit in a long note adds little to the file`() {
    val note = (1..20_000).joinToString(" ")
    repo.save(stackOf(note))
    val before = file.length()
    repo.save(stackOf(*Array(100) { note + "!".repeat(it) }))
    assertTrue(file.length() - before < 100 * 30)
  }

  @Test
  fun `the format does not change by accident`() {
    repo.save(stackOf("ab", "abc", index = 0))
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
    assertEquals((body + ByteBuffer.allocate(8).putLong(checksum).array()).toList(), file.readBytes().toList())
  }

  @Test
  fun `load returns null for a file cut at any point`() {
    repo.save(stackOf("one", "one two", "x".repeat(500)))
    val whole = file.readBytes()
    for (size in whole.indices) {
      file.writeBytes(whole.copyOf(size))
      assertNull("cut at $size", repo.load(null))
    }
    file.writeBytes(whole + 0)
    assertNull("with an extra byte", repo.load(null))
  }

  @Test
  fun `load returns null when any byte is changed`() {
    repo.save(stackOf("one", "one two", "x".repeat(500)))
    val whole = file.readBytes()
    for (i in whole.indices) {
      for (change in listOf(1, 0x80, 0xFF)) {
        file.writeBytes(whole.copyOf().also { it[i] = (it[i].toInt() xor change).toByte() })
        assertNull("byte $i", repo.load(null))
      }
    }
  }

  @Test
  fun `load returns null for numbers that do not add up, even with a valid checksum`() {
    fun load(
      vararg numbers: Int,
      format: Int = 0x53637201,
    ): UndoHistory? {
      val body = ByteBuffer.allocate(4 + numbers.size * 4).putInt(format)
      numbers.forEach(body::putInt)
      val checksum = CRC32().apply { update(body.array()) }.value
      file.writeBytes(body.array() + ByteBuffer.allocate(8).putLong(checksum).array())
      return repo.load(null)
    }
    // Index, count, then start, removed, cursor, length, bytes and data per entry.
    val ab = 'a'.code shl 16 or 'b'.code
    val first = intArrayOf(0, -1, 0, 0, 2, 4, ab)
    assertEquals("abab", load(1, 2, *first, 2, 0, 0, 0, 2, 4, ab)?.current?.text)
    assertNull("format", load(0, 1, *first, format = 0x53637202))
    assertNull("no entries", load(0, 0))
    assertNull("negative count", load(0, -1))
    assertNull("huge count", load(0, Int.MAX_VALUE, *first))
    assertNull("index", load(1, 1, *first))
    assertNull("negative index", load(-1, 1, *first))
    assertNull("edit without a text", load(0, 1, 0, 0, 0, 0, 2, 4, ab))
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
      assertNull(bad.joinToString(), load(1, 2, *first, *bad))
    }
  }

  @Test
  fun `reads the old json file and replaces it on save`() {
    val half = File(tmp.root, "undo.json.tmp").also { it.writeText("old text") }
    writeLegacy("line \\\"1\\\"\\n", "bl\u00E5b\u00E6r \uD83D\uDE00", "", index = 1)
    val expected = stackOf("line \"1\"\n", "bl\u00E5b\u00E6r \uD83D\uDE00", "", index = 1).contents()
    assertTrue(repo.hasLegacyFiles())
    val history = repo.load("bl\u00E5b\u00E6r \uD83D\uDE00")!!
    assertEquals(expected, history.contents())
    assertTrue("loading must not touch it", legacyFile.exists())
    repo.save(history)
    assertFalse(legacyFile.exists() || half.exists() || repo.hasLegacyFiles())
    assertEquals(expected, repo.load(null)?.contents())
  }

  @Test
  fun `an old json file that cannot be read is ignored`() {
    val whole = """{"entries":[{"text":"hi","cursorStart":2,"cursorEnd":2,"future":"x"}],"index":7}"""
    legacyFile.writeText(whole)
    assertEquals("the index is kept in range", Contents(listOf(Snapshot("hi", 2, 2)), 0), repo.load(null)?.contents())
    for (size in whole.indices) {
      legacyFile.writeText(whole.take(size))
      assertNull("cut at $size", repo.load(null))
    }
    legacyFile.writeText("""{"entries":[],"index":0}""")
    assertNull(repo.load(null))
    repo.save(stackOf("new"))
    legacyFile.writeText("not json {{{")
    assertEquals(stackOf("new").contents(), repo.load("something else")?.contents())
  }

  @Test
  fun `with both files present the one that ends at the note is used`() {
    repo.save(stackOf("a", "new"))
    writeLegacy("a", "old")
    assertEquals(stackOf("a", "new").contents(), repo.load("new")?.contents())
    assertEquals(stackOf("a", "old").contents(), repo.load("old")?.contents())
  }

  @Test
  fun `a failed save keeps both the old json and the last good file`() {
    writeLegacy("old")
    File(tmp.root, "undo.tmp").mkdir() // in the way of the temp file
    assertTrue(runCatching { repo.save(stackOf("new")) }.isFailure)
    assertEquals(stackOf("old").contents(), repo.load("old")?.contents())
  }
}
