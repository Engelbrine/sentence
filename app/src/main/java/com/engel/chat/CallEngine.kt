package com.engel.chat

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

// Temporary voice-call engine: your microphone is compressed (u-law, 16 kHz) and relayed
// through the server in short pieces; the other side's pieces are played as they arrive.
class CallEngine(
    private val base: String,
    private val token: String,
    private val callId: String,
    private val onEnded: (String) -> Unit
) {
    @Volatile private var running = false
    @Volatile var muted = false
    private var finished = false

    private val rate = 16000
    private val chunkMs = 160
    private val outQueue = LinkedBlockingQueue<ByteArray>()
    private val playQueue = LinkedBlockingQueue<ByteArray>()
    private var record: AudioRecord? = null
    private var track: AudioTrack? = null

    fun start() {
        running = true
        Thread { captureLoop() }.start()
        Thread { sendLoop() }.start()
        Thread { receiveLoop() }.start()
        Thread { playLoop() }.start()
    }

    // Called by the app when the call is over (no callback)
    fun stop() {
        synchronized(this) { finished = true }
        running = false
        release()
    }

    // Called when the engine itself notices the call is over
    private fun finish(reason: String) {
        synchronized(this) {
            if (finished) return
            finished = true
        }
        running = false
        release()
        onEnded(reason)
    }

    private fun release() {
        try { record?.stop() } catch (e: Exception) { }
        try { record?.release() } catch (e: Exception) { }
        try { track?.stop() } catch (e: Exception) { }
        try { track?.release() } catch (e: Exception) { }
    }

    // ---------- microphone ----------

    private fun captureLoop() {
        try {
            val chunkSamples = rate * chunkMs / 1000
            val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION, rate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, chunkSamples * 4)
            )
            record = rec
            rec.startRecording()
            val pcm = ShortArray(chunkSamples)
            while (running) {
                var got = 0
                while (got < chunkSamples && running) {
                    val n = rec.read(pcm, got, chunkSamples - got)
                    if (n < 0) throw IllegalStateException("microphone error")
                    if (n == 0) Thread.sleep(10)
                    got += n
                }
                if (!running) break
                val out = ByteArray(chunkSamples)
                if (muted) {
                    java.util.Arrays.fill(out, 0xFF.toByte())   // u-law silence
                } else {
                    for (i in 0 until chunkSamples) out[i] = toUlaw(pcm[i].toInt())
                }
                outQueue.offer(out)
                while (outQueue.size > 25) outQueue.poll()
            }
        } catch (e: Exception) {
            finish("lost")
        }
    }

    // ---------- sending ----------

    private fun put(bos: ByteArrayOutputStream, b: ByteArray) {
        bos.write(b.size shr 8)
        bos.write(b.size and 0xFF)
        bos.write(b)
    }

    private fun sendLoop() {
        var fails = 0
        while (running) {
            val first = (try { outQueue.poll(300, TimeUnit.MILLISECONDS) } catch (e: InterruptedException) { null }) ?: continue
            val bos = ByteArrayOutputStream()
            put(bos, first)
            while (true) {
                val more = outQueue.poll() ?: break
                put(bos, more)
            }
            val code = post(bos.toByteArray())
            if (code == 200) {
                fails = 0
            } else if (code == 404 || code == 409) {
                finish("ended")
                return
            } else {
                fails++
                if (fails > 25) {
                    finish("lost")
                    return
                }
            }
        }
    }

    private fun post(data: ByteArray): Int {
        return try {
            val c = URL("$base/call/audio?id=$callId").openConnection() as HttpURLConnection
            c.requestMethod = "POST"
            c.connectTimeout = 5000
            c.readTimeout = 5000
            c.doOutput = true
            c.setFixedLengthStreamingMode(data.size)
            c.setRequestProperty("Authorization", "Bearer $token")
            c.setRequestProperty("Content-Type", "application/octet-stream")
            c.outputStream.use { it.write(data) }
            val code = c.responseCode
            try {
                (if (code in 200..299) c.inputStream else c.errorStream)?.close()
            } catch (e: Exception) {
            }
            code
        } catch (e: Exception) {
            -1
        }
    }

    // ---------- receiving ----------

    private fun receiveLoop() {
        var since = 0L
        var fails = 0
        while (running) {
            try {
                val c = URL("$base/call/audio?id=$callId&since=$since").openConnection() as HttpURLConnection
                c.connectTimeout = 5000
                c.readTimeout = 6000
                c.setRequestProperty("Authorization", "Bearer $token")
                val code = c.responseCode
                if (code == 404 || code == 409) {
                    c.disconnect()
                    finish("ended")
                    return
                }
                if (code != 200) throw IllegalStateException("bad answer")
                val state = c.getHeaderField("X-Call-State") ?: "active"
                val data = c.inputStream.readBytes()
                c.disconnect()
                fails = 0
                var i = 0
                while (i + 6 <= data.size) {
                    val seq = ((data[i].toLong() and 0xFF) shl 24) or ((data[i + 1].toLong() and 0xFF) shl 16) or
                        ((data[i + 2].toLong() and 0xFF) shl 8) or (data[i + 3].toLong() and 0xFF)
                    val len = ((data[i + 4].toInt() and 0xFF) shl 8) or (data[i + 5].toInt() and 0xFF)
                    i += 6
                    if (i + len > data.size) break
                    playQueue.offer(data.copyOfRange(i, i + len))
                    if (seq > since) since = seq
                    i += len
                }
                if (state != "active") {
                    finish("ended")
                    return
                }
            } catch (e: Exception) {
                fails++
                if (fails > 25) {
                    finish("lost")
                    return
                }
                try { Thread.sleep(300) } catch (x: InterruptedException) { }
            }
        }
    }

    // ---------- speaker ----------

    private fun playLoop() {
        try {
            val minBuf = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val trk = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuf, rate * 2 * chunkMs / 1000 * 4))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            track = trk
            trk.play()
            var started = false
            while (running) {
                // wait for a small cushion of audio so the sound doesn't stutter
                if (!started) {
                    if (playQueue.size >= 2) started = true else { Thread.sleep(20); continue }
                }
                val chunk = playQueue.poll(400, TimeUnit.MILLISECONDS)
                if (chunk == null) { started = false; continue }
                while (playQueue.size > 10) playQueue.poll()   // fell behind: skip ahead
                val shorts = ShortArray(chunk.size) { fromUlaw(chunk[it]) }
                trk.write(shorts, 0, shorts.size)
            }
        } catch (e: Exception) {
            finish("lost")
        }
    }

    // ---------- u-law (G.711) ----------

    private fun toUlaw(sample: Int): Byte {
        var s = sample
        var sign = 0
        if (s < 0) { s = -s; sign = 0x80 }
        if (s > 32635) s = 32635
        s += 0x84
        var exponent = 7
        var mask = 0x4000
        while (exponent > 0 && (s and mask) == 0) { exponent--; mask = mask shr 1 }
        val mantissa = (s shr (exponent + 3)) and 0x0F
        return (sign or (exponent shl 4) or mantissa).inv().toByte()
    }

    private fun fromUlaw(b: Byte): Short {
        val u = b.toInt().inv() and 0xFF
        val sign = u and 0x80
        val exponent = (u shr 4) and 0x07
        val mantissa = u and 0x0F
        var sample = ((mantissa shl 3) + 0x84) shl exponent
        sample -= 0x84
        return (if (sign != 0) -sample else sample).toShort()
    }
}
