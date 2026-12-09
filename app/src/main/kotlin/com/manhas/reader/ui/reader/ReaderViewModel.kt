package com.manhas.reader.ui.reader

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.util.LruCache
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.manhas.reader.data.ArchiveSession
import com.manhas.reader.data.DocumentBackend
import com.manhas.reader.data.DocumentFormats
import com.manhas.reader.data.DocumentSession
import com.manhas.reader.data.LastReadStore
import com.manhas.reader.data.LibraryEntry
import com.manhas.reader.data.LibraryRepository
import com.manhas.reader.data.MuPdfSession
import com.manhas.reader.data.ProgressStore
import com.manhas.reader.data.ReadingStateStore
import com.manhas.reader.data.ReaderRenderLimits
import com.manhas.reader.data.RotationSettings
import com.manhas.reader.data.RotationStore
import com.manhas.reader.util.PageRotation
import java.io.File
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

data class ReaderUiState(
  val title: String = "",
  val loading: Boolean = true,
  val error: String? = null,
  val pageRatios: List<Float> = emptyList(),
  val pageRotations: List<Int> = emptyList(),
  val rotationRevision: Int = 0,
  val previousTitle: String? = null,
  val nextTitle: String? = null,
  val initialPage: Int = 0,
  val documentToken: Int = 0,
)

/**
 * Stable identity of one high-resolution band bitmap.
 *
 * Equal keys mean the same document, page, render width, rotation and band
 * slice, so a cached bitmap can be reused. [rotation] is normalized so 0 and
 * 360 degrees share an entry, and the fractions use [Float.toString] so a
 * value that survives recomposition maps back to the same key.
 */
internal fun tileCacheKey(
  documentKey: String,
  pageIndex: Int,
  widthPx: Int,
  rotation: Int,
  topFraction: Float,
  heightFraction: Float,
): String = buildString {
  append(documentKey)
  append('|')
  append(pageIndex)
  append('|')
  append(widthPx)
  append('|')
  append(PageRotation.normalize(rotation))
  append('|')
  append(topFraction)
  append('|')
  append(heightFraction)
}

class ReaderViewModel(private val app: Application) : ViewModel() {
  private val repository = LibraryRepository(app.contentResolver)
  private val renderBudget = ReaderRenderBudget.create(app)
  private val pdfSession = MuPdfSession(
    app.contentResolver,
    renderBudget.pagePixels.toLong(),
    ReaderRenderLimits.MAX_PAGE_DIMENSION,
  )
  private val archiveSession = ArchiveSession(
    resolver = app.contentResolver,
    cacheDir = File(app.cacheDir, "archives"),
    maxPagePixels = renderBudget.pagePixels.toLong(),
    maxPageDimension = ReaderRenderLimits.MAX_PAGE_DIMENSION,
  )
  // Read from IO while a band prefetch is running; the writes happen on main.
  @Volatile private var activeSession: DocumentSession? = null
  private val progressStore = ProgressStore.get(app)
  private val readingStateStore = ReadingStateStore(app)
  private val lastReadStore = LastReadStore(app)
  private val rotationStore = RotationStore(app)
  private val _uiState = MutableStateFlow(ReaderUiState())
  val uiState: StateFlow<ReaderUiState> = _uiState.asStateFlow()

  private var treeUri: Uri? = null
  private var folderDocumentId: String = ""
  private var currentDocumentId: String = ""
  @Volatile private var currentDocumentKey: String = ""
  private var siblings: List<LibraryEntry> = emptyList()
  private var openJob: Job? = null
  private var started = false
  private var lastVisiblePage = 0
  private var documentRotation = 0
  private var pageOverrides: Map<Int, Int> = emptyMap()

  private val cache = object : LruCache<String, Bitmap>(cacheSizeBytes()) {
    override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
  }

  /**
   * One-slot cache for the band prefetched below the viewport. The visible
   * band is held by the reader UI, so replacing this entry never pulls pixels
   * out from under a displayed tile.
   */
  private val tileCache = object : LruCache<String, Bitmap>(renderBudget.tileBytes) {
    override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
  }

  /** Band renders in progress, keyed like [tileCache], so callers share one. */
  private val inFlightBands = HashMap<String, Deferred<Bitmap?>>()
  private val bandLock = Any()

  /**
   * Incremented on every [clearTileCache]; renders started under an older
   * generation must not write their result into the fresh cache.
   */
  private var bandGeneration = 0

