package com.manhas.reader.data

/**
 * Fixed geometry and crop rules for library chapter previews.
 *
 * A preview is always rendered at [WIDTH_PX] wide and clipped to a portrait
 * box of [BOX_RATIO]. Cropping is top-aligned: a manga page usually fills the
 * box almost exactly, while an extremely tall manhwa page shows only its first
 * screen - the part a reader would see when opening the chapter.
 */
object ThumbnailPlan {
  /** Render width of one preview, in pixels. */
  const val WIDTH_PX = 480

  /** Height of the preview box, in pixels. */
  const val HEIGHT_PX = 680

  /** Box height / width, the aspect the preview is clipped to. */
  val BOX_RATIO: Float get() = HEIGHT_PX.toFloat() / WIDTH_PX

  /**
   * Fraction of a page's height to show from the top so the slice fills the
   * box. [pageRatio] is the page's height / width.
   *
   * Returns 1 for invalid ratios, normal pages and wide pages (show the whole
   * page), and a smaller fraction for pages taller than the box.
   */
  fun visibleFraction(pageRatio: Float): Float {
    if (!pageRatio.isFinite() || pageRatio <= 0f) return 1f
    return (BOX_RATIO / pageRatio).coerceAtMost(1f)
  }
}
