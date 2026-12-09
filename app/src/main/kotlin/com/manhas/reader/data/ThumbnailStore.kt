package com.manhas.reader.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import com.manhas.reader.util.ProgressKey
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Renders and caches first-page previews for library documents.
 *
 * Previews are written as small WebP files under `cacheDir/thumbnails`, named
 * by document hash plus size and last-modified time ([ThumbnailFiles]), so one
 * render per chapter version is enough. Rendering reuses the real document
 * backends: the first page is opened lazily ([DocumentSession.openForPreview])
 * and only the visible top slice of a tall page is decoded
 * ([DocumentSession.renderBand]) before being clipped to [ThumbnailPlan]'s
 * box.
 *
 * Calls are serialized: MuPDF is not thread-safe and one backend is active at
 * a time. [thumbnail] is safe to call from any dispatcher; [close] releases
 * the sessions.
 */
class ThumbnailStore(private val context: Context) {
  private val resolver = context.contentResolver
  private val cacheDir = File(context.cacheDir, "thumbnails")
  private val pdfSession = MuPdfSession(resolver)
  // A directory of its own: the reader's ArchiveSession prunes every other file
  // in its cache dir, so sharing one could delete a chapter the reader has open.
  private val archiveSession = ArchiveSession(
    resolver = resolver,
    cacheDir = File(context.cacheDir, "thumbnail_archives"),
  )
  private val lock = Mutex()
  private var active: DocumentSession? = null

  /** Returns a cached preview from disk, or renders and stores a new one. */
  suspend fun thumbnail(entry: LibraryEntry): Bitmap? = lock.withLock {
    if (entry.isDirectory) return@withLock null
    val target = ThumbnailFiles.targetFor(
      cacheDir = cacheDir,
      documentHash = ProgressKey.of(entry.uri.toString()),
      size = entry.size,
      lastModified = entry.lastModified,
    )
    decode(target)?.let { return@withLock it }
    withContext(Dispatchers.IO) { render(entry, target) }
  }

  /** Releases the open document and both backends. */
  suspend fun close() = lock.withLock {
    active?.close()
    active = null
    pdfSession.close()
    archiveSession.close()
  }

  private suspend fun render(entry: LibraryEntry, target: File): Bitmap? {
    val uri = entry.uri
    val mime = resolver.getType(uri)?.takeIf { it != "application/octet-stream" }
      ?: if (entry.name.endsWith(".pdf", ignoreCase = true)) "application/pdf" else null
    val session = when (DocumentFormats.backend(entry.name, mime)) {
      DocumentBackend.ARCHIVE -> archiveSession
      DocumentBackend.PDF -> pdfSession
    }
    if (active !== session) {
      active?.close()
      active = session
    }
    val ratio = session.openForPreview(uri, entry.size, mime) ?: return null
    val fraction = ThumbnailPlan.visibleFraction(ratio)
    val band = session.renderBand(0, ThumbnailPlan.WIDTH_PX, 0, 0f, fraction)
    val bitmap = band
      ?: cropTop(session.render(0, ThumbnailPlan.WIDTH_PX, 0) ?: return null, fraction)
      ?: return null
    save(bitmap, target)
    return bitmap
  }

  /**
   * Keeps the top [fraction] of [source]. Returns [source] unchanged when the
   * whole page already fits; otherwise the cropped copy is returned and the
   * source is recycled.
   */
  private fun cropTop(source: Bitmap, fraction: Float): Bitmap? {
    if (source.width <= 0 || source.height <= 0) return null
    val height = (source.height * fraction).roundToInt().coerceIn(1, source.height)
    if (height >= source.height) return source
    return try {
      val cropped = Bitmap.createBitmap(source, 0, 0, source.width, height)
      if (cropped !== source) source.recycle()
      cropped
    } catch (throwable: Throwable) {
      source.recycle()
      null
    }
  }

  private fun save(bitmap: Bitmap, target: File) {
    ThumbnailFiles.prepare(target)
    runCatching {
      target.outputStream().use { out ->
        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
          Bitmap.CompressFormat.WEBP_LOSSY
        } else {
          @Suppress("DEPRECATION")
          Bitmap.CompressFormat.WEBP
        }
        bitmap.compress(format, WEBP_QUALITY, out)
      }
    }
  }

  private fun decode(target: File): Bitmap? {
    if (!target.isFile) return null
    return runCatching {
      val options = BitmapFactory.Options().apply {
        inPreferredConfig = Bitmap.Config.ARGB_8888
      }
      BitmapFactory.decodeFile(target.path, options)
    }.getOrNull()
  }

  private companion object {
    const val WEBP_QUALITY = 80
  }
}