  private var prefetchJob: Job? = null

  fun start(
    documentUri: String,
    documentId: String,
    folderTreeUri: String,
    folderDocumentId: String,
    title: String,
  ) {
    if (started) return
    started = true
    treeUri = Uri.parse(folderTreeUri)
    this.folderDocumentId = folderDocumentId
    open(documentUri, documentId, title, resume = true)
  }

  fun openNext() {
    val index = siblings.indexOfFirst { it.documentId == currentDocumentId }
    if (index < 0) return
    val next = siblings.getOrNull(index + 1) ?: return
    open(next.uri.toString(), next.documentId, next.name, resume = false)
  }

  fun openPrevious() {
    val index = siblings.indexOfFirst { it.documentId == currentDocumentId }
    if (index <= 0) return
    val previous = siblings.getOrNull(index - 1) ?: return
    open(previous.uri.toString(), previous.documentId, previous.name, resume = false)
  }

  fun retry() {
    if (currentDocumentKey.isEmpty()) return
    open(currentDocumentKey, currentDocumentId, _uiState.value.title, resume = true)
  }

  fun onPageVisible(page: Int) {
    lastVisiblePage = page.coerceAtLeast(0)
  }

  /**
   * Marks the current document finished once its last page is visible.
   *
   * The flag is persisted immediately and is sticky: scrolling back does not
   * clear it, and only the library's reset actions can. No-op until a document
   * with pages is open.
   */
  fun markCurrentDocumentFinished() {
    val key = currentDocumentKey
    if (key.isEmpty() || _uiState.value.pageRatios.isEmpty()) return
    if (readingStateStore.load(key).finished) return
    readingStateStore.markFinished(key)
  }

  /**
   * Advances [page] by one clockwise quarter turn and stores the result as a
   * per-page override. No-op until the document has page ratios.
   */
  fun rotateCurrentPage(page: Int) {
    val state = _uiState.value
    if (page !in state.pageRotations.indices) return
    val next = PageRotation.next(state.pageRotations[page])
    pageOverrides = if (next == documentRotation) {
      pageOverrides - page
    } else {
      pageOverrides + (page to next)
    }
    persistRotation()
    publishRotation()
  }

  /**
   * Advances the document default by one clockwise quarter turn relative to
   * [page]'s applied rotation, then drops every page override.
   */
  fun rotateAllPages(page: Int) {
    val state = _uiState.value
    if (state.pageRatios.isEmpty()) return
    val applied = state.pageRotations.getOrNull(page) ?: documentRotation
    documentRotation = PageRotation.next(applied)
    pageOverrides = emptyMap()
    persistRotation()
    publishRotation()
  }

  /** Restores the unrotated document default and clears page overrides. */
  fun resetRotation() {
    documentRotation = 0
    pageOverrides = emptyMap()
    persistRotation()
    publishRotation()
  }

  private fun persistRotation() {
    val key = currentDocumentKey
    if (key.isEmpty()) return
    rotationStore.save(key, RotationSettings(documentRotation, pageOverrides))
  }

  private fun publishRotation() {
    val state = _uiState.value
    if (state.pageRatios.isEmpty()) return
    clearTileCache()
    val rotations = state.pageRatios.indices.map { index ->
      PageRotation.applied(pageOverrides[index], documentRotation)
    }
    _uiState.value = state.copy(
      pageRotations = rotations,
      rotationRevision = state.rotationRevision + 1,
    )
  }

  fun saveProgressNow() {
    val key = currentDocumentKey
    val ratios = _uiState.value.pageRatios
    if (key.isEmpty() || ratios.isEmpty()) return
    progressStore.save(key, lastVisiblePage.coerceIn(0, ratios.lastIndex))
  }

  suspend fun renderPage(pageIndex: Int, widthPx: Int, rotation: Int): Bitmap? {
    val normalized = PageRotation.normalize(rotation)
    val cacheKey = "$currentDocumentKey:$pageIndex:$widthPx:$normalized"
    cache.get(cacheKey)?.let { return it }
    val bitmap = activeSession?.render(pageIndex, widthPx, normalized) ?: return null
    cache.put(cacheKey, bitmap)
    return bitmap
  }

