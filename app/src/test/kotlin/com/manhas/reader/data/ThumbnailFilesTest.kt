package com.manhas.reader.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ThumbnailFilesTest {
  @get:Rule
  val temporaryFolder = TemporaryFolder()

  @Test
  fun fileIdentityIncludesDocumentVersion() {
    val dir = File(temporaryFolder.root, "thumbnails")

    val first = ThumbnailFiles.targetFor(dir, "abc123", size = 100, lastModified = 5)
    val again = ThumbnailFiles.targetFor(dir, "abc123", size = 100, lastModified = 5)
    val edited = ThumbnailFiles.targetFor(dir, "abc123", size = 101, lastModified = 6)
    val other = ThumbnailFiles.targetFor(dir, "def456", size = 100, lastModified = 5)

    assertEquals(first, again)
    assertNotEquals(first, edited)
    assertNotEquals(first, other)
    assertTrue(first.name.startsWith("abc123_"))
    assertTrue(first.name.endsWith(".webp"))
    assertEquals(dir, first.parentFile)
  }

  @Test
  fun prepareCreatesDirectoryAndDropsOlderVersionsOfTheSameDocument() {
    val dir = File(temporaryFolder.root, "thumbnails")
    val old = ThumbnailFiles.targetFor(dir, "abc123", size = 100, lastModified = 5).apply {
      parentFile?.mkdirs()
      writeText("old")
    }
    val otherDocument = ThumbnailFiles.targetFor(dir, "def456", size = 100, lastModified = 5).apply {
      writeText("keep")
    }
    val target = ThumbnailFiles.targetFor(dir, "abc123", size = 101, lastModified = 6)

    ThumbnailFiles.prepare(target)

    assertTrue(dir.isDirectory)
    assertFalse(old.exists())
    assertTrue(otherDocument.exists())
  }

  @Test
  fun prepareKeepsTheTargetItself() {
    val target = ThumbnailFiles.targetFor(temporaryFolder.root, "abc123", size = 1, lastModified = 2)
    target.writeText("current")

    ThumbnailFiles.prepare(target)

    assertTrue(target.exists())
  }

  @Test
  fun otherDocumentWithSharedPrefixIsNotPruned() {
    val dir = File(temporaryFolder.root, "thumbnails")
    val target = ThumbnailFiles.targetFor(dir, "abc", size = 1, lastModified = 2)
    // "abcd..." starts with "abc_" only if the separator is part of the prefix.
    val neighbor = ThumbnailFiles.targetFor(dir, "abcde", size = 1, lastModified = 2).apply {
      parentFile?.mkdirs()
      writeText("keep")
    }

    ThumbnailFiles.prepare(target)

    assertTrue(neighbor.exists())
  }
}
