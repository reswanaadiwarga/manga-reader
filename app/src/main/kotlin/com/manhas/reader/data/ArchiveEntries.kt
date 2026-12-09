package com.manhas.reader.data

import com.manhas.reader.util.NaturalOrder

/** Android-free view of one ZIP entry used by the archive page selection. */
data class ArchiveEntryName(val name: String, val isDirectory: Boolean = false)

/** Pixel dimensions reported by the image decoder for one archive entry. */
data class ArchiveImageSize(val width: Int, val height: Int)

/** One decodable archive image, ordered by its archive entry name. */
data class ArchivePage(val name: String, val width: Int, val height: Int) {
  /** Native height / width ratio used for page layout before rotation. */
  val nativeRatio: Float get() = height.toFloat() / width
}

/**
 * Pure filtering and ordering rules for comic archives.
 *
 * A page is any non-directory entry with a supported image extension whose
 * dimensions the decoder can read. macOS metadata, hidden files and other
 * formats (TIFF, CBR/RAR, text) are skipped rather than shown as blank pages.
 * Pages are natural-sorted by full entry name so multi-digit page numbers keep
 * a deterministic reading order.
 */
object ArchiveEntries {
  private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")

  fun isSupportedImage(name: String): Boolean = extension(name) in IMAGE_EXTENSIONS

  fun isIgnored(name: String): Boolean {
    val normalized = name.replace('\\', '/')
    if (normalized.startsWith("__MACOSX/", ignoreCase = true)) return true
    return normalized.substringAfterLast('/').startsWith(".")
  }

  fun buildPages(
    entries: Iterable<ArchiveEntryName>,
    sizeOf: (String) -> ArchiveImageSize?,
  ): List<ArchivePage> =
    candidates(entries)
      .mapNotNull { name ->
        val size = sizeOf(name) ?: return@mapNotNull null
        if (size.width <= 0 || size.height <= 0) {
          null
        } else {
          ArchivePage(name, size.width, size.height)
        }
      }
      .toList()

  /**
   * Returns the first decodable page in reading order, or null when the
   * archive has none. Only the entries up to that page are probed, so a
   * thumbnail does not pay for measuring every image in the archive.
   */
  fun firstPage(
    entries: Iterable<ArchiveEntryName>,
    sizeOf: (String) -> ArchiveImageSize?,
  ): ArchivePage? =
    candidates(entries).firstNotNullOfOrNull { name ->
      val size = sizeOf(name) ?: return@firstNotNullOfOrNull null
      if (size.width <= 0 || size.height <= 0) null else ArchivePage(name, size.width, size.height)
    }

  /** Supported, visible, non-directory entry names in natural reading order. */
  private fun candidates(entries: Iterable<ArchiveEntryName>): Sequence<String> =
    entries.asSequence()
      .filterNot { it.isDirectory }
      .map { it.name }
      .filter { name -> !isIgnored(name) && isSupportedImage(name) }
      .sortedWith(compareBy(NaturalOrder) { it })

  private fun extension(name: String): String =
    name.replace('\\', '/')
      .substringAfterLast('/')
      .substringAfterLast('.', "")
      .lowercase()
}
