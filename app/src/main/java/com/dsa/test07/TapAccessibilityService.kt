package com.dsa.test07

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent

class TapAccessibilityService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
    override fun onServiceConnected() { instance = this; LogBus.add("접근성 서비스 연결됨") }
    override fun onDestroy() { if (instance === this) instance = null; super.onDestroy() }

    fun tap(x: Float, y: Float) {
        // 60ms 점 탭은 게임이 눌림으로 안 받는 경우가 있어 140ms로 늘리고 미세 이동을 준다
        val path = Path().apply { moveTo(x - 2f, y); lineTo(x + 2f, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 140)).build()
        val ok = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCancelled(g: GestureDescription?) { LogBus.add("탭 취소됨 (${x.toInt()},${y.toInt()})") }
        }, null)
        if (!ok) LogBus.add("탭 전송 실패 (${x.toInt()},${y.toInt()})")
    }

    companion object { @Volatile var instance: TapAccessibilityService? = null }
}
