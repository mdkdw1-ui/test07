package com.dsa.test07

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Build
import android.view.accessibility.AccessibilityEvent

class TapAccessibilityService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
    override fun onServiceConnected() { instance = this; LogBus.add("접근성 서비스 연결됨") }
    override fun onDestroy() { if (instance === this) instance = null; super.onDestroy() }

    fun tap(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 60)).build()
        dispatchGesture(gesture, null, null)
    }

    fun holdDragRelease(sx: Float, sy: Float, ex: Float, ey: Float, holdMs: Long = 280L, dragMs: Long = 200L) {
        if (Build.VERSION.SDK_INT < 26) { tap(sx, sy); return }
        val holdPath = Path().apply { moveTo(sx, sy) }
        val holdStroke = GestureDescription.StrokeDescription(holdPath, 0L, holdMs, true)
        val holdGesture = GestureDescription.Builder().addStroke(holdStroke).build()
        dispatchGesture(holdGesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                val dragPath = Path().apply { moveTo(sx, sy); lineTo(ex, ey) }
                val dragStroke = holdStroke.continueStroke(dragPath, 0L, dragMs, false)
                val dragGesture = GestureDescription.Builder().addStroke(dragStroke).build()
                dispatchGesture(dragGesture, null, null)
            }
        }, null)
    }

    companion object { @Volatile var instance: TapAccessibilityService? = null }
}
