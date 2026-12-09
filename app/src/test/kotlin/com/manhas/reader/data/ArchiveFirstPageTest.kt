package com.manhas.reader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArchiveFirstPageTest {
  @Test
  fun picksTheFirstSupportedImageInNaturalOrder() {
    val entries = listOf(
      ArchiveEntryName("page10.jpg"),
      ArchiveEntryName("page2.png"),
      ArchiveEntryName("page1.webp"),
    )

    val first = ArchiveEntries.firstPage(entries) { ArchiveImageSize(100, 150) }

    assertEquals("page1.webp", first?.name)
  }

  @Test
  fun skipsIgnoredEntriesAndDirectories() {
    val entries = listOf(
      ArchiveEntryName("pages/", isDirectory = true),
      ArchiveEntryName("__MACOSX/._page1.jpg"),
      ArchiveEntryName(".hidden.png"),
      ArchiveEntryName("notes.txt"),
      ArchiveEntryName("cover.jpg"),
    )

    val first = ArchiveEntries.firstPage(entries) { ArchiveImageSize(80, 120) }

    assertEquals("cover.jpg", first?.name)
  }

  @Test
  fun skipsUndecodableEntriesUntilAReadableOne() {
    val entries = listOf(
      ArchiveEntryName("page1.jpg"),
      ArchiveEntryName("page2.jpg"),
      ArchiveEntryName("page3.jpg"),
    )

    val first = ArchiveEntries.firstPage(entries) { name ->
      when (name) {
        "page1.jpg" -> null
        "page2.jpg" -> ArchiveImageSize(0, 0)
        else -> ArchiveImageSize(60, 90)
      }
    }

    assertEquals("page3.jpg", first?.name)
  }

  @Test
  fun returnsNullForAnArchiveWithoutImages() {
    val entries = listOf(ArchiveEntryName("readme.txt"), ArchiveEntryName("folder/", isDirectory = true))

    assertNull(ArchiveEntries.firstPage(entries) { ArchiveImageSize(10, 10) })
  }

  @Test
  fun reportsNativeRatioOfTheFirstPage() {
    val first = ArchiveEntries.firstPage(listOf(ArchiveEntryName("page1.jpg"))) {
      ArchiveImageSize(200, 300)
    }

    assertEquals(1.5f, first?.nativeRatio ?: 0f, 1e-6f)
  }
}
