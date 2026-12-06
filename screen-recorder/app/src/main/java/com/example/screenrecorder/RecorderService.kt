package com.example.screenrecorder

import android.app.*
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.*
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.provider.MediaStore
import android.content.ContentValues
import android.view.Surface
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class RecorderService : Service() {
    companion object {
    const val ACTION_START = "recorder.START"
    const val ACTION_STOP = "recorder.STOP"
    const val EXTRA_RESULT_CODE = "resultCode"
    const val EXTRA_DATA = "resultData"
    private const val CHANNEL = "screen_recording"
    private const val NOTIFICATION_ID = 41
    }
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var videoCodec: MediaCodec? = null
    private var audioCodec: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var outputPfd: android.os.ParcelFileDescriptor? = null
    private var audioRecord: AudioRecord? = null
    private var videoTrack = -1
    private var audioTrack = -1
    private var muxerStarted = false
    private val running = AtomicBoolean(false)
    private val lock = Object()
    private var videoThread: Thread? = null
    private var audioThread: Thread? = null
    private var outputUri: android.net.Uri? = null
    private var videoSurface: Surface? = null
    private var videoPtsOffsetUs = Long.MIN_VALUE
    private var audioPtsOffsetUs = Long.MIN_VALUE

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopRecording()
            ACTION_START -> {
                createNotificationChannel()
                startForeground(NOTIFICATION_ID, notification())
                val code = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val data = intent.getParcelableExtra<Intent>(EXTRA_DATA)
                if (code == Activity.RESULT_OK && data != null) startRecording(code, data) else stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun startRecording(resultCode: Int, data: Intent) {
        if (running.get()) return
        try {
            val metrics = resources.displayMetrics
            val width = (metrics.widthPixels / 2) * 2
            val height = (metrics.heightPixels / 2) * 2
            val density = metrics.densityDpi
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, "Screen_${System.currentTimeMillis()}.mp4")
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/ScreenRecorder")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            outputUri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("저장 파일을 만들 수 없습니다.")
            outputPfd = contentResolver.openFileDescriptor(outputUri!!, "w")
                ?: throw IllegalStateException("저장 파일을 열 수 없습니다.")
            // MediaMuxer가 기록을 마칠 때까지 파일 디스크립터를 열어 둡니다.
            muxer = MediaMuxer(outputPfd!!.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            val videoFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, 8_000_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, 60)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            }
            videoCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
                configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                videoSurface = createInputSurface()
                start()
            }
            val pm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = pm.getMediaProjection(resultCode, data)
            projection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { stopRecording() }
            }, Handler(Looper.getMainLooper()))
            display = projection?.createVirtualDisplay(
                "ScreenRecorder", width, height, density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, videoSurface, null, null
            )
            setupInternalAudio()
            running.set(true)
            videoThread = thread(name = "video-encoder") { drainVideo() }
            audioThread = thread(name = "audio-encoder") { captureAudio() }
        } catch (e: Exception) {
            android.util.Log.e("ScreenRecorder", "start failed", e)
            stopRecording()
        }
    }

    private fun setupInternalAudio() {
        val p = projection ?: throw IllegalStateException("MediaProjection 없음")
        val sampleRate = 48000
        val minBuffer = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuffer <= 0) throw IllegalStateException("내부 오디오 입력을 지원하지 않는 기기입니다.")
        val config = AudioPlaybackCaptureConfiguration.Builder(p)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .build()
        val format = AudioFormat.Builder().setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
        audioRecord = AudioRecord.Builder().setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(minBuffer, sampleRate))
            .setAudioPlaybackCaptureConfig(config).build()
        val aFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, 2).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
        }
        audioCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
            configure(aFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            start()
        }
        audioRecord?.startRecording()
    }

    private fun awaitMuxerTrack(isVideo: Boolean, format: MediaFormat) {
        synchronized(lock) {
            if (isVideo) videoTrack = muxer!!.addTrack(format) else audioTrack = muxer!!.addTrack(format)
            if (videoTrack >= 0 && audioTrack >= 0 && !muxerStarted) {
                muxer!!.start()
                muxerStarted = true
                lock.notifyAll()
            }
        }
    }

    private fun writeSample(isVideo: Boolean, buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
        synchronized(lock) {
            if (!muxerStarted) {
                try { lock.wait(2000) } catch (_: InterruptedException) {}
            }
            if (muxerStarted && info.size > 0) {
                val copy = MediaCodec.BufferInfo().apply {
                    set(info.offset, info.size, info.presentationTimeUs, info.flags)
                }
                copy.presentationTimeUs = if (isVideo) {
                    if (videoPtsOffsetUs == Long.MIN_VALUE) videoPtsOffsetUs = info.presentationTimeUs
                    info.presentationTimeUs - videoPtsOffsetUs
                } else {
                    if (audioPtsOffsetUs == Long.MIN_VALUE) audioPtsOffsetUs = info.presentationTimeUs
                    info.presentationTimeUs - audioPtsOffsetUs
                }
                buffer.position(info.offset)
                buffer.limit(info.offset + info.size)
                muxer?.writeSampleData(if (isVideo) videoTrack else audioTrack, buffer, copy)
            }
        }
    }

    private fun drainVideo() {
        val codec = videoCodec ?: return
        val info = MediaCodec.BufferInfo()
        while (running.get()) {
            val index = codec.dequeueOutputBuffer(info, 10_000)
            when {
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> awaitMuxerTrack(true, codec.outputFormat)
                index >= 0 -> {
                    val out = codec.getOutputBuffer(index)
                    if (out != null && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) writeSample(true, out, info)
                    codec.releaseOutputBuffer(index, false)
                }
            }
        }
    }

    private fun captureAudio() {
        val record = audioRecord ?: return
        val codec = audioCodec ?: return
        val pcm = ByteArray(8192)
        val info = MediaCodec.BufferInfo()
        var totalSamples = 0L
        while (running.get()) {
            val count = record.read(pcm, 0, pcm.size)
            if (count <= 0) continue
            val inputIndex = codec.dequeueInputBuffer(10_000)
            if (inputIndex >= 0) {
                val input = codec.getInputBuffer(inputIndex)!!
                input.clear()
                input.put(pcm, 0, count)
                val frames = count / 4
                val pts = totalSamples * 1_000_000L / 48000L
                totalSamples += frames
                codec.queueInputBuffer(inputIndex, 0, count, pts, 0)
            }
            while (true) {
                val outIndex = codec.dequeueOutputBuffer(info, 0)
                if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    awaitMuxerTrack(false, codec.outputFormat)
                } else if (outIndex >= 0) {
                    val out = codec.getOutputBuffer(outIndex)
                    if (out != null && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) writeSample(false, out, info)
                    codec.releaseOutputBuffer(outIndex, false)
                } else break
            }
        }
    }

    private fun stopRecording() {
        if (!running.getAndSet(false)) {
            try { muxer?.release() } catch (_: Exception) {}
            muxer = null
            try { outputPfd?.close() } catch (_: Exception) {}
            outputPfd = null
            outputUri?.let { uri ->
                try { contentResolver.delete(uri, null, null) } catch (_: Exception) {}
            }
            outputUri = null
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        try { audioRecord?.stop() } catch (_: Exception) {}
        try { videoThread?.join(1000); audioThread?.join(1000) } catch (_: Exception) {}
        try { display?.release() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        try { audioCodec?.stop(); audioCodec?.release() } catch (_: Exception) {}
        try { videoCodec?.stop(); videoCodec?.release() } catch (_: Exception) {}
        try { audioRecord?.release() } catch (_: Exception) {}
        try { if (muxerStarted) muxer?.stop(); muxer?.release() } catch (_: Exception) {}
        muxer = null
        try { outputPfd?.close() } catch (_: Exception) {}
        outputPfd = null
        outputUri?.let { savedUri ->
            val values = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
            try {
                contentResolver.update(savedUri, values, null, null)
                // 녹화가 완전히 저장된 뒤 방금 만든 동영상을 엽니다.
                val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(savedUri, "video/mp4")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(viewIntent)
            } catch (e: Exception) {
                android.util.Log.e("ScreenRecorder", "saved video could not be opened", e)
            }
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL, "화면 녹화", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun notification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this)
        return builder.setContentTitle("화면 녹화 중")
            .setContentText("화면 · 내부 오디오 녹화")
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setOngoing(true).build()
    }
}