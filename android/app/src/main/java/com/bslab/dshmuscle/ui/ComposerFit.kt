package com.bslab.dshmuscle.ui

/** Thresholds shared by the composer ring and the bars in the quota panel. */
internal enum class QuotaLevel { Normal, Low, Critical }

internal fun quotaLevel(remainPercent: Int): QuotaLevel = when {
    remainPercent <= 15 -> QuotaLevel.Critical
    remainPercent <= 35 -> QuotaLevel.Low
    else -> QuotaLevel.Normal
}

/** What the composer ring shows. [text] is null when no quota could be read. */
internal data class QuotaRingState(val text: String?, val fraction: Float, val level: QuotaLevel, val spoken: String)

internal fun quotaRing(remainPercent: Int?): QuotaRingState {
    if (remainPercent == null) return QuotaRingState(null, 0f, QuotaLevel.Normal, "额度暂时读不到，点按看用量")
    val left = remainPercent.coerceIn(0, 100)
    return QuotaRingState("$left", left / 100f, quotaLevel(left), "当前模型额度剩余 $left%，点按看用量")
}

/** The context share worth mentioning in the composer, or null while there is plenty of room. */
internal fun contextWarningPercent(fraction: Float?): Int? =
    fraction?.let { (it * 100).toInt() }?.takeIf { it >= 80 }

/** How model and permission are drawn in the room left for them. */
internal data class ChoiceFit(val accessAsIcon: Boolean, val chevron: Boolean, val modelWidth: Int)

/**
 * Gives up, in this order: the permission words (icon instead), the model's arrow, and only then
 * part of the model's name. All widths are measured, in the same unit as [room]; zero means absent.
 */
internal fun fitChoices(room: Int, modelFull: Int, modelPlain: Int, accessText: Int, accessIcon: Int): ChoiceFit {
    if (modelFull + accessText <= room) return ChoiceFit(accessAsIcon = false, chevron = true, modelWidth = modelFull)
    val asIcon = accessIcon < accessText
    val access = if (asIcon) accessIcon else accessText
    if (modelFull + access <= room) return ChoiceFit(asIcon, chevron = true, modelWidth = modelFull)
    return ChoiceFit(asIcon, chevron = false, modelWidth = minOf(modelPlain, (room - access).coerceAtLeast(0)))
}
