package ru.youkach.app

/** Thresholds in dp preserve space for 48 dp actions and scaled text on small screens. */
internal data class LayoutPolicy(
    val iconNavigation: Boolean,
    val compactIntro: Boolean,
    val stackedSettings: Boolean,
    val showFooter: Boolean,
    val scrollTabs: Boolean
)

internal fun layoutPolicy(width: Int, height: Int, scale: Float, busy: Boolean, editing: Boolean): LayoutPolicy {
    val effectiveWidth = width / scale.coerceAtLeast(1f)
    val narrow = effectiveWidth < 320f
    val compact = editing || height < 670 || narrow
    return LayoutPolicy(
        iconNavigation = effectiveWidth < (if (busy) 392f else 352f),
        compactIntro = compact,
        stackedSettings = effectiveWidth < 345f,
        showFooter = !compact && height >= 720,
        scrollTabs = effectiveWidth < 232f
    )
}
