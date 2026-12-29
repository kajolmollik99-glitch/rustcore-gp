package com.example.rusthello

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * OpenGL ES 3.0 renderer: directional 3x3 PCF shadows, metallic-roughness PBR-ish
 * shader, procedural textured track, detailed F1 cars, skid-block sparks, exhaust
 * glow/heat shimmer sprites and a smoothed velocity-lead 2.5D camera.
 *
 * Poses and camera are interpolated with the controller's frame alpha between
 * fixed 60 Hz Rust snapshots. All GPU buffers/pools are created once in
 * [onSurfaceCreated]; per-frame code only reuses pre-allocated arrays.
 */
class GameRenderer(
    private val activity: MainActivity,
    private val controller: GameController,
    private val preset: GraphicsPreset
) : GLSurfaceView.Renderer {

    companion object {
        private const val TAG = "RustCoreGP"
        private const val CAR_COUNT = 6
        private const val RIVAL_COUNT = 5
        private const val RAD2DEG = (180.0 / PI).toFloat()
        private const val FOV_Y = 42f
        private const val CAMERA_ELEVATION_DEG = 61.5f
        private const val CAMERA_ELEV_RAD = 61.5f * (PI.toFloat() / 180f)
        private const val VISIBLE_SPAN_COEFF = 0.7678f // 2 * tan(FOV/2)
        private const val SHADOW_HALF_EXTENT = 55f
        private const val MAX_SPARKS = 192
        private const val MAX_SPRITES = 384
        private const val SPRITE_STRIDE = 10 // pos3 uv2 rgba4 mode1
        private const val SPRITE_FLOATS_PER_QUAD = 6 * SPRITE_STRIDE
        private const val SUN_DISTANCE = 120f
        private const val SHADOW_FAR = 250f

        private val SUN_DIR = floatArrayOf(0.42f, 0.82f, 0.39f).also { v ->
            val l = kotlin.math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
            v[0] /= l; v[1] /= l; v[2] /= l
        }

        @Volatile
        private var cachedAtlas: TextureAtlas? = null

        @Volatile
        private var cachedTrackData: TrackData? = null

        private fun getAtlas(): TextureAtlas {
            var a = cachedAtlas
            if (a == null) {
                synchronized(GameRenderer::class.java) {
                    a = cachedAtlas
                    if (a == null) {
                        a = TextureAtlas()
                        cachedAtlas = a
                    }
                }
            }
            return a!!
        }

        private fun getTrackData(activity: MainActivity): TrackData {
            var d = cachedTrackData
            if (d == null) {
                synchronized(GameRenderer::class.java) {
                    d = cachedTrackData
                    if (d == null) {
                        d = TrackData(activity.nativeTrackGeometry())
                        cachedTrackData = d
                    }
                }
            }
            return d!!
        }
    }

    private var atlas: TextureAtlas? = null
    private var track: TrackMeshes? = null
    private var carAssets: CarAssets? = null

    private var mainProgram = 0
    private var shadowProgram = 0
    private var spriteProgram = 0
    private var uMainModel = -1
    private var uMainViewProj = -1
    private var uMainLightVP = -1
    private var uMainAlbedoMap = -1
    private var uMainNormalRoughMap = -1
    private var uMainShadowMap = -1
    private var uMainCameraPos = -1
    private var uMainSunDir = -1
    private var uMainSunColor = -1
    private var uMainSkyColor = -1
    private var uMainGroundColor = -1
    private var uMainTint = -1
    private var uMainEmissive = -1
    private var uMainRoughness = -1
    private var uMainMetallic = -1
    private var uMainUseTextures = -1
    private var uMainShadowTexel = -1
    private var uMainShadowStrength = -1
    private var uShadowModel = -1
    private var uShadowLightVP = -1
    private var uSpriteViewProj = -1
    private var uSpriteTime = -1

    private var viewportW = 0
    private var viewportH = 0
    private var shadowSize = 1024
    private var shadowFbo = 0
    private var shadowTex = 0
    private var shadowsReady = false
    private var lastFrameNanos = 0L
    private var sceneReady = false
    private var lastCameraToken = -1
    private var visDt = 0f

    private var anisoSupported = false
    private var glMaxAniso = 1f

    // Reused matrices.
    private val viewM = FloatArray(16)
    private val projM = FloatArray(16)
    private val viewProjM = FloatArray(16)
    private val lightViewM = FloatArray(16)
    private val lightProjM = FloatArray(16)
    private val lightVPM = FloatArray(16)
    private val identityM = FloatArray(16)
    private val tmpInVec = FloatArray(4)
    private val tmpOutVec = FloatArray(4)
    private val carMats = Array(CAR_COUNT) { FloatArray(16) }
    private val wheelMats = Array(CAR_COUNT * 4) { FloatArray(16) }
    private val flapMats = Array(CAR_COUNT) { FloatArray(16) }

    // Interpolated car state.
    private val carActive = BooleanArray(CAR_COUNT) { it == 5 }
    private val carX = FloatArray(CAR_COUNT)
    private val carZ = FloatArray(CAR_COUNT)
    private val carY = FloatArray(CAR_COUNT) { 0.025f }
    private val carHeading = FloatArray(CAR_COUNT)
    private val carSpeed = FloatArray(CAR_COUNT)
    private val carSteer = FloatArray(CAR_COUNT)
    private val carBrake = FloatArray(CAR_COUNT)
    private val carDrsOpen = FloatArray(CAR_COUNT)
    private val carSpin = FloatArray(CAR_COUNT)
    private val carCompound = IntArray(CAR_COUNT) { 1 }

    // Camera.
    private var cameraReady = false
    private var camTargetX = 0f
    private var camTargetZ = 0f
    private var camDist = 190f
    private var camEyeX = 0f
    private var camEyeY = 150f
    private var camEyeZ = 100f
    private var camRightX = 1f
    private var camRightY = 0f
    private var camRightZ = 0f
    private var camUpX = 0f
    private var camUpY = 1f
    private var camUpZ = 0f

    // Spark pool.
    private val sparkX = FloatArray(MAX_SPARKS)
    private val sparkY = FloatArray(MAX_SPARKS)
    private val sparkZ = FloatArray(MAX_SPARKS)
    private val sparkVx = FloatArray(MAX_SPARKS)
    private val sparkVy = FloatArray(MAX_SPARKS)
    private val sparkVz = FloatArray(MAX_SPARKS)
    private val sparkLife = FloatArray(MAX_SPARKS)
    private val sparkMaxLife = FloatArray(MAX_SPARKS)
    private val sparkSize = FloatArray(MAX_SPARKS)
    private var sparkCursor = 0
    private var sparkAccum = 0f
    private var rngState = 0x1234567

    // Sprite dynamic buffer (one pre-allocated VBO/array, updated with glBufferSubData).
    private var spriteVao = 0
    private var spriteVbo = 0
    private var spriteFloatCount = 0
    private val spriteVertices = FloatArray(MAX_SPRITES * SPRITE_FLOATS_PER_QUAD)
    private val spriteScratch: FloatBuffer = ByteBuffer
        .allocateDirect(MAX_SPRITES * SPRITE_FLOATS_PER_QUAD * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()

    // ------------------------------------------------------------------
    // GLSurfaceView.Renderer lifecycle
    // ------------------------------------------------------------------

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        Matrix.setIdentityM(identityM, 0)
        val version = GLES30.glGetString(GLES30.GL_VERSION) ?: "unknown"
        var extensions = GLES30.glGetString(GLES30.GL_EXTENSIONS) ?: ""
        if (extensions.isEmpty()) {
            // Some ES3 drivers only expose the indexed extension list.
            val numExt = IntArray(1)
            GLES30.glGetIntegerv(GLES30.GL_NUM_EXTENSIONS, numExt, 0)
            if (numExt[0] > 0) {
                val sb = StringBuilder()
                for (i in 0 until numExt[0]) {
                    val e = GLES30.glGetStringi(GLES30.GL_EXTENSIONS, i)
                    if (e != null) {
                        sb.append(e).append(' ')
                    }
                }
                extensions = sb.toString()
            }
        }
        anisoSupported = extensions.contains("GL_EXT_texture_filter_anisotropic")
        glMaxAniso = 1f
        if (anisoSupported) {
            val arr = FloatArray(1)
            GLES30.glGetFloatv(TextureAtlas.GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT, arr, 0)
            glMaxAniso = if (arr[0].isFinite() && arr[0] > 1f) arr[0] else 1f
        }
        Log.i(TAG, "GLES $version | preset=${preset.label} | aniso=${if (anisoSupported) min(preset.maxAnisotropy, glMaxAniso) else 1f}x")

        mainProgram = Shaders.createProgram(Shaders.MAIN_VERT, Shaders.MAIN_FRAG)
        shadowProgram = Shaders.createProgram(Shaders.SHADOW_VERT, Shaders.SHADOW_FRAG)
        spriteProgram = Shaders.createProgram(Shaders.SPRITE_VERT, Shaders.SPRITE_FRAG)
        cacheUniforms()
        setupSpriteBuffer()

        atlas = getAtlas().also {
            it.upload(preset.maxAnisotropy, anisoSupported, glMaxAniso)
        }
        val td = getTrackData(activity)
        // A new EGL context invalidates every previous GPU handle, so recreate
        // all GPU-side meshes from the cached CPU descriptions.
        track = buildTrackMeshes(td)
        carAssets = buildCarAssets()
        setupShadowFramebuffer(preset.shadowSize)

        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glDisable(GLES30.GL_BLEND)
        lastFrameNanos = 0L
        sceneReady = false
        cameraReady = false
        lastCameraToken = -1
        clearSparks()
    }

    private fun cacheUniforms() {
        uMainModel = GLES30.glGetUniformLocation(mainProgram, "uModel")
        uMainViewProj = GLES30.glGetUniformLocation(mainProgram, "uViewProj")
        uMainLightVP = GLES30.glGetUniformLocation(mainProgram, "uLightVP")
        uMainAlbedoMap = GLES30.glGetUniformLocation(mainProgram, "uAlbedoMap")
        uMainNormalRoughMap = GLES30.glGetUniformLocation(mainProgram, "uNormalRoughMap")
        uMainShadowMap = GLES30.glGetUniformLocation(mainProgram, "uShadowMap")
        uMainCameraPos = GLES30.glGetUniformLocation(mainProgram, "uCameraPos")
        uMainSunDir = GLES30.glGetUniformLocation(mainProgram, "uSunDir")
        uMainSunColor = GLES30.glGetUniformLocation(mainProgram, "uSunColor")
        uMainSkyColor = GLES30.glGetUniformLocation(mainProgram, "uSkyColor")
        uMainGroundColor = GLES30.glGetUniformLocation(mainProgram, "uGroundColor")
        uMainTint = GLES30.glGetUniformLocation(mainProgram, "uTint")
        uMainEmissive = GLES30.glGetUniformLocation(mainProgram, "uEmissive")
        uMainRoughness = GLES30.glGetUniformLocation(mainProgram, "uRoughness")
        uMainMetallic = GLES30.glGetUniformLocation(mainProgram, "uMetallic")
        uMainUseTextures = GLES30.glGetUniformLocation(mainProgram, "uUseTextures")
        uMainShadowTexel = GLES30.glGetUniformLocation(mainProgram, "uShadowTexel")
        uMainShadowStrength = GLES30.glGetUniformLocation(mainProgram, "uShadowStrength")

        GLES30.glUseProgram(mainProgram)
        GLES30.glUniform1i(uMainAlbedoMap, 0)
        GLES30.glUniform1i(uMainNormalRoughMap, 1)
        GLES30.glUniform1i(uMainShadowMap, 2)

        uShadowModel = GLES30.glGetUniformLocation(shadowProgram, "uModel")
        uShadowLightVP = GLES30.glGetUniformLocation(shadowProgram, "uLightVP")
        uSpriteViewProj = GLES30.glGetUniformLocation(spriteProgram, "uViewProj")
        uSpriteTime = GLES30.glGetUniformLocation(spriteProgram, "uTime")
        GLES30.glUseProgram(0)
    }

    private fun setupSpriteBuffer() {
        val vaoArr = IntArray(1)
        val bufArr = IntArray(1)
        GLES30.glGenVertexArrays(1, vaoArr, 0)
        GLES30.glGenBuffers(1, bufArr, 0)
        spriteVao = vaoArr[0]
        spriteVbo = bufArr[0]
        GLES30.glBindVertexArray(spriteVao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, spriteVbo)
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER,
            spriteVertices.size * 4,
            null,
            GLES30.GL_DYNAMIC_DRAW
        )
        val stride = SPRITE_STRIDE * 4
        GLES30.glEnableVertexAttribArray(Shaders.SPR_ATTR_POS)
        GLES30.glVertexAttribPointer(Shaders.SPR_ATTR_POS, 3, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(Shaders.SPR_ATTR_UV)
        GLES30.glVertexAttribPointer(Shaders.SPR_ATTR_UV, 2, GLES30.GL_FLOAT, false, stride, 12)
        GLES30.glEnableVertexAttribArray(Shaders.SPR_ATTR_COLOR)
        GLES30.glVertexAttribPointer(Shaders.SPR_ATTR_COLOR, 4, GLES30.GL_FLOAT, false, stride, 20)
        GLES30.glEnableVertexAttribArray(Shaders.SPR_ATTR_MODE)
        GLES30.glVertexAttribPointer(Shaders.SPR_ATTR_MODE, 1, GLES30.GL_FLOAT, false, stride, 36)
        GLES30.glBindVertexArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    private fun setupShadowFramebuffer(size: Int) {
        shadowSize = size
        shadowsReady = false
        val texArr = IntArray(1)
        val fboArr = IntArray(1)
        GLES30.glGenTextures(1, texArr, 0)
        GLES30.glGenFramebuffers(1, fboArr, 0)
        shadowTex = texArr[0]
        shadowFbo = fboArr[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shadowTex)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_DEPTH_COMPONENT24,
            size, size, 0, GLES30.GL_DEPTH_COMPONENT, GLES30.GL_UNSIGNED_INT, null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, shadowFbo)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT,
            GLES30.GL_TEXTURE_2D, shadowTex, 0
        )
        GLES30.glDrawBuffers(1, intArrayOf(GLES30.GL_NONE), 0)
        GLES30.glReadBuffer(GLES30.GL_NONE)
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        shadowsReady = status == GLES30.GL_FRAMEBUFFER_COMPLETE
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        if (!shadowsReady) {
            Log.w(TAG, "Shadow FBO incomplete (0x${Integer.toHexString(status)}), shadows disabled")
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewportW = width
        viewportH = height
        GLES30.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        val now = System.nanoTime()
        val dt = if (lastFrameNanos == 0L) {
            0f
        } else {
            ((now - lastFrameNanos) / 1_000_000_000.0).toFloat().coerceIn(0f, 0.05f)
        }
        lastFrameNanos = now

        controller.advance(dt)
        visDt = if (controller.menuOpen) 0f else dt
        if (viewportW <= 0 || viewportH <= 0) return

        updateScene()
        updateParticles()
        renderShadowPass()
        renderMainPass()
        renderSprites()
    }

    // ------------------------------------------------------------------
    // Pose interpolation, camera and shadow matrix
    // ------------------------------------------------------------------

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    private fun lerpAngle(a: Float, b: Float, t: Float): Float {
        var d = b - a
        while (d > PI.toFloat()) d -= (PI * 2.0).toFloat()
        while (d < -PI.toFloat()) d += (PI * 2.0).toFloat()
        return a + d * t
    }

    private fun updateScene() {
        val prev = controller.prevSnap
        val curr = controller.currSnap
        if (prev.size < Snap.LEN || curr.size < Snap.LEN) return
        val alpha = controller.alpha.coerceIn(0f, 1f)

        if (controller.cameraResetToken != lastCameraToken) {
            lastCameraToken = controller.cameraResetToken
            cameraReady = false
            clearSparks()
        }

        // Player is car index 5, rivals are 0..4.
        val playerIdx = 5
        val px = lerp(prev[Snap.X], curr[Snap.X], alpha)
        val pz = lerp(prev[Snap.Y], curr[Snap.Y], alpha)
        val ph = lerpAngle(prev[Snap.HEADING], curr[Snap.HEADING], alpha)
        carActive[playerIdx] = true
        carX[playerIdx] = px
        carZ[playerIdx] = pz
        carHeading[playerIdx] = ph
        carY[playerIdx] = 0.025f
        carSpeed[playerIdx] = max(0f, lerp(prev[Snap.SPEED_KMH], curr[Snap.SPEED_KMH], alpha)) / 3.6f
        carSteer[playerIdx] = lerp(prev[Snap.STEER], curr[Snap.STEER], alpha).coerceIn(-1f, 1f)
        carBrake[playerIdx] = lerp(prev[Snap.BRAKE], curr[Snap.BRAKE], alpha).coerceIn(0f, 1f)
        carCompound[playerIdx] = curr[Snap.COMPOUND].toInt().coerceIn(0, 2)
        val playerDrs = if (curr[Snap.DRS_STATE] > 1.5f) 1f else 0f

        for (i in 0 until RIVAL_COUNT) {
            val base = Snap.rivalBase(i)
            val active = curr[base + Snap.RIVAL_ACTIVE] > 0.5f
            carActive[i] = active
            if (!active) {
                carDrsOpen[i] = 0f
                continue
            }
            val wasActive = prev[base + Snap.RIVAL_ACTIVE] > 0.5f
            if (wasActive) {
                carX[i] = lerp(prev[base + Snap.RIVAL_X], curr[base + Snap.RIVAL_X], alpha)
                carZ[i] = lerp(prev[base + Snap.RIVAL_Y], curr[base + Snap.RIVAL_Y], alpha)
                carHeading[i] = lerpAngle(prev[base + Snap.RIVAL_HEADING], curr[base + Snap.RIVAL_HEADING], alpha)
            } else {
                carX[i] = curr[base + Snap.RIVAL_X]
                carZ[i] = curr[base + Snap.RIVAL_Y]
                carHeading[i] = curr[base + Snap.RIVAL_HEADING]
            }
            carY[i] = 0.025f
            carSpeed[i] = if (wasActive) {
                max(0f, lerp(prev[base + Snap.RIVAL_SPEED], curr[base + Snap.RIVAL_SPEED], alpha)) / 3.6f
            } else {
                max(0f, curr[base + Snap.RIVAL_SPEED]) / 3.6f
            }
            carSteer[i] = 0f
            carBrake[i] = 0f
            carCompound[i] = 1
        }
        carDrsOpen[playerIdx] = smoothToward(carDrsOpen[playerIdx], playerDrs, 11f)

        for (i in 0 until RIVAL_COUNT) {
            carDrsOpen[i] = if (carActive[i]) smoothToward(carDrsOpen[i], 0f, 11f) else 0f
        }

        // Wheel spin accumulates with road speed. Scale by dt.
        for (c in 0 until CAR_COUNT) {
            if (!carActive[c]) continue
            var spin = carSpin[c] + (carSpeed[c] / 0.36f) * visDt
            if (spin > (PI * 200.0).toFloat()) spin -= (PI * 200.0).toFloat()
            carSpin[c] = spin

            val m = carMats[c]
            Matrix.setIdentityM(m, 0)
            Matrix.translateM(m, 0, carX[c], carY[c], carZ[c])
            Matrix.rotateM(m, 0, (PI.toFloat() * 0.5f - carHeading[c]) * RAD2DEG, 0f, 1f, 0f)

            for (w in 0 until 4) {
                val lx = if ((w and 1) == 0) 0.80f else -0.80f
                val lz = if (w < 2) 1.75f else -1.75f
                val wm = wheelMats[c * 4 + w]
                Matrix.translateM(wm, 0, m, 0, lx, 0.36f, lz)
                if (w < 2) {
                    Matrix.rotateM(wm, 0, -carSteer[c] * 34f, 0f, 1f, 0f)
                }
                Matrix.rotateM(wm, 0, carSpin[c] * RAD2DEG, 1f, 0f, 0f)
            }
            val fm = flapMats[c]
            Matrix.translateM(fm, 0, m, 0, 0f, 1.045f, -2.48f)
            Matrix.rotateM(fm, 0, carDrsOpen[c] * 62f, 1f, 0f, 0f)
        }

        // Velocity-lead 2.5D camera, smoothed per render frame after pose interpolation.
        val pxNow = carX[playerIdx]
        val pzNow = carZ[playerIdx]
        val phNow = carHeading[playerIdx]
        val speedKmh = max(0f, lerp(prev[Snap.SPEED_KMH], curr[Snap.SPEED_KMH], alpha))
        val speedFrac = (speedKmh / 330f).coerceIn(0f, 1f)
        val lead = (6f + carSpeed[playerIdx] * 0.46f).coerceAtMost(36f)
        val tx = pxNow + cos(phNow) * lead
        val tz = pzNow + sin(phNow) * lead
        val span = 132f + (205f - 132f) * speedFrac
        val targetDist = span / VISIBLE_SPAN_COEFF
        if (!cameraReady) {
            camTargetX = tx
            camTargetZ = tz
            camDist = targetDist
            cameraReady = true
            sceneReady = true
        } else {
            val k = 1f - exp(-visDt * 5.5f)
            camTargetX += (tx - camTargetX) * k
            camTargetZ += (tz - camTargetZ) * k
            val kz = 1f - exp(-visDt * 2.4f)
            camDist += (targetDist - camDist) * kz
        }

        var shakeX = 0f
        var shakeZ = 0f
        if (!controller.menuOpen && curr[Snap.SURFACE].toInt() == 1 && curr[Snap.VIBRATION] > 0.5f) {
            val t = controller.animationTime
            shakeX = sin(t * 71f) * 0.10f
            shakeZ = cos(t * 59f) * 0.08f
        }
        val sinE = sin(CAMERA_ELEV_RAD)
        val cosE = cos(CAMERA_ELEV_RAD)
        camEyeX = camTargetX + shakeX * cosE
        camEyeY = camDist * sinE
        camEyeZ = camTargetZ + camDist * cosE + shakeZ * cosE
        Matrix.setLookAtM(
            viewM, 0,
            camEyeX, camEyeY, camEyeZ,
            camTargetX + shakeX, 0f, camTargetZ + shakeZ,
            0f, 1f, 0f
        )
        Matrix.perspectiveM(projM, 0, FOV_Y, viewportW.toFloat() / viewportH.toFloat(), 1.5f, 900f)
        Matrix.multiplyMM(viewProjM, 0, projM, 0, viewM, 0)
        // Camera right/up rows for camera-facing billboards.
        camRightX = viewM[0]; camRightY = viewM[4]; camRightZ = viewM[8]
        camUpX = viewM[1]; camUpY = viewM[5]; camUpZ = viewM[9]

        computeLightMatrix(pxNow, pzNow)
    }

    private fun smoothToward(current: Float, target: Float, rate: Float): Float {
        if (visDt <= 0f) return current
        val k = 1f - exp(-visDt * rate)
        return current + (target - current) * k
    }

    /** Texel-snapped orthographic shadow frustum following the player car. */
    private fun computeLightMatrix(centerX: Float, centerZ: Float) {
        val sunX = SUN_DIR[0]
        val sunY = SUN_DIR[1]
        val sunZ = SUN_DIR[2]
        // Unsnapped light view to find the centre in light space.
        Matrix.setLookAtM(
            lightViewM, 0,
            centerX + sunX * SUN_DISTANCE, sunY * SUN_DISTANCE, centerZ + sunZ * SUN_DISTANCE,
            centerX, 0f, centerZ,
            0f, 1f, 0f
        )
        tmpInVec[0] = centerX; tmpInVec[1] = 0f; tmpInVec[2] = centerZ; tmpInVec[3] = 1f
        Matrix.multiplyMV(tmpOutVec, 0, lightViewM, 0, tmpInVec, 0)
        val texel = (SHADOW_HALF_EXTENT * 2f) / shadowSize.toFloat()
        val qx = floor(tmpOutVec[0] / texel + 0.5f) * texel
        val qy = floor(tmpOutVec[1] / texel + 0.5f) * texel
        val dx = qx - tmpOutVec[0]
        val dy = qy - tmpOutVec[1]
        // Light-space X/Y axes in world space (rows of the view rotation).
        val rx = lightViewM[0]; val ry = lightViewM[4]; val rz = lightViewM[8]
        val ux = lightViewM[1]; val uy = lightViewM[5]; val uz = lightViewM[9]
        val adjX = centerX + rx * dx + ux * dy
        val adjY = ry * dx + uy * dy
        val adjZ = centerZ + rz * dx + uz * dy
        Matrix.setLookAtM(
            lightViewM, 0,
            adjX + sunX * SUN_DISTANCE, adjY + sunY * SUN_DISTANCE, adjZ + sunZ * SUN_DISTANCE,
            adjX, adjY, adjZ,
            0f, 1f, 0f
        )
        Matrix.orthoM(
            lightProjM, 0,
            -SHADOW_HALF_EXTENT, SHADOW_HALF_EXTENT,
            -SHADOW_HALF_EXTENT, SHADOW_HALF_EXTENT,
            1f, SHADOW_FAR
        )
        Matrix.multiplyMM(lightVPM, 0, lightProjM, 0, lightViewM, 0)
    }

    // ------------------------------------------------------------------
    // Shadow pass
    // ------------------------------------------------------------------

    private fun renderShadowPass() {
        val assets = carAssets ?: return
        if (!shadowsReady) return
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, shadowFbo)
        GLES30.glViewport(0, 0, shadowSize, shadowSize)
        GLES30.glColorMask(false, false, false, false)
        GLES30.glDepthMask(true)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glClear(GLES30.GL_DEPTH_BUFFER_BIT)
        GLES30.glUseProgram(shadowProgram)
        GLES30.glUniformMatrix4fv(uShadowLightVP, 1, false, lightVPM, 0)
        GLES30.glUniformMatrix4fv(uShadowModel, 1, false, identityM, 0)
        track?.barrier?.draw()
        for (c in 0 until CAR_COUNT) {
            if (!carActive[c]) continue
            val car = assets.cars[liveryFor(c)]
            GLES30.glUniformMatrix4fv(uShadowModel, 1, false, carMats[c], 0)
            car.paint.draw()
            car.carbon.draw()
            car.helmet.draw()
            GLES30.glUniformMatrix4fv(uShadowModel, 1, false, flapMats[c], 0)
            car.drsFlap.draw()
            val wheels = assets.wheels[carCompound[c]]
            for (w in 0 until 4) {
                GLES30.glUniformMatrix4fv(uShadowModel, 1, false, wheelMats[c * 4 + w], 0)
                wheels.wheel.draw()
            }
        }
        GLES30.glColorMask(true, true, true, true)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun liveryFor(carIndex: Int): Int = if (carIndex == 5) 5 else carIndex

    // ------------------------------------------------------------------
    // Main PBR pass
    // ------------------------------------------------------------------

    private fun renderMainPass() {
        val atlas = atlas ?: return
        val track = track ?: return
        val assets = carAssets ?: return
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, viewportW, viewportH)
        GLES30.glClearColor(0.035f, 0.055f, 0.045f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_CULL_FACE)

        GLES30.glUseProgram(mainProgram)
        GLES30.glUniformMatrix4fv(uMainViewProj, 1, false, viewProjM, 0)
        GLES30.glUniformMatrix4fv(uMainLightVP, 1, false, lightVPM, 0)
        GLES30.glUniform3f(uMainCameraPos, camEyeX, camEyeY, camEyeZ)
        GLES30.glUniform3f(uMainSunDir, SUN_DIR[0], SUN_DIR[1], SUN_DIR[2])
        GLES30.glUniform3f(uMainSunColor, 2.55f, 2.42f, 2.22f)
        GLES30.glUniform3f(uMainSkyColor, 0.34f, 0.47f, 0.70f)
        GLES30.glUniform3f(uMainGroundColor, 0.14f, 0.16f, 0.12f)
        GLES30.glUniform1f(uMainShadowTexel, 1f / shadowSize.toFloat())
        GLES30.glUniform1f(uMainShadowStrength, if (shadowsReady) 1f else 0f)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, if (shadowsReady) shadowTex else 0)

        // Track surfaces.
        drawMaterial(track.grass, identityM, atlas.grass, true, 1f, 1f, 1f, 1.05f, 0.0f, 0f, 0f, 0f)
        drawMaterial(track.gravel, identityM, atlas.gravel, true, 1f, 1f, 1f, 1.0f, 0.0f, 0f, 0f, 0f)
        drawMaterial(track.road, identityM, atlas.asphalt, true, 1f, 1f, 1f, 1.0f, 0.02f, 0f, 0f, 0f)
        drawMaterial(track.kerb, identityM, atlas.kerb, true, 1f, 1f, 1f, 1.0f, 0.0f, 0f, 0f, 0f)
        drawMaterial(track.details, identityM, null, false, 1f, 1f, 1f, 0.55f, 0.0f, 0f, 0f, 0f)
        drawMaterial(track.barrier, identityM, null, false, 1f, 1f, 1f, 0.84f, 0.0f, 0f, 0f, 0f)

        // Cars: bodywork, carbon, helmet, DRS flap, wheels, brake discs and rain light.
        val t = controller.animationTime
        for (c in 0 until CAR_COUNT) {
            if (!carActive[c]) continue
            val car = assets.cars[liveryFor(c)]
            val model = carMats[c]
            drawMaterial(car.paint, model, null, false, 1f, 1f, 1f, 0.26f, 0.62f, 0f, 0f, 0f)
            drawMaterial(car.carbon, model, atlas.carbon, true, 1f, 1f, 1f, 1.0f, 0.42f, 0f, 0f, 0f)
            drawMaterial(car.helmet, model, null, false, 1f, 1f, 1f, 0.11f, 0.46f, 0f, 0f, 0f)
            drawMaterial(car.drsFlap, flapMats[c], null, false, 1f, 1f, 1f, 0.24f, 0.62f, 0f, 0f, 0f)
            val pulse = 0.86f + 0.14f * sin(t * 8.5f + c)
            drawMaterial(car.emissive, model, null, false, 0f, 0f, 0f, 0.5f, 0.0f, 2.4f * pulse, 0.10f, 0.06f)

            val wheels = assets.wheels[carCompound[c]]
            for (w in 0 until 4) {
                drawMaterial(wheels.wheel, wheelMats[c * 4 + w], null, false, 1f, 1f, 1f, 0.58f, 0.18f, 0f, 0f, 0f)
            }
            val brake = carBrake[c]
            if (brake > 0.06f) {
                val glowR = brake * (2.5f + 0.45f * sin(t * 43f + c * 1.7f))
                val glowG = brake * 0.52f
                val glowB = brake * 0.07f
                for (w in 0 until 4) {
                    drawMaterial(wheels.brakeGlow, wheelMats[c * 4 + w], null, false, 0f, 0f, 0f, 0.4f, 0.0f, glowR, glowG, glowB)
                }
            }
        }
    }

    private fun drawMaterial(
        mesh: GpuMesh,
        model: FloatArray,
        layer: TextureAtlas.Layer?,
        useTextures: Boolean,
        tintR: Float, tintG: Float, tintB: Float,
        roughness: Float, metallic: Float,
        emR: Float, emG: Float, emB: Float
    ) {
        val atlas = atlas ?: return
        if (useTextures && layer != null) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, layer.albedoTex)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, layer.normalRoughTex)
            GLES30.glUniform1f(uMainUseTextures, 1f)
            GLES30.glUniform1f(uMainRoughness, roughness)
        } else {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, atlas.asphalt.albedoTex)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, atlas.asphalt.normalRoughTex)
            GLES30.glUniform1f(uMainUseTextures, 0f)
            GLES30.glUniform1f(uMainRoughness, roughness)
        }
        GLES30.glUniformMatrix4fv(uMainModel, 1, false, model, 0)
        GLES30.glUniform3f(uMainTint, tintR, tintG, tintB)
        GLES30.glUniform1f(uMainMetallic, metallic)
        GLES30.glUniform3f(uMainEmissive, emR, emG, emB)
        mesh.draw()
    }

    // ------------------------------------------------------------------
    // Particle pool and additive billboard sprites
    // ------------------------------------------------------------------

    private fun nextRand(): Float {
        var x = rngState
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        rngState = x
        return ((x ushr 8) and 0xFFFF) / 65536f
    }

    private fun clearSparks() {
        for (i in 0 until MAX_SPARKS) sparkLife[i] = 0f
        sparkAccum = 0f
        sparkCursor = 0
    }

    private fun spawnSpark() {
        val i = sparkCursor
        sparkCursor = (sparkCursor + 1) % MAX_SPARKS
        val heading = carHeading[5]
        val lx = (nextRand() * 2f - 1f) * 0.34f
        val lz = -1.55f - nextRand() * 0.35f
        val fx = cos(heading)
        val fz = sin(heading)
        // Local +X is car-left.
        val wx = carX[5] + sin(heading) * lx + fx * lz
        val wz = carZ[5] - cos(heading) * lx + fz * lz
        sparkX[i] = wx
        sparkY[i] = 0.055f
        sparkZ[i] = wz
        val back = 2f + nextRand() * 5f
        val side = (nextRand() - 0.5f) * 3.2f
        sparkVx[i] = -fx * back - fz * side
        sparkVz[i] = -fz * back + fx * side
        sparkVy[i] = 0.5f + nextRand() * 2.6f
        val life = 0.18f + nextRand() * 0.34f
        sparkLife[i] = life
        sparkMaxLife[i] = life
        sparkSize[i] = 0.035f + nextRand() * 0.065f
    }

    private fun updateParticles() {
        val dt = visDt
        if (dt <= 0f) return
        for (i in 0 until MAX_SPARKS) {
            if (sparkLife[i] <= 0f) continue
            sparkLife[i] -= dt
            if (sparkLife[i] <= 0f) continue
            sparkVy[i] -= 13.5f * dt
            val drag = exp(-dt * 1.4f)
            sparkVx[i] *= drag
            sparkVz[i] *= drag
            sparkX[i] += sparkVx[i] * dt
            sparkY[i] += sparkVy[i] * dt
            sparkZ[i] += sparkVz[i] * dt
            if (sparkY[i] < 0.015f) {
                sparkY[i] = 0.015f
                sparkVy[i] = -sparkVy[i] * 0.36f
            }
        }
        if (controller.menuOpen) return
        val curr = controller.currSnap
        val phase = curr[Snap.RACE_PHASE].toInt()
        if (phase != Snap.PHASE_RACING && phase != Snap.PHASE_TIME_TRIAL) return
        val speed = carSpeed[5]
        if (speed < 12f) return
        val surface = curr[Snap.SURFACE].toInt()
        val lock = curr[Snap.WHEEL_LOCK]
        var rate = 0f
        when (surface) {
            1 -> rate = 34f + speed * 1.1f
            2, 3 -> rate = 68f + speed * 2.4f
        }
        if (lock > 0.2f) rate += 55f * lock
        if (rate <= 0f) return
        sparkAccum += rate * dt
        var spawned = 0
        while (sparkAccum >= 1f && spawned < 6) {
            sparkAccum -= 1f
            spawnSpark()
            spawned++
        }
        if (sparkAccum > 6f) sparkAccum = 6f
    }

    private fun beginSprites() {
        spriteFloatCount = 0
    }

    private fun addSprite(
        cx: Float, cy: Float, cz: Float,
        halfW: Float, halfH: Float,
        r: Float, g: Float, b: Float, a: Float,
        mode: Float
    ) {
        val base = spriteFloatCount
        if (base + SPRITE_FLOATS_PER_QUAD > spriteVertices.size) return
        val rx = camRightX * halfW
        val ry = camRightY * halfW
        val rz = camRightZ * halfW
        val ux = camUpX * halfH
        val uy = camUpY * halfH
        val uz = camUpZ * halfH
        var o = base
        // bottom-left
        o = putSpriteVertex(o, cx - rx - ux, cy - ry - uy, cz - rz - uz, 0f, 0f, r, g, b, a, mode)
        // bottom-right
        o = putSpriteVertex(o, cx + rx - ux, cy + ry - uy, cz + rz - uz, 1f, 0f, r, g, b, a, mode)
        // top-right
        o = putSpriteVertex(o, cx + rx + ux, cy + ry + uy, cz + rz + uz, 1f, 1f, r, g, b, a, mode)
        // bottom-left
        o = putSpriteVertex(o, cx - rx - ux, cy - ry - uy, cz - rz - uz, 0f, 0f, r, g, b, a, mode)
        // top-right
        o = putSpriteVertex(o, cx + rx + ux, cy + ry + uy, cz + rz + uz, 1f, 1f, r, g, b, a, mode)
        // top-left
        o = putSpriteVertex(o, cx - rx + ux, cy - ry + uy, cz - rz + uz, 0f, 1f, r, g, b, a, mode)
        spriteFloatCount = o
    }

    private fun putSpriteVertex(
        o: Int, x: Float, y: Float, z: Float, u: Float, v: Float,
        r: Float, g: Float, b: Float, a: Float, mode: Float
    ): Int {
        spriteVertices[o] = x
        spriteVertices[o + 1] = y
        spriteVertices[o + 2] = z
        spriteVertices[o + 3] = u
        spriteVertices[o + 4] = v
        spriteVertices[o + 5] = r
        spriteVertices[o + 6] = g
        spriteVertices[o + 7] = b
        spriteVertices[o + 8] = a
        spriteVertices[o + 9] = mode
        return o + SPRITE_STRIDE
    }

    private fun worldLocalX(car: Int, lx: Float, lz: Float): Float =
        carX[car] + sin(carHeading[car]) * lx + cos(carHeading[car]) * lz

    private fun worldLocalZ(car: Int, lx: Float, lz: Float): Float =
        carZ[car] - cos(carHeading[car]) * lx + sin(carHeading[car]) * lz

    private fun renderSprites() {
        beginSprites()
        val curr = controller.currSnap
        val t = controller.animationTime
        val playerThrottle = curr[Snap.THROTTLE].coerceIn(0f, 1f)
        for (c in 0 until CAR_COUNT) {
            if (!carActive[c]) continue
            val throttle = if (c == 5) playerThrottle else if (carSpeed[c] > 2f) 0.42f else 0.1f
            val brake = carBrake[c]
            // Rear rain light glow.
            val rainX = worldLocalX(c, 0f, -2.45f)
            val rainZ = worldLocalZ(c, 0f, -2.45f)
            val rainPulse = 0.78f + 0.22f * sin(t * 9f + c * 1.3f)
            addSprite(
                rainX, 0.50f, rainZ, 0.40f + brake * 0.20f, 0.40f + brake * 0.20f,
                1.0f, 0.07f, 0.04f, (0.55f + brake * 0.5f) * rainPulse, 0f
            )
            // Exhaust bloom.
            val exX = worldLocalX(c, 0f, -2.62f)
            val exZ = worldLocalZ(c, 0f, -2.62f)
            val exSize = 0.38f + 0.34f * throttle
            addSprite(
                exX, 0.45f, exZ, exSize, exSize * 0.8f,
                1.0f, 0.40f + 0.18f * throttle, 0.10f,
                (0.22f + 0.46f * throttle) * (0.85f + 0.15f * sin(t * 27f + c)), 0f
            )
            // Heat shimmer ribbon rising behind the car.
            if (carSpeed[c] > 4f || throttle > 0.2f) {
                val hX = worldLocalX(c, 0f, -2.78f)
                val hZ = worldLocalZ(c, 0f, -2.78f)
                addSprite(
                    hX, 0.72f, hZ, 0.55f, 0.95f,
                    0.36f, 0.48f, 0.66f, 0.17f + 0.28f * throttle, 1f
                )
            }
        }
        // Titanium skid-block sparks.
        for (i in 0 until MAX_SPARKS) {
            val life = sparkLife[i]
            if (life <= 0f) continue
            val frac = (life / max(0.001f, sparkMaxLife[i])).coerceIn(0f, 1f)
            val size = sparkSize[i] * (0.7f + 0.6f * frac)
            addSprite(
                sparkX[i], sparkY[i], sparkZ[i], size, size,
                1.0f, 0.38f + 0.55f * frac, 0.10f + 0.36f * frac * frac, frac, 2f
            )
        }
        if (spriteFloatCount == 0) return

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, spriteVbo)
        spriteScratch.position(0)
        spriteScratch.put(spriteVertices, 0, spriteFloatCount)
        spriteScratch.position(0)
        GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, spriteFloatCount * 4, spriteScratch)

        GLES30.glUseProgram(spriteProgram)
        GLES30.glUniformMatrix4fv(uSpriteViewProj, 1, false, viewProjM, 0)
        GLES30.glUniform1f(uSpriteTime, t)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthMask(false)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glBindVertexArray(spriteVao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, spriteFloatCount / SPRITE_STRIDE)
        GLES30.glBindVertexArray(0)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDepthMask(true)
        GLES30.glUseProgram(0)
    }
}
