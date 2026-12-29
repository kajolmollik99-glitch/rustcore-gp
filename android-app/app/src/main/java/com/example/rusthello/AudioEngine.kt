package com.example.rusthello

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.Process
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 48 kHz stereo procedural audio. Everything is synthesised on a dedicated
 * urgent-audio thread into one pre-allocated block buffer (no per-block allocation):
 *  - player V6 hybrid harmonic engine, turbo whistle, limiter flutter and shift cuts
 *  - kerb rumble, wheel-lock scrub, gravel/barrier crunch and wind noise
 *  - five rival engines with distance attenuation, Doppler pitch and stereo panning
 */
class AudioEngine {
    companion object {
        private const val SAMPLE_RATE = 48000
        private const val BLOCK_FRAMES = 256
        private const val TAU = (PI * 2.0).toFloat()
        private const val RIVALS = 5
        private const val DOPPLER_C = 700f
    }

    private val lock = Any()

    // Shared state written on the render thread and copied once per audio block.
    @Volatile
    private var muted = false
    private var rpm = 4000f
    private var throttle = 0f
    private var speedKmh = 0f
    private var gear = 1
    private var wheelLock = 0f
    private var surface = 0
    private var vibration = 0f
    private var revLimiter = false
    private var ersDeploying = false
    private var equippedDrs = false
    private var gearCut = 0f
    private var lastGear = 1
    private val rivalActive = BooleanArray(RIVALS)
    private val rivalGain = FloatArray(RIVALS)
    private val rivalPan = FloatArray(RIVALS)
    private val rivalPitch = FloatArray(RIVALS)
    private val rivalFreq = FloatArray(RIVALS)

    // Audio-thread copies.
    private val mixActive = BooleanArray(RIVALS)
    private val mixGain = FloatArray(RIVALS)
    private val mixPan = FloatArray(RIVALS)
    private val mixPitch = FloatArray(RIVALS)
    private val mixFreq = FloatArray(RIVALS)
    private val rivalPhase = FloatArray(RIVALS)
    private val rivalGainSm = FloatArray(RIVALS)
    private val rivalPitchSm = FloatArray(RIVALS)
    private val rivalFreqSm = FloatArray(RIVALS)

    @Volatile
    private var running = false

    @Volatile
    private var paused = true

    private var thread: Thread? = null
    private var track: AudioTrack? = null
    private val pcm = ShortArray(BLOCK_FRAMES * 2)
    private var audioFailed = false

    // Synth state.
    private var enginePhase = 0f
    private var turboPhase = 0f
    private var rumblePhase = 0f
    private var crunchPhase = 0f
    private var scrubLp = 0f
    private var scrubSlow = 0f
    private var noiseLp = 0f
    private var windLp = 0f
    private var noiseState = 0x13579BDF
    private var engineRpmSm = 4000f
    private var masterGain = 0f

