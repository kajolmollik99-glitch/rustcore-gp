package com.example.rusthello

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.abs
import kotlin.math.min

/**
 * WAV-bank audio engine: continuous engine synthesis from six looped RPM bands
 * (idle/low/mid/uppermid/high/limiter) with crossfades, plus pooled one-shots
 * for turbo, gearshifts, kerbs, gravel, lockups, pit gun, start tones and beeps.
 */
class AudioEngine {
    private val assets = MainActivity.appAssets
    private val clips = ConcurrentHashMap<String, ShortArray>()
    @Volatile private var ready = false
    @Volatile private var running = true
    @Volatile private var hostResumed = true
    @Volatile private var engineActive = false
    @Volatile private var enginePaused = false
    @Volatile private var bank = 0
    @Volatile private var rpm = 4000f
    @Volatile private var throttle = 0f
    @Volatile private var gear = 1
    @Volatile private var limiter = false
    @Volatile private var speedKmh = 0f
    @Volatile private var surface = 0
    @Volatile private var wheelLock = 0f
    @Volatile private var wetness = 0f
    @Volatile private var tunnel = false
    @Volatile private var pitState = 0
    @Volatile private var kerbAmount = 0f

    private var prevGear = 1
    private var prevThrottle = 0f
    private var prevPitState = 0
    private var prevCallout = 0
    private var prevFlag = 0
    private var lastKerb = 0L
    private var lastGravel = 0L
    private var lastLockup = 0L
    private var lastPitGun = 0L
    private var lastTurbo = 0L

    private var track: AudioTrack? = null
    private val oneShots = ConcurrentLinkedQueue<Pair<AudioTrack, Long>>()
    private var engineThread: Thread? = null

