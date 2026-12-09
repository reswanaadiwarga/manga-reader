package com.manhas.reader.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ThumbnailPlanTest {
  @Test
  fun normalMangaPageShowsItsWholeHeight() {
    // A 1.4 ratio page is essentially the box aspect, so nothing is cropped.
    assertEquals(1f, ThumbnailPlan.visibleFraction(1.4f), 1e-6f)
  }

  @Test
  fun shortPageIsNotCropped() {
    assertEquals(1f, ThumbnailPlan.visibleFraction(1f), 1e-6f)
    assertEquals(1f, ThumbnailPlan.visibleFraction(0.5f), 1e-6f)
  }

  @Test
  fun tallManhwaPageKeepsOnlyItsFirstScreen() {
    // 1200x16000 page: ratio 13.33; the box shows boxRatio / ratio of it.
    val fraction = ThumbnailPlan.visibleFraction(16000f / 1200f)
    assertEquals(ThumbnailPlan.BOX_RATIO / (16000f / 1200f), fraction, 1e-6f)
    assertEquals(680f / 480f / (16000f / 1200f), fraction, 1e-6f)
  }

  @Test
  fun invalidRatiosFallBackToTheWholePage() {
    listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY).forEach { ratio ->
      assertEquals(ratio.toString(), 1f, ThumbnailPlan.visibleFraction(ratio), 1e-6f)
    }
  }

  @Test
  fun fractionNeverExceedsOne() {
    listOf(0.1f, 0.7f, 1f, 1.4f, 2f, 13f).forEach { ratio ->
      val fraction = ThumbnailPlan.visibleFraction(ratio)
      assertEquals(ratio.toString(), fraction.coerceIn(0f, 1f), fraction, 0f)
    }
  }
}