    /** Called every render frame with the current flat snapshot. */
    fun updateState(curr: FloatArray, playerX: Float, playerZ: Float, heading: Float) {
        if (curr.size < Snap.LEN) return
        val newGear = curr[Snap.GEAR].toInt().coerceIn(1, 8)
        synchronized(lock) {
            rpm = curr[Snap.RPM].coerceIn(0f, 15500f)
            throttle = curr[Snap.THROTTLE].coerceIn(0f, 1f)
            speedKmh = max(0f, curr[Snap.SPEED_KMH])
            gear = newGear
            wheelLock = curr[Snap.WHEEL_LOCK].coerceIn(0f, 1f)
            surface = curr[Snap.SURFACE].toInt()
            vibration = curr[Snap.VIBRATION].coerceIn(0f, 1.5f)
            revLimiter = curr[Snap.REV_LIMITER] > 0.5f
            ersDeploying = curr[Snap.ERS_DEPLOYING] > 0.5f
            equippedDrs = curr[Snap.DRS_STATE] > 1.5f
            if (newGear != lastGear) {
                lastGear = newGear
                gearCut = 1f
            }

            val fx = cos(heading)
            val fz = sin(heading)
            // Right-hand normal for the 2D (x, y=z) plane.
            val rx = -fz
            val rz = fx
            val pSpeed = speedKmh / 3.6f
            val pvx = fx * pSpeed
            val pvz = fz * pSpeed

            for (i in 0 until RIVALS) {
                val base = Snap.rivalBase(i)
                val active = curr[base + Snap.RIVAL_ACTIVE] > 0.5f
                rivalActive[i] = active
                if (!active) {
                    rivalGain[i] = 0f
                    rivalPan[i] = 0f
                    rivalPitch[i] = 1f
                    rivalFreq[i] = 90f
                    continue
                }
                val wx = curr[base + Snap.RIVAL_X] - playerX
                val wz = curr[base + Snap.RIVAL_Y] - playerZ
                val dist = sqrt(wx * wx + wz * wz)
                val inv = 1f / max(dist, 0.5f)
                val nx = wx * inv
                val nz = wz * inv
                val pan = (wx * rx + wz * rz) * inv
                val rKmh = max(0f, curr[base + Snap.RIVAL_SPEED])
                val rHeading = curr[base + Snap.RIVAL_HEADING]
                val rSpd = rKmh / 3.6f
                val rvx = cos(rHeading) * rSpd
                val rvz = sin(rHeading) * rSpd
                val radial = (rvx - pvx) * nx + (rvz - pvz) * nz
                val doppler = (DOPPLER_C / (DOPPLER_C + radial)).coerceIn(0.70f, 1.32f)
                // Nearby pass-by is loud; far cars fade smoothly to silence at 110 m.
                val gain = if (dist >= 110f) 0f else (1f / (1f + dist * 0.085f)) *
                    ((110f - dist) / 110f).coerceIn(0f, 1f) * 0.75f
                rivalActive[i] = gain > 0.004f
                rivalGain[i] = gain
                rivalPan[i] = pan.coerceIn(-1f, 1f)
                rivalPitch[i] = doppler
                // Rival V6 pitch rises with road speed, harmonics handled in synth.
                rivalFreq[i] = 72f + rKmh * 1.28f
            }
        }
    }

    fun setMuted(mute: Boolean) {
        muted = mute
    }

    fun start() {
        if (audioFailed) return
        synchronized(this) {
            paused = false
            if (thread?.isAlive == true) {
                try {
                    if (track?.playState != AudioTrack.PLAYSTATE_PLAYING) track?.play()
                } catch (_: Throwable) {
                }
                return
            }
            if (!createTrack()) {
                audioFailed = true
                return
            }
            running = true
            thread = Thread({ synthLoop() }, "rustcore-audio").apply {
                isDaemon = true
                start()
            }
        }
    }

    fun pause() {
        paused = true
        try {
            track?.pause()
        } catch (_: Throwable) {
        }
    }

    fun release() {
        running = false
        paused = true
        val t = thread
        try {
            track?.pause()
        } catch (_: Throwable) {
        }
        if (t != null && t !== Thread.currentThread()) {
            try {
                t.join(350)
            } catch (_: InterruptedException) {
            }
        }
        thread = null
        try {
            track?.stop()
        } catch (_: Throwable) {
        }
        try {
            track?.release()
        } catch (_: Throwable) {
        }
        track = null
    }

    private fun createTrack(): Boolean {
        return try {
            val minBytes = AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBytes <= 0) return false
            val bufferBytes = max(minBytes, BLOCK_FRAMES * 4 * 4)
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .build()
            val builder = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            }
            val t = builder.build()
            if (t.state != AudioTrack.STATE_INITIALIZED) {
                t.release()
                false
            } else {
                track = t
                t.play()
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun synthLoop() {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        } catch (_: Throwable) {
        }
        while (running) {
            if (paused) {
                try {
                    Thread.sleep(8)
                } catch (_: InterruptedException) {
                }
                continue
            }
            val t = track ?: break
            try {
                if (t.playState != AudioTrack.PLAYSTATE_PLAYING) t.play()
            } catch (_: Throwable) {
            }
            fillBlock()
            try {
                val written = t.write(pcm, 0, pcm.size)
                if (written < 0) {
                    // Device hiccup: back off briefly instead of spinning.
                    Thread.sleep(4)
                }
            } catch (_: Throwable) {
                try {
                    Thread.sleep(8)
                } catch (_: InterruptedException) {
                }
            }
        }
    }

    private var nRpm = 4000f
    private var nThrottle = 0f
    private var nSpeed = 0f
    private var nWheelLock = 0f
    private var nSurface = 0
    private var nVibration = 0f
    private var nLimiter = false
    private var nErs = false
    private var nDrs = false
    private var nGearCut = 0f

