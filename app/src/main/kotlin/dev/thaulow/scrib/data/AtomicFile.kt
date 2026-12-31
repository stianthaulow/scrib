package dev.thaulow.scrib.data

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

fun File.writeAtomically(text: String) = writeAtomically { it.writeText(text, Charsets.UTF_8) }

/** [write] gets a temp file to fill, which then replaces this one. */
fun File.writeAtomically(write: (File) -> Unit) {
  val parent = parentFile ?: error("File has no parent: $path")
  parent.mkdirs()
  val tmp = File(parent, "$name.tmp")
  try {
    write(tmp)
    RandomAccessFile(tmp, "rws").use { it.fd.sync() }
    // rename(2) on Android: atomic, and replaces the target. java.nio.file.Files needs API 26.
    if (!tmp.renameTo(this)) throw IOException("Could not rename $tmp to $path")
  } catch (e: Exception) {
    tmp.delete()
    throw e
  }
}
