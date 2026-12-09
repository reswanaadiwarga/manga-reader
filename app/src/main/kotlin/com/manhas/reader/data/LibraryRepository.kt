package com.manhas.reader.data

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.manhas.reader.util.NaturalOrder

/**
 * One child of a library folder.
 *
 * [size] and [lastModified] identify the document's content version; a
 * thumbnail cache key uses them so an edited chapter is not shown with an old
 * preview. Providers may not report them, hence the negative/zero defaults.
 */
data class LibraryEntry(
  val uri: Uri,
  val documentId: String,
  val name: String,
  val isDirectory: Boolean,
  val size: Long = -1L,
  val lastModified: Long = 0L,
)

class LibraryRepository(private val resolver: ContentResolver) {

  fun rootDocumentId(treeUri: Uri): String = DocumentsContract.getTreeDocumentId(treeUri)

  fun folderDisplayName(treeUri: Uri, documentId: String): String {
    val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
    resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { cursor ->
      if (cursor.moveToFirst() && !cursor.isNull(0)) return cursor.getString(0)
    }
    return "Library"
  }

  fun list(treeUri: Uri, documentId: String): List<LibraryEntry> {
    val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId)
    val entries = mutableListOf<LibraryEntry>()
    resolver.query(childrenUri, PROJECTION, null, null, null)?.use { cursor ->
      val idColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
      val nameColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
      val mimeColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
      val sizeColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
      val modifiedColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
      while (cursor.moveToNext()) {
        val id = cursor.getString(idColumn) ?: continue
        val name = cursor.getString(nameColumn) ?: continue
        val mime = cursor.getString(mimeColumn)
        val isDirectory = mime == DocumentsContract.Document.MIME_TYPE_DIR
        if (!isDirectory && !DocumentFormats.isLibraryDocument(name, mime)) continue
        entries += LibraryEntry(
          uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id),
          documentId = id,
          name = name,
          isDirectory = isDirectory,
          size = cursor.optionalLong(sizeColumn, -1L),
          lastModified = cursor.optionalLong(modifiedColumn, 0L),
        )
      }
    }
    return entries.sortedWith(ENTRY_ORDER)
  }

  /** Lists the readable documents in [documentId], without folders. */
  fun listDocuments(treeUri: Uri, documentId: String): List<LibraryEntry> =
    list(treeUri, documentId).filter { !it.isDirectory }

  /**
   * Lists [documentId]'s children as pure [SearchNode]s for the recursive search
   * index. Unlike [list] this keeps the URI as a string so the index builder has
   * no Android dependency; unsupported documents are still filtered out so
   * search results stay PDF/CBZ/ZIP only.
   *
   * Throws if the provider query fails, which the index treats as fatal for the
   * root and skippable for a child folder.
   */
  fun searchNodes(treeUri: Uri, documentId: String): List<SearchNode> {
    val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId)
    val nodes = mutableListOf<SearchNode>()
    val cursor = resolver.query(childrenUri, PROJECTION, null, null, null)
      ?: throw IllegalStateException("Cannot list folder for search")
    cursor.use {
      val idColumn = it.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
      val nameColumn = it.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
      val mimeColumn = it.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
      while (it.moveToNext()) {
        val id = it.getString(idColumn) ?: continue
        val name = it.getString(nameColumn) ?: continue
        val mime = it.getString(mimeColumn)
        val isDirectory = mime == DocumentsContract.Document.MIME_TYPE_DIR
        if (!isDirectory && !DocumentFormats.isLibraryDocument(name, mime)) continue
        nodes += SearchNode(
          documentId = id,
          name = name,
          isDirectory = isDirectory,
          uriString = DocumentsContract.buildDocumentUriUsingTree(treeUri, id).toString(),
        )
      }
    }
    return nodes
  }

  fun documentSize(uri: Uri): Long {
    resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
      if (cursor.moveToFirst() && !cursor.isNull(0)) return cursor.getLong(0)
    }
    return -1L
  }

  private companion object {
    val PROJECTION = arrayOf(
      DocumentsContract.Document.COLUMN_DOCUMENT_ID,
      DocumentsContract.Document.COLUMN_DISPLAY_NAME,
      DocumentsContract.Document.COLUMN_MIME_TYPE,
      DocumentsContract.Document.COLUMN_SIZE,
      DocumentsContract.Document.COLUMN_LAST_MODIFIED,
    )

    val ENTRY_ORDER: Comparator<LibraryEntry> =
      compareBy<LibraryEntry> { !it.isDirectory }
        .thenComparator { a, b -> NaturalOrder.compare(a.name, b.name) }
  }
}

/** Reads an optional numeric column; providers may omit it or return null. */
private fun android.database.Cursor.optionalLong(column: Int, fallback: Long): Long =
  if (column >= 0 && !isNull(column)) getLong(column) else fallback