  /**
   * Renders the vertical band of [pageIndex] that starts at [topFraction] and
   * spans [heightFraction] of the page at [widthPx].
   *
   * Results live in a one-slot tile cache, and concurrent requests for the
   * same band share one in-flight render. The visible tile and a prefetched
   * tile therefore never encode the same band twice. Returns null when the
   * backend cannot tile.
   *
   * A cached bitmap is never recycled when evicted: the reader UI may still be
   * drawing it.
   */
  suspend fun renderBand(
    pageIndex: Int,
    widthPx: Int,
    rotation: Int,
    topFraction: Float,
    heightFraction: Float,
  ): Bitmap? {
    val normalizedRotation = PageRotation.normalize(rotation)
    val key = tileCacheKey(
      documentKey = currentDocumentKey,
      pageIndex = pageIndex,
      widthPx = widthPx,
      rotation = normalizedRotation,
      topFraction = topFraction,
      heightFraction = heightFraction,
    )
    tileCache.get(key)?.let { return it }
    val deferred = synchronized(bandLock) {
      // Re-check under the lock: a render that finished between the fast-path
      // lookup and here has already cached its tile and left the in-flight
      // map, and must not be started again.
      val inFlight = inFlightBands[key]
      if (inFlight != null) {
        inFlight
      } else {
        val cached = tileCache.get(key)
        if (cached != null) return cached
        startBandRender(
          key = key,
          pageIndex = pageIndex,
          widthPx = widthPx,
          rotation = normalizedRotation,
          topFraction = topFraction,
          heightFraction = heightFraction,
        )
      }
    }
    return deferred.await()
  }

  /**
   * Renders the band one viewport below the visible one in the background.
   *
   * The caller guarantees the band belongs to the current page. Cached and
   * in-flight bands are ignored, and the previous prefetch is cancelled, so
   * rapid scrolling keeps at most one prefetch job alive. The render itself
   * runs in [viewModelScope] rather than the caller's scope, so it outlives
   * the page composable and can still populate the cache; the job only writes
   * the tile cache and never touches UI state.
   */
  fun prefetchBand(
    pageIndex: Int,
    widthPx: Int,
    rotation: Int,
    topFraction: Float,
    heightFraction: Float,
  ) {
    if (activeSession == null) return
    val normalizedRotation = PageRotation.normalize(rotation)
    val key = tileCacheKey(
      documentKey = currentDocumentKey,
      pageIndex = pageIndex,
      widthPx = widthPx,
      rotation = normalizedRotation,
      topFraction = topFraction,
      heightFraction = heightFraction,
    )
    if (tileCache.get(key) != null) return
    synchronized(bandLock) {
      if (inFlightBands.containsKey(key)) return
    }
    prefetchJob?.cancel()
    prefetchJob = viewModelScope.launch(Dispatchers.IO) {
      renderBand(pageIndex, widthPx, normalizedRotation, topFraction, heightFraction)
    }
  }

  /**
   * Starts the shared background render for [key] and records it as in flight.
   *
   * Captures the session, document key and cache generation at launch so a
   * document change or cache clear during the render cannot store a stale
   * tile. Callers must hold [bandLock] so two coroutines cannot start
   * duplicate renders.
   */
  private fun startBandRender(
    key: String,
    pageIndex: Int,
    widthPx: Int,
    rotation: Int,
    topFraction: Float,
    heightFraction: Float,
  ): Deferred<Bitmap?> {
    val session = activeSession
    val documentKey = currentDocumentKey
    val generation = bandGeneration
    val deferred = viewModelScope.async(Dispatchers.IO) {
      val bitmap = session?.renderBand(pageIndex, widthPx, rotation, topFraction, heightFraction)
      if (bitmap != null && currentDocumentKey == documentKey) {
        storeTile(key, bitmap, generation)
      }
      bitmap
    }
    inFlightBands[key] = deferred
    deferred.invokeOnCompletion { forgetBandRender(key, deferred) }
    return deferred
  }

  /**
   * Stores [bitmap] as the single prefetched tile if [generation] is still the
   * live cache generation.
   *
   * Evicting the previous entry keeps the cache at one band, so prefetching
   * can never grow with scroll history. Eviction only drops the cache
   * reference; bitmaps are not recycled because the UI may still draw one.
   */
  private fun storeTile(key: String, bitmap: Bitmap, generation: Int) {
    synchronized(bandLock) {
      if (generation != bandGeneration) return
      tileCache.evictAll()
      tileCache.put(key, bitmap)
    }
  }

