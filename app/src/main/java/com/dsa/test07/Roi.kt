package com.dsa.test07

import android.content.Context

data class Roi(
    val id: String, val label: String, val shortLabel: String,
    var x: Float, var y: Float,
    val head: Boolean = false, val weapon: Boolean = false,
    val returnToLeft: Boolean = false, var enabled: Boolean = true
)

object RoiStore {
    private const val PREF = "roi"
    private const val ROI_VERSION = 6
    const val GAUGE_DX_START = -0.097f
    const val GAUGE_DX_END = 0.006f
    const val GAUGE_DY = 0.052f
    const val GAUGE_HALF_H = 0.005f

    fun defaults() = mutableListOf(
        Roi("purple_big", "분홍보라", "분홍", 0.778f, 0.546f),
        Roi("weapon_left", "무기왼쪽", "왼무", 0.838f, 0.548f, weapon = true),
        Roi("weapon_mid", "무기가운데", "중무", 0.888f, 0.548f, weapon = true, returnToLeft = true),
        Roi("weapon_right", "무기오른쪽", "오무", 0.937f, 0.548f, weapon = true, returnToLeft = true),
        Roi("head", "모자얼굴", "모자", 0.932f, 0.398f, head = true)
    )

    private fun pref(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun load(ctx: Context): MutableList<Roi> {
        val p = pref(ctx)
        if (p.getInt("roi_version", 0) < ROI_VERSION) {
            val e = p.edit().putInt("roi_version", ROI_VERSION)
            listOf("purple_big","diamond_blue","diamond_yellow","diamond_purple","weapon_left","weapon_mid","weapon_right","head")
                .forEach { e.remove("${it}_x").remove("${it}_y").remove("${it}_en") }
            e.remove("overlay_x").remove("overlay_y").apply()
        }
        return defaults().map { r ->
            r.x = p.getFloat("${r.id}_x", r.x)
            r.y = p.getFloat("${r.id}_y", r.y)
            r.enabled = p.getBoolean("${r.id}_en", r.enabled)
            r
        }.toMutableList()
    }

    fun save(ctx: Context, rois: List<Roi>) {
        val e = pref(ctx).edit()
        rois.forEach { e.putFloat("${it.id}_x", it.x).putFloat("${it.id}_y", it.y).putBoolean("${it.id}_en", it.enabled) }
        e.apply()
    }

    fun setEnabled(ctx: Context, id: String, on: Boolean) = pref(ctx).edit().putBoolean("${id}_en", on).apply()

    fun resetPositions(ctx: Context) {
        val e = pref(ctx).edit()
        defaults().forEach { e.remove("${it.id}_x").remove("${it.id}_y") }
        e.remove("overlay_x").remove("overlay_y").apply()
    }

    fun overlayPos(ctx: Context): Pair<Int, Int>? =
        pref(ctx).let { if (!it.contains("overlay_x")) null else it.getInt("overlay_x", 24) to it.getInt("overlay_y", 24) }
    fun saveOverlayPos(ctx: Context, x: Int, y: Int) = pref(ctx).edit().putInt("overlay_x", x).putInt("overlay_y", y).apply()

    fun threshold(ctx: Context) = pref(ctx).getFloat("threshold", 0.35f)
    fun setThreshold(ctx: Context, v: Float) = pref(ctx).edit().putFloat("threshold", v).apply()
    fun cooldownMs(ctx: Context) = pref(ctx).getLong("cooldown", 2000L)
    fun setCooldownMs(ctx: Context, v: Long) = pref(ctx).edit().putLong("cooldown", v).apply()
    fun weaponReturnDelayMs(ctx: Context) = pref(ctx).getLong("weapon_return_ms", 1200L)
    fun setWeaponReturnDelayMs(ctx: Context, v: Long) = pref(ctx).edit().putLong("weapon_return_ms", v).apply()
    fun overlayAlpha(ctx: Context) = pref(ctx).getFloat("overlay_alpha", 0.55f)
    fun setOverlayAlpha(ctx: Context, v: Float) = pref(ctx).edit().putFloat("overlay_alpha", v).apply()
    fun overlayScale(ctx: Context) = pref(ctx).getFloat("overlay_scale", 0.85f)
    fun setOverlayScale(ctx: Context, v: Float) = pref(ctx).edit().putFloat("overlay_scale", v).apply()
    fun overlayExpanded(ctx: Context) = pref(ctx).getBoolean("overlay_expanded", false)
    fun setOverlayExpanded(ctx: Context, v: Boolean) = pref(ctx).edit().putBoolean("overlay_expanded", v).apply()
}

object LogBus {
    val lines = mutableListOf<String>()
    var listener: (() -> Unit)? = null
    @Synchronized fun add(s: String) {
        lines.add(0, s)
        while (lines.size > 60) lines.removeAt(lines.lastIndex)
        listener?.invoke()
    }
}
