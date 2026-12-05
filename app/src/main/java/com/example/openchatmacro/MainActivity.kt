package com.example.openchatmacro

import android.app.Activity
import android.os.Bundle
import android.os.CountDownTimer
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Color
import android.view.Gravity
import android.widget.*

class MainActivity : Activity() {
    private var timer: CountDownTimer? = null
    private lateinit var status: TextView
    private lateinit var timerText: TextView
    private lateinit var rooms: EditText
    private lateinit var message: EditText
    private lateinit var startButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.setBackgroundColor(Color.rgb(16,16,24))

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 28, 24, 24)
        }
        fun label(text: String, size: Float = 16f) =
            TextView(this).apply { this.text = text; textSize = size; setTextColor(Color.WHITE) }

        root.addView(label("오픈채팅 매크로", 25f))
        root.addView(label("채팅방과 메시지를 정리하고, 2분 간격 알림으로 직접 전송을 확인합니다.", 14f))
        root.addView(label("채팅방 목록 (한 줄에 하나씩)"))
        rooms = EditText(this).apply {
            hint = "예: 모임방 A\n모임방 B"
            setTextColor(Color.WHITE); setHintTextColor(Color.LTGRAY)
            minLines = 3; gravity = Gravity.TOP
            setBackgroundColor(Color.rgb(35,35,48))
        }
        root.addView(rooms, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(label("보낼 메시지"))
        message = EditText(this).apply {
            hint = "메시지를 입력하세요"
            setTextColor(Color.WHITE); setHintTextColor(Color.LTGRAY)
            minLines = 3; gravity = Gravity.TOP
            setBackgroundColor(Color.rgb(35,35,48))
        }
        root.addView(message, LinearLayout.LayoutParams(-1, 0, 1f))
        timerText = label("다음 알림까지 02:00", 22f)
        root.addView(timerText)
        status = label("대기 중 · 자동 대량 발송은 지원하지 않습니다.")
        root.addView(status)

        startButton = Button(this).apply {
            text = "2분 알림 시작"
            setOnClickListener { startReminder() }
        }
        root.addView(startButton)
        root.addView(Button(this).apply {
            text = "정지 / 초기화"
            setOnClickListener {
                timer?.cancel()
                timer = null
                timerText.text = "다음 알림까지 02:00"
                status.text = "정지됨"
                startButton.isEnabled = true
            }
        })
        root.addView(Button(this).apply {
            text = "메시지 복사"
            setOnClickListener {
                val text = message.text.toString()
                if (text.isNotBlank()) {
                    val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("message", text))
                    Toast.makeText(this@MainActivity, "메시지를 복사했습니다.", Toast.LENGTH_SHORT).show()
                }
            }
        })
        setContentView(root)
    }

    private fun startReminder() {
        if (rooms.text.toString().isBlank() || message.text.toString().isBlank()) {
            Toast.makeText(this, "채팅방 목록과 메시지를 입력하세요.", Toast.LENGTH_SHORT).show()
            return
        }
        timer?.cancel()
        startButton.isEnabled = false
        status.text = "2분 대기 중 · 알림 후 직접 전송을 확인하세요."
        timer = object : CountDownTimer(120000L, 1000L) {
            override fun onTick(ms: Long) {
                val seconds = ms / 1000
                timerText.text = "다음 알림까지 %02d:%02d".format(seconds / 60, seconds % 60)
            }
            override fun onFinish() {
                timerText.text = "전송 확인 시간"
                status.text = "2분 경과 · 카카오톡에서 직접 전송한 뒤 다시 시작하세요."
                startButton.isEnabled = true
                Toast.makeText(this@MainActivity, "2분이 지났습니다. 직접 전송을 확인하세요.", Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    override fun onDestroy() {
        timer?.cancel()
        super.onDestroy()
    }
}
