package com.example.screenrecorder

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.view.Gravity
import android.graphics.Color

class MainActivity : Activity() {
    private val requestCapture = 7001
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(32, 32, 32, 32)
            setBackgroundColor(Color.rgb(247, 249, 252))
        }
        val title = TextView(this).apply {
            text = "화면 녹화기"
            textSize = 28f
            setTextColor(Color.rgb(20, 30, 48))
            gravity = Gravity.CENTER
        }
        status = TextView(this).apply {
            text = "1080p · 내부 오디오 전용"
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(0, 24, 0, 24)
        }
        val start = Button(this).apply {
            text = "화면 녹화 시작"
            setOnClickListener {
                val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                startActivityForResult(manager.createScreenCaptureIntent(), requestCapture)
            }
        }
        val stop = Button(this).apply {
            text = "녹화 정지"
            setOnClickListener {
                startService(Intent(this@MainActivity, RecorderService::class.java).setAction(RecorderService.ACTION_STOP))
                status.text = "녹화 정지 요청됨"
            }
        }
        val note = TextView(this).apply {
            text = "녹화 시작 시 Android 화면 캡처 허용 창이 표시됩니다. 내부 오디오 캡처는 Android 10 이상 및 앱의 오디오 캡처 허용 여부에 따라 달라집니다."
            textSize = 13f
            setPadding(0, 24, 0, 0)
        }
        layout.addView(title)
        layout.addView(status)
        layout.addView(start)
        layout.addView(stop)
        layout.addView(note)
        setContentView(layout)
    }

    @Deprecated("Deprecated in Android API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == requestCapture && resultCode == RESULT_OK && data != null) {
            val intent = Intent(this, RecorderService::class.java).apply {
                action = RecorderService.ACTION_START
                putExtra(RecorderService.EXTRA_RESULT_CODE, resultCode)
                putExtra(RecorderService.EXTRA_DATA, data)
            }
            startForegroundService(intent)
            status.text = "녹화 중 · 1080p"
        } else if (requestCode == requestCapture) {
            status.text = "화면 캡처 권한이 취소되었습니다."
        }
    }
}