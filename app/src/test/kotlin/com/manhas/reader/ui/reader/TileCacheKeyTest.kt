package com.manhas.reader.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * Pure checks for [tileCacheKey], the identity of one cached band bitmap.
 *
 * The key must be reproducible for the same band, must include every input
 * that changes the rendered pixels, and must treat equivalent quarter-turn
 * rotations as the same band.
 */
class TileCacheKeyTest {
  private fun key(
    documentKey: String = "content://docs/book.pdf",
    pageIndex: Int = 3,
    widthPx: Int = 1080,
    rotation: Int = 0,
    topFraction: Float = 0.25f,
    heightFraction: Float = 0.125f,
  ): String = tileCacheKey(
    documentKey = documentKey,
    pageIndex = pageIndex,
    widthPx = widthPx,
    rotation = rotation,
    topFraction = topFraction,
    heightFraction = heightFraction,
  )

  @Test
  fun sameBandProducesTheSameKey() {
    assertEquals(key(), key())
  }

  @Test
  fun everyBandComponentChangesTheKey() {
    val base = key()

    assertNotEquals(base, key(documentKey = "content://docs/other.pdf"))
    assertNotEquals(base, key(pageIndex = 4))
    assertNotEquals(base, key(widthPx = 2160))
    assertNotEquals(base, key(rotation = 90))
    assertNotEquals(base, key(topFraction = 0.5f))
    assertNotEquals(base, key(heightFraction = 0.25f))
  }

  @Test
  fun quarterTurnRotationsAreNormalized() {
    assertEquals(key(rotation = 0), key(rotation = 360))
    assertEquals(key(rotation = 90), key(rotation = -270))
  }
}
