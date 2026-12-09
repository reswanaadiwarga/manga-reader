package com.manhas.reader.data

import java.io.File

/**
 * Disk-file naming and pruning for cached chapter previews.
 *
 * A file name carries the hashed document URI plus the document's size and
 * last-modified time, so editing a chapter produces a new file instead of
 * showing a stale preview. Files for the same document with an older version
 * are deleted when the new preview is written.
 *
 * Kept independent of Android so the naming and cleanup rules are unit tested.
 */
internal object ThumbnailFiles {
  fun targetFor(
    cacheDir: File,
    documentHash: String,
    size: Long,
    lastModified: Long,
  ): File = File(cacheDir, "${documentHash}_${size}_${lastModified}.webp")

  /**
   * Creates the cache directory and removes other cached previews of the same
   * document (same hash prefix, different version). Files of other documents
   * are left alone.
   */
  fun prepare(target: File) {
    val parent = target.parentFile ?: return
    if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) return
    val prefix = "${target.name.substringBefore('_')}_"
    parent.listFiles()?.forEach { stale ->
      if (stale.isFile && stale != target && stale.name.startsWith(prefix)) {
        stale.delete()
      }
    }
  }
}
