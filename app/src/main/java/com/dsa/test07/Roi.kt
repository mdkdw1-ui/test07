package com.dsa.test07

import android.content.Context

data class Roi(val id: String, val label: String, var x: Float, var y: Float, val head: Boolean = false, val weapon: Boolean = false, val enabled: Boolean = true)

object RoiStore {
    // 사진(가로 화면) 기준 상대좌표 프리셋
    fun defaults() = mutableListOf(
        Roi("purple_big", "분홍보라", 0.740f, 0.480f),
        Roi("diamond_blue", "무기왼쪽", 0.790f, 0.480f, weapon = true),
        Roi("diamond_yellow", "무기가운데", 0.830f, 0.480f, weapon = true),
        Roi("diamond_purple", "무기오른쪽(끔)", 0.870f, 0.480f, weapon = true, enabled = false),
        Roi("head", "모자얼굴", 0.865f, 0.420f, head = true),
    )

    fun load(ctx: Context): MutableList<Roi> {
        val p = ctx.getSharedPreferences("roi", Context.MODE_PRIVATE)
        // 1.05: 전체 화면 사진 기준 좌표 재조정. 옛 저장 좌표 전부 초기화
        if (p.getInt("roi_version", 0) < 3) {
            val e = p.edit().putInt("roi_version", 3)
            defaults().forEach { e.remove(it.id + "_x"); e.remove(it.id + "_y") }
            e.apply()
        }
        return defaults().map { r ->
            r.x = p.getFloat(r.id + "_x", r.x); r.y = p.getFloat(r.id + "_y", r.y); r
        }.toMutableList()
    }

    fun overlayPos(ctx: Context): Pair<Int, Int>? {
        val p = ctx.getSharedPreferences("roi", Context.MODE_PRIVATE)
        if (!p.contains("overlay_x")) return null
        return p.getInt("overlay_x", 24) to p.getInt("overlay_y", 24)
    }
    fun saveOverlayPos(ctx: Context, x: Int, y: Int) =
        ctx.getSharedPreferences("roi", Context.MODE_PRIVATE).edit().putInt("overlay_x", x).putInt("overlay_y", y).apply()

    fun save(ctx: Context, rois: List<Roi>) {
        val e = ctx.getSharedPreferences("roi", Context.MODE_PRIVATE).edit()
        rois.forEach { e.putFloat(it.id + "_x", it.x); e.putFloat(it.id + "_y", it.y) }
        e.apply()
    }

    fun threshold(ctx: Context) =
        ctx.getSharedPreferences("roi", Context.MODE_PRIVATE).getFloat("threshold", 0.18f)

    fun setThreshold(ctx: Context, v: Float) =
        ctx.getSharedPreferences("roi", Context.MODE_PRIVATE).edit().putFloat("threshold", v).apply()

    fun cooldownMs(ctx: Context) =
        ctx.getSharedPreferences("roi", Context.MODE_PRIVATE).getLong("cooldown", 1500L)

    fun setCooldownMs(ctx: Context, v: Long) =
        ctx.getSharedPreferences("roi", Context.MODE_PRIVATE).edit().putLong("cooldown", v).apply()
}

object LogBus {
    val lines = mutableListOf<String>()
    var listener: (() -> Unit)? = null
    @Synchronized fun add(s: String) {
        lines.add(0, s); while (lines.size > 50) lines.removeAt(lines.lastIndex)
        listener?.invoke()
    }
}
