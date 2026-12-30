package com.dsa.test07

import android.content.Context

data class Roi(val id: String, val label: String, var x: Float, var y: Float, val head: Boolean = false, val weapon: Boolean = false, val enabled: Boolean = true)

object RoiStore {
    // 사진(가로 화면) 기준 상대좌표 프리셋
    fun defaults() = mutableListOf(
        Roi("purple_big", "왼쪽 보라", 0.630f, 0.540f),
        Roi("diamond_blue", "다이아 파랑", 0.720f, 0.540f, weapon = true),
        Roi("diamond_yellow", "다이아 노랑", 0.810f, 0.540f, weapon = true),
        Roi("diamond_purple", "다이아 보라(끔)", 0.890f, 0.520f, weapon = true, enabled = false),
        Roi("head", "머리 게이지", 0.880f, 0.390f, head = true),
    )

    fun load(ctx: Context): MutableList<Roi> {
        val p = ctx.getSharedPreferences("roi", Context.MODE_PRIVATE)
        return defaults().map { r ->
            r.x = p.getFloat(r.id + "_x", r.x); r.y = p.getFloat(r.id + "_y", r.y); r
        }.toMutableList()
    }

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
