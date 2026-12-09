package com.manhas.reader.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure checks for [nextViewportTileBand], the one-screen-down prefetch planner.
 *
 * The helper must produce exactly the band [tileBand] would plan for the
 * viewport one screen lower, stay stable while the current viewport moves
 * within a tile step, and refuse to plan a band once the next viewport starts
 * at the bottom of the page.
 */
class NextViewportTileBandTest {
  private val mib = 1024 * 1024

  private fun budget(
    tileBytes: Int = 64 * mib,
    step: Int = 512,
    margin: Int = 640,
  ) = ReaderRenderBudget(
    pageBytes = 32 * mib,
    pagePixels = 8 * mib,
    tileBytes = tileBytes,
    maxZoomRenderWidth = 2048,
    tileStepPx = step,
    tileMarginPx = margin,
  )

  @Test
  fun nextBandStartsBelowTheCurrentBand() {
    val current = tileBand(
      visibleTopPx = 2000,
      visibleHeightPx = 500,
      pageHeightPx = 10000,
      pageWidthPx = 1080,
      renderWidthPx = 1080,
      budget = budget(),
    )
    val next = nextViewportTileBand(
      visibleTopPx = 2000,
      visibleHeightPx = 500,
      pageHeightPx = 10000,
      pageWidthPx = 1080,
      renderWidthPx = 1080,
      budget = budget(),
    )

    assertNotNull(current)
    assertNotNull(next)
    assertEquals(TileBand(topPx = 1536, heightPx = 2048), next)
    assertTrue("prefetch band must start below the current band", next!!.topPx > current!!.topPx)
  }

  @Test
  fun nextBandIsStableWhileTheViewportMovesWithinOneStep() {
    val first = nextViewportTileBand(
      visibleTopPx = 2000,
      visibleHeightPx = 500,
      pageHeightPx = 10000,
      pageWidthPx = 1080,
      renderWidthPx = 1080,
      budget = budget(),
    )
    val second = nextViewportTileBand(
      visibleTopPx = 2100,
      visibleHeightPx = 500,
      pageHeightPx = 10000,
      pageWidthPx = 1080,
      renderWidthPx = 1080,
      budget = budget(),
    )

    assertEquals(TileBand(topPx = 1536, heightPx = 2048), first)
    assertEquals(first, second)
    // It is the same plan the viewport will ask for after scrolling one screen.
    assertEquals(
      tileBand(2600, 500, 10000, 1080, 1080, budget()),
      second,
    )
  }

  @Test
  fun noNextBandOnceTheViewportReachesThePageBottom() {
    assertNull(nextViewportTileBand(9500, 500, 10000, 1080, 1080, budget()))
    assertNull(nextViewportTileBand(9000, 1000, 10000, 1080, 1080, budget()))
    assertNull(nextViewportTileBand(5000, 500, 0, 1080, 1080, budget()))
  }

  @Test
  fun lastScrollableScreenStillPlansTheRemainingBand() {
    val next = nextViewportTileBand(
      visibleTopPx = 9400,
      visibleHeightPx = 500,
      pageHeightPx = 10000,
      pageWidthPx = 1080,
      renderWidthPx = 1080,
      budget = budget(),
    )

    assertEquals(TileBand(topPx = 9216, heightPx = 784), next)
    assertEquals(10000, next!!.topPx + next.heightPx)
  }

  @Test
  fun nextBandRespectsTheSameTileByteCap() {
    val tight = budget(tileBytes = 8 * mib)
    val next = nextViewportTileBand(
      visibleTopPx = 5000,
      visibleHeightPx = 1000,
      pageHeightPx = 10000,
      pageWidthPx = 1080,
      renderWidthPx = 1080,
      budget = tight,
    )

    assertEquals(TileBand(topPx = 5632, heightPx = 1536), next)
    val bytes = next!!.heightPx.toLong() * 1080L * 4L
    assertTrue("band bitmap must fit the tile budget", bytes <= 8L * mib)
    assertEquals(tileBand(6000, 1000, 10000, 1080, 1080, tight), next)
  }
}