    private fun copyState() {
        synchronized(lock) {
            nRpm = rpm
            nThrottle = throttle
            nSpeed = speedKmh
            nWheelLock = wheelLock
            nSurface = surface
            nVibration = vibration
            nLimiter = revLimiter
            nErs = ersDeploying
            nDrs = equippedDrs
            nGearCut = gearCut
            gearCut *= 0.22f
            for (i in 0 until RIVALS) {
                mixActive[i] = rivalActive[i]
                mixGain[i] = rivalGain[i]
                mixPan[i] = rivalPan[i]
                mixPitch[i] = rivalPitch[i]
                mixFreq[i] = rivalFreq[i]
            }
        }
    }

    private fun nextNoise(): Float {
        var x = noiseState
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        noiseState = x
        return ((x ushr 8) and 0xFFFF) / 32768f - 1f
    }

    private fun fillBlock() {
        copyState()
        val dt = 1f / SAMPLE_RATE
        val blockSec = BLOCK_FRAMES.toFloat() / SAMPLE_RATE
        val targetGain = if (muted || paused) 0f else 1f
        var gain = masterGain
        // Linear fade over one block (~5.3 ms) prevents mute/pause clicks.
        val gainStep = (targetGain - gain) / BLOCK_FRAMES.toFloat()

        // Smooth control values once per block to avoid zipper noise.
        engineRpmSm += (nRpm - engineRpmSm) * 0.35f
        val k = 1f - exp(-blockSec * 12f)
        var cut = nGearCut
        for (i in 0 until RIVALS) {
            val target = if (mixActive[i]) mixGain[i] else 0f
            rivalGainSm[i] += (target - rivalGainSm[i]) * k
            rivalPitchSm[i] += (mixPitch[i] - rivalPitchSm[i]) * k
            rivalFreqSm[i] += (mixFreq[i] - rivalFreqSm[i]) * k
        }

        val rpmNorm = (engineRpmSm / 15000f).coerceIn(0f, 1.05f)
        val firing = (engineRpmSm / 20f).coerceIn(55f, 880f) // V6 four-stroke firing frequency
        val engineInc = TAU * firing / SAMPLE_RATE
        val turboInc = TAU * (2400f + engineRpmSm * 0.17f) / SAMPLE_RATE
        val speedFrac = (nSpeed / 330f).coerceIn(0f, 1f)
        val speedNorm = speedFrac.coerceIn(0f, 1f)
        val load = (0.16f + 0.36f * nThrottle + 0.10f * rpmNorm).coerceIn(0f, 0.9f)
        val cutFactor = 1f - 0.78f * cut.coerceIn(0f, 1f)
        val limiterFlutter = if (nLimiter) 0.55f + 0.45f * sin(enginePhase * 0.25f) else 1f
        val vibration = nVibration
        val scraping = nSurface == 2 || nSurface == 3
        val onKerb = nSurface == 1 || vibration > 0.55f
        val whistleGain = (0.022f + 0.05f * nThrottle) * (0.35f + 0.65f * rpmNorm)
        val scrubGain = nWheelLock * (0.12f + 0.16f * speedNorm)
        val gravelGain = if (scraping) (0.14f + 0.22f * speedNorm) else 0f
        val kerbGain = if (onKerb) (0.07f + 0.15f * min(1f, vibration)) else 0f
        val windGain = speedNorm * speedNorm * 0.065f
        val turboPhaseInc = turboInc
        val enginePhaseInc = engineInc

        for (i in 0 until RIVALS) {
            if (rivalGainSm[i] < 0.0005f) mixActive[i] = false
        }

        var sLp = scrubLp
        var sSlow = scrubSlow
        var nLp = noiseLp
        var wLp = windLp
        var ePhase = enginePhase
        var tPhase = turboPhase
        var rPhase = rumblePhase
        var cPhase = crunchPhase

        for (frame in 0 until BLOCK_FRAMES) {
            gain += gainStep
            if ((frame and 31) == 0) {
                // gentle re-smoothing inside the block
                for (i in 0 until RIVALS) {
                    if (mixActive[i]) {
                        rivalGainSm[i] += (mixGain[i] - rivalGainSm[i]) * 0.25f
                        rivalPitchSm[i] += (mixPitch[i] - rivalPitchSm[i]) * 0.25f
                        rivalFreqSm[i] += (mixFreq[i] - rivalFreqSm[i]) * 0.25f
                    } else {
                        rivalGainSm[i] *= 0.7f
                    }
                }
            }
            cut *= 0.9993f

            val noise = nextNoise()
            // Noise filters: fast low-pass for crunch, slow low-pass for exhaust body.
            nLp += (noise - nLp) * 0.22f
            sLp += (noise - sLp) * 0.55f
            sSlow += (sLp - sSlow) * 0.045f
            wLp += (noise - wLp) * 0.012f
            val band = sLp - sSlow
            val wind = wLp * windGain

            // Player V6 three-plane harmonic stack.
            val s1 = sin(ePhase)
            val s2 = sin(2f * ePhase + 0.35f)
            val s3 = sin(3f * ePhase + 0.9f)
            val s5 = sin(5f * ePhase + 0.2f)
            val sHalf = sin(0.5f * ePhase)
            val engine = (s1 * 0.42f + s3 * 0.30f + s2 * 0.17f + s5 * 0.075f + sHalf * 0.12f) *
                load * cutFactor * limiterFlutter
            ePhase += enginePhaseInc
            if (ePhase > TAU * 64f) ePhase -= TAU * 64f

            // Turbo whistle with a little RPM flutter.
            val whistle = sin(tPhase + 0.8f * sin(tPhase * 0.25f)) * whistleGain * cutFactor
            tPhase += turboPhaseInc
            if (tPhase > TAU * 64f) tPhase -= TAU * 64f

            // ERS electric whine layered lightly while deploying.
            val ers = if (nErs) sin(tPhase * 1.5f) * 0.018f * nThrottle else 0f
            val drs = if (nDrs) band * 0.025f * speedNorm else 0f

            // Exhaust body noise / off-throttle overrun.
            val exhaust = nLp * (0.055f + 0.10f * nThrottle + if (nThrottle < 0.1f) 0.07f * rpmNorm else 0f) *
                cutFactor * limiterFlutter

            // Kerb rumble and gravel crunch.
            val rumble = if (kerbGain > 0f) {
                rPhase += TAU * (48f + 22f * speedNorm) / SAMPLE_RATE
                if (rPhase > TAU * 64f) rPhase -= TAU * 64f
                (sin(rPhase) * 0.55f + band * 0.9f) * kerbGain
            } else 0f
            val crunch = if (gravelGain > 0f) {
                cPhase += TAU * (24f + 28f * speedNorm) / SAMPLE_RATE
                if (cPhase > TAU * 64f) cPhase -= TAU * 64f
                (abs(sin(cPhase)) * 0.55f + 0.45f) * band * gravelGain
            } else 0f

            val scrub = band * scrubGain * (0.55f + 0.45f * abs(sin(rPhase * 0.5f + 1.3f)))

            var mixL = (engine + whistle + ers + exhaust + rumble + crunch + scrub) * 0.74f
            var mixR = (engine + whistle + ers + exhaust + rumble + crunch - scrub * 0.15f) * 0.74f
            mixL += wind
            mixR += wind * 0.92f + drs

            // Rival V6 engines, pan and Doppler.
            for (i in 0 until RIVALS) {
                val g = rivalGainSm[i]
                if (!mixActive[i] || g < 0.0004f) continue
                val freq = max(35f, rivalFreqSm[i] * rivalPitchSm[i])
                var rp = rivalPhase[i]
                val base = sin(rp) * 0.55f + sin(2f * rp + 0.5f) * 0.28f + sin(3f * rp + 0.2f) * 0.12f
                rp += TAU * freq / SAMPLE_RATE
                if (rp > TAU * 32f) rp -= TAU * 32f
                rivalPhase[i] = rp
                val pan = mixPan[i].coerceIn(-1f, 1f)
                val gl = sqrt(0.5f * (1f - pan))
                val gr = sqrt(0.5f * (1f + pan))
                val v = base * g * 0.24f
                mixL += v * gl
                mixR += v * gr
            }

            mixL *= gain
            mixR *= gain
            // Soft saturation keeps hard sum of 6 cars from clipping.
            val outL = mixL / (1f + abs(mixL))
            val outR = mixR / (1f + abs(mixR))
            val idx = frame * 2
            pcm[idx] = (outL * 29000f).toInt().coerceIn(-32768, 32767).toShort()
            pcm[idx + 1] = (outR * 29000f).toInt().coerceIn(-32768, 32767).toShort()
        }

        // Save filter and oscillator state.
        scrubLp = sLp
        scrubSlow = sSlow
        noiseLp = nLp
        windLp = wLp
        enginePhase = ePhase
        turboPhase = tPhase
        rumblePhase = rPhase
        crunchPhase = cPhase
        masterGain = targetGain
    }
}