    init {
        engineThread = Thread({ audioLoop() }, "RustCoreAudio").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY + 1
            start()
        }
    }

    private fun loadClips() {
        val a = assets ?: return
        val names = ArrayList<String>()
        for (b in 0 until 4) for (m in arrayOf("idle", "low", "mid", "uppermid", "high", "limiter")) names.add("engine_${b}_$m")
        names.addAll(arrayOf("turbo_spool", "turbo_wastegate", "upshift", "downshift", "tunnel_reverb", "kerb",
            "gravel_spray", "lockup", "pit_gun", "start_tone_low", "start_tone_high", "start_lights_out",
            "drs_chime", "alert_beep", "alert_high"))
        for (name in names) {
            try {
                val bytes = a.open("audio/banks/$name.wav").use { inp ->
                    val out = ByteArrayOutputStream(); val buf = ByteArray(8192)
                    while (true) { val r = inp.read(buf); if (r <= 0) break; out.write(buf, 0, r) }
                    out.toByteArray()
                }
                decodeWav(bytes)?.let { clips[name] = it }
            } catch (_: Throwable) { }
        }
        ready = true
    }

    private fun decodeWav(bytes: ByteArray): ShortArray? {
        if (bytes.size < 44) return null
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (bb.getInt(0) != 0x46464952 || bb.getInt(8) != 0x45564157) return null
        var pos = 12
        var dataOff = -1; var dataLen = 0; var channels = 1; var rate = 48000; var bits = 16
        while (pos + 8 <= bytes.size) {
            val id = bb.getInt(pos)
            val len = bb.getInt(pos + 4)
            if (id == 0x20746D66) { // "fmt "
                channels = bb.getShort(pos + 10).toInt() and 0xFFFF
                rate = bb.getInt(pos + 12)
                bits = bb.getShort(pos + 22).toInt() and 0xFFFF
            } else if (id == 0x61746164) { // "data"
                dataOff = pos + 8; dataLen = min(len, bytes.size - dataOff); break
            }
            pos += 8 + len + (len and 1)
        }
        if (dataOff < 0 || dataLen <= 0 || bits != 16 || channels != 1) return null
        val count = dataLen / 2
        val out = ShortArray(count)
        for (i in 0 until count) out[i] = bb.getShort(dataOff + i * 2)
        return out
    }

    private fun audioLoop() {
        // Load asynchronously so the first frame is never blocked.
        Thread({ loadClips() }, "RustCoreAudioLoad").apply { isDaemon = true; start() }
        val sr = 48000
        val minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(4096)
        val tr = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(sr).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(minBuf * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track = tr
        tr.play()
        val buf = ShortArray(512)
        var idx = 0L
        while (running) {
            val now = SystemClock.uptimeMillis()
            // Clean up finished one-shot tracks.
            while (true) {
                val head = oneShots.peek() ?: break
                if (head.second <= now) {
                    oneShots.poll()
                    try { head.first.stop() } catch (_: Throwable) {}
                    head.first.release()
                } else break
            }
            if (!hostResumed || !ready) {
                SystemClock.sleep(25); continue
            }
            if (!engineActive || enginePaused) {
                java.util.Arrays.fill(buf, 0)
                tr.write(buf, 0, buf.size)
                continue
            }
            fillEngine(buf, idx)
            tr.write(buf, 0, buf.size)
            idx += buf.size
        }
        try { tr.stop() } catch (_: Throwable) {}
        tr.release()
    }

    private fun fillEngine(out: ShortArray, startIdx: Long) {
        val modeClips = Array(6) { clips["engine_${bank}_${arrayOf("idle", "low", "mid", "uppermid", "high", "limiter")[it]}"] }
        if (modeClips[0] == null) { java.util.Arrays.fill(out, 0); return }
        val thresholds = floatArrayOf(5400f, 8200f, 10600f, 12800f, 14500f)
        var band = 0
        while (band < 5 && rpm > thresholds[band]) band++
        if (limiter) band = 5
        val nextBand = min(5, band + 1)
        var blend = 0f
        if (band < 5 && limiter.not()) {
            val lo = if (band == 0) 3500f else thresholds[band - 1]
            val hi = thresholds[band]
            blend = ((rpm - lo) / (hi - lo).coerceAtLeast(1f)).coerceIn(0f, 1f) * 0.55f
        }
        val a = modeClips[band] ?: modeClips[0]!!
        val b = modeClips[nextBand] ?: a
        val reverbClip = clips["tunnel_reverb"]
        val kerbClip = clips["kerb"]
        val gravelClip = clips["gravel_spray"]
        val engineGain = (0.30f + 0.28f * throttle).coerceIn(0.25f, 0.58f)
        val tunnelGain = if (tunnel) 0.26f else 0f
        val kerbGain = kerbAmount * 0.35f
        val gravelGain = if (surface == 2 && speedKmh > 20f) 0.30f else 0f
        val lenA = a.size; val lenB = b.size
        for (i in 0 until out.size) {
            val idx = startIdx + i
            val sa = a[(idx % lenA).toInt()].toFloat() / 32768f
            val sb = b[(idx % lenB).toInt()].toFloat() / 32768f
            var v = (sa * (1f - blend) + sb * blend) * engineGain
            if (tunnelGain > 0f && reverbClip != null) v += (reverbClip[(idx % reverbClip.size).toInt()].toFloat() / 32768f) * tunnelGain
            if (kerbGain > 0.01f && kerbClip != null) v += (kerbClip[(idx % kerbClip.size).toInt()].toFloat() / 32768f) * kerbGain
            if (gravelGain > 0.01f && gravelClip != null) v += (gravelClip[(idx % gravelClip.size).toInt()].toFloat() / 32768f) * gravelGain
            val s = (v.coerceIn(-1f, 1f) * 32760f).toInt().toShort()
            out[i] = s
        }
    }

    fun setBank(b: Int) { bank = b.coerceIn(0, 3) }
    fun setTunnel(inside: Boolean) { tunnel = inside }
    fun setKerbAmount(v: Float) { kerbAmount = v.coerceIn(0f, 1f) }

    fun playOneShot(name: String, volume: Float = 1f) {
        if (!ready) return
        val clip = clips[name] ?: return
        try {
            val tr = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(48000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(clip.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            tr.write(clip, 0, clip.size)
            tr.setVolume(volume.coerceIn(0f, 1f))
            tr.play()
            val end = SystemClock.uptimeMillis() + (clip.size * 1000L / 48000L) + 80L
            oneShots.add(tr to end)
        } catch (_: Throwable) { }
    }

    fun onSessionStart(snap: FloatArray) {
        prevGear = snap[Snap.GEAR].toInt().coerceAtLeast(1)
        prevThrottle = 0f; prevPitState = 0; prevCallout = 0; prevFlag = 0
        engineActive = true; enginePaused = false
        if (snap[Snap.RACE_PHASE].toInt() == Snap.PHASE_GRID) playOneShot("start_tone_low", 0.8f)
    }

    fun updateFrame(snap: FloatArray, active: Boolean) {
        engineActive = active
        rpm = snap[Snap.RPM]
        throttle = snap[Snap.THROTTLE]
        val g = snap[Snap.GEAR].toInt().coerceAtLeast(1)
        limiter = snap[Snap.REV_LIMITER] > 0.5f
        speedKmh = snap[Snap.SPEED_KMH]
        surface = snap[Snap.SURFACE].toInt()
        wheelLock = snap[Snap.WHEEL_LOCK]
        wetness = snap[Snap.TRACK_WETNESS]
        pitState = snap[Snap.PIT_STATE].toInt()
        kerbAmount = if (surface == 1) 1f else 0f
        if (!active) return
        val now = SystemClock.uptimeMillis()
        if (g != prevGear) {
            if (g > prevGear) playOneShot("upshift", 0.65f) else playOneShot("downshift", 0.65f)
            prevGear = g
        }
        gear = g
        if (snap[Snap.RACE_PHASE].toInt() == Snap.PHASE_RACING) {
            if (throttle > 0.75f && prevThrottle < 0.35f && rpm < 9500f && now - lastTurbo > 1200) {
                playOneShot("turbo_spool", 0.45f); lastTurbo = now
            } else if (throttle < 0.25f && prevThrottle > 0.70f && now - lastTurbo > 900) {
                playOneShot("turbo_wastegate", 0.45f); lastTurbo = now
            }
            if (surface == 1 && speedKmh > 15f && now - lastKerb > 420) { playOneShot("kerb", 0.35f); lastKerb = now }
            if (surface == 2 && speedKmh > 20f && now - lastGravel > 700) { playOneShot("gravel_spray", 0.55f); lastGravel = now }
            if (wheelLock > 0.35f && speedKmh > 25f && now - lastLockup > 550) { playOneShot("lockup", 0.50f); lastLockup = now }
        }
        prevThrottle = throttle
        if (pitState == Snap.PIT_IN_BOX && prevPitState != Snap.PIT_IN_BOX && now - lastPitGun > 600) {
            playOneShot("pit_gun", 0.85f); lastPitGun = now
        }
        prevPitState = pitState
        val call = snap[Snap.CALLOUT_ID].toInt()
        if (call != prevCallout && call != 0) {
            when (call) {
                Snap.CALLOUT_LIGHTS_OUT -> playOneShot("start_lights_out", 0.9f)
                Snap.CALLOUT_PERSONAL_BEST, Snap.CALLOUT_FASTEST_LAP -> playOneShot("drs_chime", 0.65f)
                Snap.CALLOUT_YELLOW, Snap.CALLOUT_VSC, Snap.CALLOUT_SAFETY_CAR -> playOneShot("alert_high", 0.7f)
                Snap.CALLOUT_PENALTY, Snap.CALLOUT_TRACK_LIMITS, Snap.CALLOUT_JUMP_START -> playOneShot("alert_beep", 0.7f)
                Snap.CALLOUT_CHEQUERED -> playOneShot("start_tone_high", 0.8f)
            }
            prevCallout = call
        }
        val flag = snap[Snap.FLAG_STATE].toInt()
        if (flag != prevFlag && flag != Snap.FLAG_GREEN) playOneShot("alert_high", 0.55f)
        prevFlag = flag
    }

    fun pauseEngine(paused: Boolean) { enginePaused = paused }
    fun stopEngine() { engineActive = false; enginePaused = false }
    fun onHostPause() { hostResumed = false; enginePaused = true }
    fun onHostResume() { hostResumed = true; enginePaused = false }

    fun release() {
        running = false
        engineActive = false
        try { engineThread?.join(400) } catch (_: Throwable) { }
        try { track?.release() } catch (_: Throwable) { }
        while (true) {
            val t = oneShots.poll() ?: break
            try { t.first.release() } catch (_: Throwable) { }
        }
    }
}
