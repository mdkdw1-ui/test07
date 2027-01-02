package com.dsa.test07

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent
import kotlin.math.max

class TapAccessibilityService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
    override fun onServiceConnected() {
        instance = this
        LogBus.add("접근성 서비스 연결됨")
    }
    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun tap(x: Float, y: Float) {
        val cx = max(1f, x)
        val cy = max(1f, y)
        val path = Path().apply { moveTo(cx, cy) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 60))
            .build()
        dispatchGesture(gesture, null, null)
    }

    fun longPress(x: Float, y: Float, holdMs: Long = 1250L) {
        val cx = max(1f, x)
        val cy = max(1f, y)
        // 일부 기기에서 완전 정지 롱프레스를 무시하는 현상 방지용 1px 미세 이동
        val path = Path().apply {
            moveTo(cx, cy)
            lineTo(cx + 1f, cy)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, holdMs.coerceIn(500L, 3000L)))
            .build()
        dispatchGesture(gesture, null, null)
    }

    companion object {
        @Volatile var instance: TapAccessibilityService? = null
    }
}
