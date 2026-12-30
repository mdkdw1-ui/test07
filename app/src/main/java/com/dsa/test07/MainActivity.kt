package com.dsa.test07

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.*

class MainActivity : Activity() {
    private lateinit var logView: TextView
    private lateinit var statusView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = ScrollView(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 40, 40, 40) }
        root.addView(col)
        col.addView(TextView(this).apply { text = "제2의나라 자동누르기 1.05"; textSize = 20f })
        statusView = TextView(this); col.addView(statusView)
        col.addView(TextView(this).apply {
            text = "1) 접근성 켜기  2) 오버레이 허용  3) 시작 눌러 화면공유 허용 후 게임으로 가세요.\n" +
                "다이아몬드(파랑·노랑·보라·빨강·녹색), 왼쪽 보라, 머리 게이지가 파랗게 차면 자동으로 누릅니다."
        })
        col.addView(Button(this).apply {
            text = "업데이트 확인"
            setOnClickListener { Updater.check(this@MainActivity, manual = true) }
        })
        col.addView(Button(this).apply {
            text = "접근성 설정 열기"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        })
        col.addView(Button(this).apply {
            text = "오버레이 허용 열기"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
        })
        col.addView(Button(this).apply {
            text = "시작 (화면공유)"
            setOnClickListener {
                val mpm = getSystemService(MediaProjectionManager::class.java)
                @Suppress("DEPRECATION") startActivityForResult(mpm.createScreenCaptureIntent(), 100)
            }
        })
        col.addView(Button(this).apply {
            text = "중지"
            setOnClickListener {
                startService(Intent(this@MainActivity, CaptureService::class.java).setAction(CaptureService.ACTION_STOP))
                refreshStatus()
            }
        })
        col.addView(Button(this).apply {
            text = "탭 테스트 (화면 가운데 누르기)"
            setOnClickListener {
                val svc = TapAccessibilityService.instance
                if (svc == null) Toast.makeText(this@MainActivity, "접근성이 꺼져 있습니다", Toast.LENGTH_SHORT).show()
                else {
                    val b = windowManager.currentWindowMetrics.bounds
                    svc.tap(b.width() / 2f, b.height() / 2f)
                    Toast.makeText(this@MainActivity, "가운데 탭 실행", Toast.LENGTH_SHORT).show()
                    LogBus.add("탭 테스트 실행")
                }
            }
        })
        col.addView(Button(this).apply {
            text = "위치 조정 켜기/끄기 (표시 드래그)"
            setOnClickListener {
                if (CaptureService.instance == null) Toast.makeText(this@MainActivity, "먼저 시작하세요", Toast.LENGTH_SHORT).show()
                else startService(Intent(this@MainActivity, CaptureService::class.java).setAction(CaptureService.ACTION_ADJUST))
            }
        })
        col.addView(TextView(this).apply { text = "감지 민감도 (왼쪽=예민, 오른쪽=둔감)" })
        col.addView(SeekBar(this).apply {
            max = 40; progress = ((RoiStore.threshold(this@MainActivity) - 0.05f) * 100).toInt().coerceIn(0, 40)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) {
                    RoiStore.setThreshold(this@MainActivity, 0.05f + p / 100f)
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })
        col.addView(TextView(this).apply { text = "쿨다운 (0.5초~3초)" })
        col.addView(SeekBar(this).apply {
            max = 25; progress = ((RoiStore.cooldownMs(this@MainActivity) - 500) / 100).toInt().coerceIn(0, 25)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) {
                    RoiStore.setCooldownMs(this@MainActivity, 500L + p * 100L)
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })
        logView = TextView(this); col.addView(logView)
        setContentView(root)
        LogBus.listener = { runOnUiThread { logView.text = LogBus.lines.joinToString("\n"); refreshStatus() } }
        logView.text = LogBus.lines.joinToString("\n")
        Updater.check(this, manual = false)
    }

    override fun onResume() { super.onResume(); refreshStatus() }

    private fun refreshStatus() {
        val acc = TapAccessibilityService.instance != null
        val ov = Settings.canDrawOverlays(this)
        val run = CaptureService.instance?.running == true
        statusView.text = "접근성 ${if (acc) "켬" else "끔"} · 오버레이 ${if (ov) "허용" else "미허용"} · 감지 ${if (run) "중" else "중지"}"
    }

    @Deprecated("startActivityForResult")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 100 && resultCode == RESULT_OK && data != null) {
            val i = Intent(this, CaptureService::class.java).putExtra("code", resultCode).putExtra("data", data)
            startForegroundService(i)
            Toast.makeText(this, "감지 시작. 게임으로 가세요", Toast.LENGTH_SHORT).show()
        } else if (requestCode == 100) {
            Toast.makeText(this, "화면공유가 거부됐습니다", Toast.LENGTH_SHORT).show()
        }
        refreshStatus()
    }
}