  private fun forgetBandRender(key: String, deferred: Deferred<Bitmap?>) {
    synchronized(bandLock) {
      // Only drop our own entry: a document change clears the map and a later
      // render may have installed a new deferred under the same key.
      if (inFlightBands[key] === deferred) inFlightBands.remove(key)
    }
  }

  /**
   * Drops the prefetched tile and forgets any in-flight band renders.
   *
   * Bitmaps are not recycled: the reader may still draw a tile it obtained
   * from [renderBand]. In-flight renders are forgotten rather than cancelled;
   * the generation bump in [storeTile] stops them from repopulating the cache.
   */
  private fun clearTileCache() {
    prefetchJob?.cancel()
    prefetchJob = null
    synchronized(bandLock) {
      bandGeneration++
      tileCache.evictAll()
      inFlightBands.clear()
    }
  }

  private fun open(documentUri: String, documentId: String, title: String, resume: Boolean) {
    val tree = treeUri ?: return
    if (currentDocumentKey.isNotEmpty() && currentDocumentKey != documentUri) {
      saveProgressNow()
    }
    openJob?.cancel()
    currentDocumentId = documentId
    currentDocumentKey = documentUri
    clearTileCache()
    openJob = viewModelScope.launch {
      _uiState.value = ReaderUiState(
        title = title,
        loading = true,
        documentToken = _uiState.value.documentToken,
      )
      cache.evictAll()
      documentRotation = 0
      pageOverrides = emptyMap()
      val uri = Uri.parse(documentUri)
      val resolver = app.contentResolver
      val result = runCatching {
        val folderEntries = withContext(Dispatchers.IO) {
          repository.listDocuments(tree, folderDocumentId)
        }
        val size = withContext(Dispatchers.IO) { repository.documentSize(uri) }
        val mimeType = resolver.getType(uri)?.takeIf { it != "application/octet-stream" }
          ?: if (title.endsWith(".pdf", ignoreCase = true)) "application/pdf" else null
        val backend = DocumentFormats.backend(title, mimeType)
        val targetSession = when (backend) {
          DocumentBackend.ARCHIVE -> archiveSession
          DocumentBackend.PDF -> pdfSession
        }
        if (activeSession !== targetSession) {
          activeSession?.close()
          activeSession = targetSession
        }
        val ratios = targetSession.open(uri, size, mimeType)
        val rotation = rotationStore.load(documentUri)
        val currentIndex = folderEntries.indexOfFirst { it.documentId == documentId }
        val previous = if (currentIndex > 0) folderEntries.getOrNull(currentIndex - 1) else null
        val next = if (currentIndex >= 0) folderEntries.getOrNull(currentIndex + 1) else null
        val lastIndex = (ratios.size - 1).coerceAtLeast(0)
        val initialPage = if (resume) {
          (progressStore.pageFor(documentUri) ?: 0).coerceIn(0, lastIndex)
        } else {
          0
        }
        ReaderUiState(
          title = title,
          loading = false,
          error = null,
          pageRatios = ratios,
          pageRotations = ratios.indices.map { rotation.appliedRotation(it) },
          previousTitle = previous?.name,
          nextTitle = next?.name,
          initialPage = initialPage,
          documentToken = _uiState.value.documentToken + 1,
        ) to (folderEntries to rotation)
      }
      result.onSuccess { (state, side) ->
        val (entries, rotation) = side
        siblings = entries
        lastVisiblePage = state.initialPage
        documentRotation = rotation.documentRotation
        pageOverrides = rotation.pageOverrides
        readingStateStore.recordPageCount(documentUri, state.pageRatios.size)
        lastReadStore.record(tree.toString(), folderDocumentId, documentUri)
        _uiState.value = state
      }.onFailure { error ->
        _uiState.value = ReaderUiState(
          title = title,
          loading = false,
          error = error.message ?: "Could not open this document",
          documentToken = _uiState.value.documentToken,
        )
      }
    }
  }

  override fun onCleared() {
    saveProgressNow()
    openJob?.cancel()
    clearTileCache()
    cache.evictAll()
    runBlocking(Dispatchers.IO) {
      pdfSession.close()
      archiveSession.close()
    }
    super.onCleared()
  }

  private fun cacheSizeBytes(): Int {
    val quarterHeap = Runtime.getRuntime().maxMemory() / 4
    return quarterHeap.coerceIn(16L * 1024 * 1024, 64L * 1024 * 1024).toInt()
  }
}
