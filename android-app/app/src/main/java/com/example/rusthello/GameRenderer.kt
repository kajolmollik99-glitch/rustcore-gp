package com.example.rusthello

import android.graphics.Bitmap
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.opengl.Matrix
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.Random
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

private const val SHADOW_SIZE = 2048
private const val MAX_POINT_LIGHTS = 8
private const val PI_F = 3.141592653589793f
private const val GL_RGBA16F_EXT = 0x881A
private const val GL_RGB16F_EXT = 0x881B
private const val GL_HALF_FLOAT_EXT = 0x140B
private const val GL_RGB10_A2_EXT = 0x8059
private const val GL_UNSIGNED_INT_2_10_10_10_REV_EXT = 0x8368
private const val ENV_MAP_SIZE = 256

/** Offscreen color(+optional depth) render target. */
private class FboTarget(
    var fbo: Int = 0,
    var tex: Int = 0,
    var depth: Int = 0,
    var w: Int = 0,
    var h: Int = 0
)

/** GPU vertex/index buffers for one GLB primitive. */
private class GlPrim(
    val vao: Int,
    val vbo: Int,
    val ibo: Int,
    val indexCount: Int,
    val indexType: Int,
    val material: Int
) {
    fun dispose() {
        GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
        GLES30.glDeleteBuffers(1, intArrayOf(vbo), 0)
        GLES30.glDeleteBuffers(1, intArrayOf(ibo), 0)
    }
}

private class GlNode(
    val name: String,
    val mesh: Int,
    val tx: Float, val ty: Float, val tz: Float,
    val rx: Float, val ry: Float, val rz: Float, val rw: Float,
    val role: String?,
    val kind: String?,
    val side: String?,
    val sFrac: Float,
    val lat: Float,
    val scale: Float,
    val lightIndex: Int,
    val hasExtras: Boolean
)

private class GlModel(
    val meshes: List<List<GlPrim>>,
    val materials: List<GlbMaterial>,
    val nodes: List<GlNode>,
    val animations: List<String>
) {
    fun dispose() {
        for (m in meshes) for (p in m) p.dispose()
    }
}

/** Layer buffers for a generated track ribbon (pos3, normal3, uv2). */
private class TrackLayer(
    val vao: Int,
    val vbo: Int,
    val vertexCount: Int,
    val texName: String
) {
    fun dispose() {
        GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
        GLES30.glDeleteBuffers(1, intArrayOf(vbo), 0)
    }
}

private class FxBatch(maxFloats: Int) {
    val data = FloatArray(maxFloats)
    val buffer: FloatBuffer = ByteBuffer.allocateDirect(maxFloats * 4)
        .order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
    val vao: Int
    val vbo: Int

    init {
        val va = IntArray(1); GLES30.glGenVertexArrays(1, va, 0); vao = va[0]
        val vb = IntArray(1); GLES30.glGenBuffers(1, vb, 0); vbo = vb[0]
        GLES30.glBindVertexArray(vao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, maxFloats * 4, null, GLES30.GL_DYNAMIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 28, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 4, GLES30.GL_FLOAT, false, 28, 12)
        GLES30.glBindVertexArray(0)
    }

    fun upload(floats: Int) {
        if (floats <= 0) return
        buffer.clear()
        buffer.put(data, 0, floats)
        buffer.flip()
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, floats * 4, buffer)
    }

    fun dispose() {
        GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
        GLES30.glDeleteBuffers(1, intArrayOf(vbo), 0)
    }
}

private class Particle(
    var x: Float, var y: Float, var z: Float,
    var vx: Float, var vy: Float, var vz: Float,
    var life: Float, var maxLife: Float,
    var r: Float, var g: Float, var b: Float, var a: Float,
    var size: Float, var gravity: Float
)

class GameRenderer(private val controller: GameController) : GLSurfaceView.Renderer {
    private var viewW = 1
    private var viewH = 1
    private var glReady = false
    private var lastNs = 0L
    private var timeSec = 0f

    // Programs
    private var pbrProg = 0
    private var skyProg = 0
    private var depthProg = 0
    private var fxProg = 0
    private var bloomExtractProg = 0
    private var bloomDownProg = 0
    private var bloomBlurProg = 0
    private var compositeProg = 0
    private var shadowFbo = 0
    private var shadowTex = 0
    private var emptyVao = 0

    // Uniform locations
    private val uPbr = HashMap<String, Int>()
    private val uSky = HashMap<String, Int>()
    private val uDepth = HashMap<String, Int>()
    private val uFx = HashMap<String, Int>()
    private val uExtract = HashMap<String, Int>()
    private val uDown = HashMap<String, Int>()
    private val uBlur = HashMap<String, Int>()
    private val uComposite = HashMap<String, Int>()

    // Render targets: HDR main scene, half-res planar reflection, bloom pyramid.
    private val sceneTarget = FboTarget()
    private val reflTarget = FboTarget()
    private val bloomA = FboTarget()
    private val bloomB = FboTarget()
    private val quarterA = FboTarget()
    private val quarterB = FboTarget()
    private var targetInternalFmt = GLES30.GL_RGBA8
    private var targetFormat = GLES30.GL_RGBA
    private var targetType = GLES30.GL_UNSIGNED_BYTE
    private var targetSupportsHdr = false
    private var targetsReady = false

    // Quality preset: HIGH = 0.5x reflection + 2-level bloom; BALANCED = 0.35x + 1-level bloom.
    private var qualityPreset = "HIGH"
    private var reflectionScale = 0.5f
    private var bloomLevels = 2
    fun setQualityPreset(name: String) {
        val n = name.uppercase()
        if (n == "BALANCED") {
            qualityPreset = "BALANCED"
            reflectionScale = 0.35f
            bloomLevels = 1
        } else {
            qualityPreset = "HIGH"
            reflectionScale = 0.5f
            bloomLevels = 2
        }
        targetsReady = false
    }

    // Environment cubemap
    private var envMapTex = 0
    private var envMapCircuit = ""
    private var envMapMaxLod = 0f
    private val envTint = floatArrayOf(1f, 1f, 1f)

    // Resources
    private var f1Model: GlModel? = null
    private var safetyModel: GlModel? = null
    private var propsModel: GlModel? = null
    private var propsCircuit = -1
    private val textures = HashMap<String, Int>()
    private var trackLayers = ArrayList<TrackLayer>()
    private var builtCircuit = -1
    private var builtTrackRef: TrackData? = null

    // Dynamic buffers
    private var pointBatch: FxBatch? = null
    private var lineBatch: FxBatch? = null
    private var skidBatch: FxBatch? = null
    private var skidCount = 0
    private val particles = ArrayList<Particle>(512)
    private val rng = Random(90210L)
    private val skidLast = FloatArray(4)
    private var skidLastValid = false
    private val rainDrops = FloatArray(700 * 4)
    private var rainInit = false

    // Camera
    var cameraMode = 0
        private set
    private val camPos = FloatArray(3)
    private val camTarget = FloatArray(3)
    private val camUp = floatArrayOf(0f, 1f, 0f)
    private var camInit = false
    private val trackCamPos = FloatArray(3)
    private var trackCamValid = false
    private var viewMatrix = FloatArray(16)
    private var projMatrix = FloatArray(16)
    private var viewProj = FloatArray(16)
    private var invViewProj = FloatArray(16)
    private var lightSpace = FloatArray(16)
    private val reflView = FloatArray(16)
    private val reflViewProj = FloatArray(16)
    private val invReflViewProj = FloatArray(16)
    private val reflCamPos = FloatArray(3)
    private val clipPlaneMain = floatArrayOf(0f, 1f, 0f, 0f)
    private val reflClipPlane = FloatArray(4)
    private val mirrorM = FloatArray(16)
    private var roadPlaneY = 0f

    // Interpolated per-car state
    private val carWorld = Array(20) { FloatArray(3) }
    private val carFwd = Array(20) { FloatArray(3) }
    private val carRight = Array(20) { FloatArray(3) }
    private val carHeading = FloatArray(20)
    private val carSpeed = FloatArray(20)
    private val carElev = FloatArray(20)
    private val wheelSpin = FloatArray(20)
    private val drsAnim = FloatArray(20)
    private var safetyWorld = FloatArray(3)
    private var safetyHeading = 0f
    private var safetyActive = false

    // Environment derived from track + weather
    private var sunDir = floatArrayOf(0.4f, 0.8f, 0.4f)
    private var sunColor = floatArrayOf(1.0f, 0.96f, 0.88f)
    private var ambient = floatArrayOf(0.32f, 0.36f, 0.44f)
    private var fogColor = floatArrayOf(0.55f, 0.66f, 0.80f)
    private var skyTop = floatArrayOf(0.12f, 0.34f, 0.72f)
    private var skyHorizon = floatArrayOf(0.68f, 0.82f, 0.94f)
    private var fogDensity = 0.0032f
    private var nightAmount = 0f
    private val pointLights = FloatArray(MAX_POINT_LIGHTS * 4)
    private var pointLightColors = FloatArray(MAX_POINT_LIGHTS * 3)
    private var numPointLights = 0

    // Scratch matrices
    private val tmpM = FloatArray(16)
    private val tmpA = FloatArray(16)
    private val tmpB = FloatArray(16)
    private val tmpC = FloatArray(16)
    private val propPlace = FloatArray(16)
    private val sampleTmp = FloatArray(10)
    private val worldTmp = FloatArray(10)

    fun cycleCamera() {
        cameraMode = (cameraMode + 1) % 5
    }

    fun cameraName(): String = when (cameraMode) {
        0 -> "CHASE"; 1 -> "T-CAM"; 2 -> "HELMET"; 3 -> "TRACKSIDE"; else -> "REPLAY"
    }

    // ------------------------------------------------------------------
    // GL lifecycle
    // ------------------------------------------------------------------
    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES30.glClearColor(0.05f, 0.07f, 0.10f, 1f)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)

        pbrProg = buildProgram(Shaders.pbrVert, Shaders.pbrFrag)
        skyProg = buildProgram(Shaders.skyVert, Shaders.skyFrag)
        depthProg = buildProgram(Shaders.depthVert, Shaders.depthFrag)
        fxProg = buildProgram(Shaders.fxVert, Shaders.fxFrag)
        bloomExtractProg = buildProgram(Shaders.fsVert, Shaders.bloomExtractFrag)
        bloomDownProg = buildProgram(Shaders.fsVert, Shaders.bloomDownFrag)
        bloomBlurProg = buildProgram(Shaders.fsVert, Shaders.bloomBlurFrag)
        compositeProg = buildProgram(Shaders.fsVert, Shaders.compositeFrag)
        cacheUniforms(pbrProg, uPbr, listOf("uModel", "uViewProj", "uLightSpace", "uAlbedoTex", "uNormalTex",
            "uRoughTex", "uWetMaskTex", "uShadowMap", "uReflectionTex", "uEnvMap", "uTexMode", "uBaseColor",
            "uMetallic", "uRoughness", "uEmissive", "uCamPos", "uSunDir", "uSunColor", "uAmbient", "uWetness",
            "uRain", "uFogDensity", "uFogColor", "uLights[0]", "uLightColor[0]", "uNumLights", "uNight",
            "uHeadlight", "uPlayerPos", "uPlayerFwd", "uAlpha", "uShadowStrength", "uKeel", "uEnvMaxLod",
            "uEnvTint", "uClearcoat", "uClearcoatRough", "uCarMode", "uCarOrigin", "uCarRight", "uCarFwd",
            "uCarWheelX", "uCarWheelZ", "uHasReflection", "uReflectionVP", "uRoadSurface", "uTrackHalfWidth",
            "uClipEnable", "uClipPlane"))
        cacheUniforms(skyProg, uSky, listOf("uInvViewProj", "uCamPos", "uSunDir", "uSunColor", "uSkyTop",
            "uSkyHorizon", "uFogColor", "uNight", "uRain", "uClipEnable", "uClipPlane"))
        cacheUniforms(depthProg, uDepth, listOf("uModel", "uLightSpace"))
        cacheUniforms(fxProg, uFx, listOf("uViewProj", "uPointScale", "uRound"))
        cacheUniforms(bloomExtractProg, uExtract, listOf("uSceneTex", "uTexel", "uThreshold", "uKnee"))
        cacheUniforms(bloomDownProg, uDown, listOf("uTex", "uTexel"))
        cacheUniforms(bloomBlurProg, uBlur, listOf("uTex", "uDir"))
        cacheUniforms(compositeProg, uComposite, listOf("uSceneTex", "uBloomHalfTex", "uBloomQuarterTex",
            "uBloomStrength", "uQuarterStrength", "uExposure", "uVignette", "uDither"))

        val va = IntArray(1); GLES30.glGenVertexArrays(1, va, 0); emptyVao = va[0]
        createShadowTarget()
        chooseTargetFormat()
        sceneTarget.fbo = 0; sceneTarget.tex = 0; sceneTarget.depth = 0; sceneTarget.w = 0; sceneTarget.h = 0
        reflTarget.fbo = 0; reflTarget.tex = 0; reflTarget.depth = 0; reflTarget.w = 0; reflTarget.h = 0
        bloomA.fbo = 0; bloomA.tex = 0; bloomA.w = 0; bloomA.h = 0
        bloomB.fbo = 0; bloomB.tex = 0; bloomB.w = 0; bloomB.h = 0
        quarterA.fbo = 0; quarterA.tex = 0; quarterA.w = 0; quarterA.h = 0
        quarterB.fbo = 0; quarterB.tex = 0; quarterB.w = 0; quarterB.h = 0
        targetsReady = false
        envMapTex = 0
        envMapCircuit = ""
        envMapMaxLod = 0f
        textures.clear()
        propsModel = null
        f1Model = loadModel("models/f1_car.glb")
        safetyModel = loadModel("models/safety_car.glb")
        propsCircuit = -1
        builtCircuit = -1
        builtTrackRef = null
        glReady = true
        camInit = false
        skidCount = 0
        skidLastValid = false
        rainInit = false
        particles.clear()
        val maxParticles = 420
        pointBatch = FxBatch(maxParticles * 7)
        lineBatch = FxBatch(700 * 2 * 7)
        skidBatch = FxBatch(900 * 6 * 7)
        trackLayers.forEach { it.dispose() }
        trackLayers.clear()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewW = max(1, width)
        viewH = max(1, height)
        targetsReady = false
        GLES30.glViewport(0, 0, viewW, viewH)
    }

    private fun buildProgram(vs: String, fs: String): Int {
        val v = compileShader(GLES30.GL_VERTEX_SHADER, vs)
        val f = compileShader(GLES30.GL_FRAGMENT_SHADER, fs)
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, v)
        GLES30.glAttachShader(p, f)
        GLES30.glLinkProgram(p)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(p)
            android.util.Log.e("RustCoreGP", "Program link failed: $log")
        }
        GLES30.glDeleteShader(v)
        GLES30.glDeleteShader(f)
        return p
    }

    private fun compileShader(type: Int, src: String): Int {
        val s = GLES30.glCreateShader(type)
        GLES30.glShaderSource(s, src)
        GLES30.glCompileShader(s)
        val ok = IntArray(1)
        GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(s)
            android.util.Log.e("RustCoreGP", "Shader compile failed: $log")
            throw RuntimeException("Shader compile failed: $log")
        }
        return s
    }

    private fun cacheUniforms(prog: Int, map: HashMap<String, Int>, names: List<String>) {
        map.clear()
        for (n in names) map[n] = GLES30.glGetUniformLocation(prog, n)
    }

    private fun u(map: HashMap<String, Int>, name: String): Int = map[name] ?: -1

    private fun createShadowTarget() {
        if (shadowFbo != 0) return
        val fbo = IntArray(1); GLES30.glGenFramebuffers(1, fbo, 0); shadowFbo = fbo[0]
        val tex = IntArray(1); GLES30.glGenTextures(1, tex, 0); shadowTex = tex[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shadowTex)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_DEPTH_COMPONENT24, SHADOW_SIZE, SHADOW_SIZE,
            0, GLES30.GL_DEPTH_COMPONENT, GLES30.GL_UNSIGNED_INT, null)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, shadowFbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT, GLES30.GL_TEXTURE_2D, shadowTex, 0)
        GLES30.glDrawBuffers(0, intArrayOf(GLES30.GL_NONE), 0)
        GLES30.glReadBuffer(GLES30.GL_NONE)
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            android.util.Log.e("RustCoreGP", "Shadow FBO incomplete: $status")
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    }

    // ------------------------------------------------------------------
    // Offscreen HDR targets, bloom pyramid and environment cubemap
    // ------------------------------------------------------------------
    private fun probeColorFormat(internalFmt: Int, fmt: Int, type: Int): Boolean {
        val tex = IntArray(1); GLES30.glGenTextures(1, tex, 0)
        val fbo = IntArray(1); GLES30.glGenFramebuffers(1, fbo, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[0])
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, internalFmt, 4, 4, 0, fmt, type, null)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[0])
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex[0], 0)
        val ok = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glDeleteFramebuffers(1, fbo, 0)
        GLES30.glDeleteTextures(1, tex, 0)
        return ok
    }

    private fun chooseTargetFormat() {
        targetSupportsHdr = false
        if (probeColorFormat(GL_RGBA16F_EXT, GLES30.GL_RGBA, GL_HALF_FLOAT_EXT)) {
            targetInternalFmt = GL_RGBA16F_EXT
            targetFormat = GLES30.GL_RGBA
            targetType = GL_HALF_FLOAT_EXT
            targetSupportsHdr = true
        } else if (probeColorFormat(GL_RGB10_A2_EXT, GLES30.GL_RGBA, GL_UNSIGNED_INT_2_10_10_10_REV_EXT)) {
            targetInternalFmt = GL_RGB10_A2_EXT
            targetFormat = GLES30.GL_RGBA
            targetType = GL_UNSIGNED_INT_2_10_10_10_REV_EXT
        } else {
            targetInternalFmt = GLES30.GL_RGBA8
            targetFormat = GLES30.GL_RGBA
            targetType = GLES30.GL_UNSIGNED_BYTE
        }
    }

    private fun deleteTarget(t: FboTarget) {
        if (t.fbo != 0) { GLES30.glDeleteFramebuffers(1, intArrayOf(t.fbo), 0); t.fbo = 0 }
        if (t.tex != 0) { GLES30.glDeleteTextures(1, intArrayOf(t.tex), 0); t.tex = 0 }
        if (t.depth != 0) { GLES30.glDeleteRenderbuffers(1, intArrayOf(t.depth), 0); t.depth = 0 }
        t.w = 0; t.h = 0
    }

    private fun ensureColorTarget(t: FboTarget, w: Int, h: Int, withDepth: Boolean) {
        val ww = max(1, w)
        val hh = max(1, h)
        if (t.fbo != 0 && t.tex != 0 && t.w == ww && t.h == hh) return
        deleteTarget(t)
        val f = IntArray(1); GLES30.glGenFramebuffers(1, f, 0); t.fbo = f[0]
        val tx = IntArray(1); GLES30.glGenTextures(1, tx, 0); t.tex = tx[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t.tex)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, targetInternalFmt, ww, hh, 0,
            targetFormat, targetType, null)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, t.fbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, t.tex, 0)
        if (withDepth) {
            val rb = IntArray(1); GLES30.glGenRenderbuffers(1, rb, 0); t.depth = rb[0]
            GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, t.depth)
            GLES30.glRenderbufferStorage(GLES30.GL_RENDERBUFFER, GLES30.GL_DEPTH_COMPONENT24, ww, hh)
            GLES30.glFramebufferRenderbuffer(GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT,
                GLES30.GL_RENDERBUFFER, t.depth)
            GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, 0)
        }
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            android.util.Log.e("RustCoreGP", "Color FBO incomplete: $status (${ww}x$hh fmt=$targetInternalFmt)")
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        t.w = ww; t.h = hh
    }

    private fun ensureRenderTargets() {
        if (viewW < 2 || viewH < 2) return
        if (targetsReady && sceneTarget.w == viewW && sceneTarget.h == viewH) return
        ensureColorTarget(sceneTarget, viewW, viewH, true)
        val rw = max(1, (viewW * reflectionScale).toInt())
        val rh = max(1, (viewH * reflectionScale).toInt())
        ensureColorTarget(reflTarget, rw, rh, true)
        val hw = max(1, viewW / 2)
        val hh = max(1, viewH / 2)
        ensureColorTarget(bloomA, hw, hh, false)
        ensureColorTarget(bloomB, hw, hh, false)
        if (bloomLevels > 1) {
            val qw = max(1, viewW / 4)
            val qh = max(1, viewH / 4)
            ensureColorTarget(quarterA, qw, qh, false)
            ensureColorTarget(quarterB, qw, qh, false)
        }
        targetsReady = true
    }

    private fun buildFallbackEnvCube() {
        val ids = IntArray(1); GLES30.glGenTextures(1, ids, 0); envMapTex = ids[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_CUBE_MAP, envMapTex)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        val r = (ambient[0] * 255f).toInt().coerceIn(0, 255)
        val g = (ambient[1] * 255f).toInt().coerceIn(0, 255)
        val b = (ambient[2] * 255f).toInt().coerceIn(0, 255)
        val px = byteArrayOf(r.toByte(), g.toByte(), b.toByte(), 255.toByte())
        for (face in 0 until 6) {
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_CUBE_MAP_POSITIVE_X + face, 0, GLES30.GL_RGBA8,
                1, 1, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, ByteBuffer.wrap(px))
        }
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_CUBE_MAP, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_CUBE_MAP, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_CUBE_MAP, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_CUBE_MAP, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_CUBE_MAP, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_CUBE_MAP, 0)
        envMapMaxLod = 0f
    }

    private fun loadEnvironmentMap() {
        val slug = circuitSlug()
        if (envMapTex != 0 && envMapCircuit == slug) return
        if (envMapTex != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(envMapTex), 0)
            envMapTex = 0
        }
        envMapCircuit = slug
        val assets = MainActivity.appAssets
        if (assets == null) {
            buildFallbackEnvCube()
            return
        }
        try {
            val data = assets.open("textures/circuits/$slug/env_cube.rcenv").use { it.readBytes() }
            if (data.size < 16 || data[0].toInt() != 'R'.code || data[1].toInt() != 'C'.code ||
                data[2].toInt() != 'E'.code || data[3].toInt() != 'N'.code ||
                data[4].toInt() != 'V'.code || data[5].toInt() != '1'.code) {
                throw RuntimeException("bad env magic")
            }
            val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            bb.position(8)
            val faceSize = bb.int
            val levels = bb.int
            if (faceSize != ENV_MAP_SIZE || levels < 1) throw RuntimeException("bad env header $faceSize/$levels")
            val ids = IntArray(1); GLES30.glGenTextures(1, ids, 0); envMapTex = ids[0]
            GLES30.glBindTexture(GLES30.GL_TEXTURE_CUBE_MAP, envMapTex)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_CUBE_MAP, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_CUBE_MAP, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_CUBE_MAP, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_CUBE_MAP, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_CUBE_MAP, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_CUBE_MAP, GLES30.GL_TEXTURE_MAX_LEVEL, levels - 1)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
            for (level in 0 until levels) {
                val size = max(1, faceSize shr level)
                val bytes = size * size * 3 * 2
                for (face in 0 until 6) {
                    val slice = bb.slice()
                    slice.order(ByteOrder.LITTLE_ENDIAN)
                    slice.limit(bytes)
                    GLES30.glTexImage2D(GLES30.GL_TEXTURE_CUBE_MAP_POSITIVE_X + face, level,
                        GL_RGB16F_EXT, size, size, 0, GLES30.GL_RGB, GL_HALF_FLOAT_EXT, slice)
                    bb.position(bb.position() + bytes)
                }
            }
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_CUBE_MAP, 0)
            envMapMaxLod = (levels - 1).toFloat()
        } catch (e: Throwable) {
            android.util.Log.e("RustCoreGP", "Environment cubemap load failed: ${e.message}")
            if (envMapTex != 0) {
                GLES30.glDeleteTextures(1, intArrayOf(envMapTex), 0)
                envMapTex = 0
            }
            buildFallbackEnvCube()
        }
    }

    // ------------------------------------------------------------------
    // Model and texture loading
    // ------------------------------------------------------------------
    private fun loadModel(path: String): GlModel? {
        val assets = MainActivity.appAssets ?: return null
        val model = ModelLoader.loadGlb(assets, path) ?: return null
        val gpuMeshes = ArrayList<List<GlPrim>>()
        for (mesh in model.meshes) {
            val prims = ArrayList<GlPrim>()
            for (p in mesh.primitives) {
                val n = p.positions.size / 3
                val inter = FloatArray(n * 8)
                for (i in 0 until n) {
                    inter[i * 8 + 0] = p.positions[i * 3 + 0]
                    inter[i * 8 + 1] = p.positions[i * 3 + 1]
                    inter[i * 8 + 2] = p.positions[i * 3 + 2]
                    inter[i * 8 + 3] = p.normals[i * 3 + 0]
                    inter[i * 8 + 4] = p.normals[i * 3 + 1]
                    inter[i * 8 + 5] = p.normals[i * 3 + 2]
                    inter[i * 8 + 6] = (p.positions[i * 3 + 0] + p.positions[i * 3 + 2]) * 0.25f
                    inter[i * 8 + 7] = p.positions[i * 3 + 1] * 0.5f
                }
                val vbo = IntArray(1); GLES30.glGenBuffers(1, vbo, 0)
                GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
                val fb = ByteBuffer.allocateDirect(inter.size * 4).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                fb.put(inter); fb.flip()
                GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, inter.size * 4, fb, GLES30.GL_STATIC_DRAW)
                val ibo = IntArray(1); GLES30.glGenBuffers(1, ibo, 0)
                GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ibo[0])
                var maxIdx = 0
                for (ix in p.indices) if (ix > maxIdx) maxIdx = ix
                val useShort = maxIdx < 65535
                val indexType: Int
                val indexBytes: ByteBuffer
                if (useShort) {
                    indexType = GLES30.GL_UNSIGNED_SHORT
                    indexBytes = ByteBuffer.allocateDirect(p.indices.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                    val sb = indexBytes.asShortBuffer()
                    for (ix in p.indices) sb.put(ix.toShort())
                    GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, p.indices.size * 2, indexBytes, GLES30.GL_STATIC_DRAW)
                } else {
                    indexType = GLES30.GL_UNSIGNED_INT
                    indexBytes = ByteBuffer.allocateDirect(p.indices.size * 4).order(ByteOrder.LITTLE_ENDIAN)
                    val ib = indexBytes.asIntBuffer()
                    for (ix in p.indices) ib.put(ix)
                    GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, p.indices.size * 4, indexBytes, GLES30.GL_STATIC_DRAW)
                }
                val vao = IntArray(1); GLES30.glGenVertexArrays(1, vao, 0)
                GLES30.glBindVertexArray(vao[0])
                GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
                GLES30.glEnableVertexAttribArray(0)
                GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 32, 0)
                GLES30.glEnableVertexAttribArray(1)
                GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, 32, 12)
                GLES30.glEnableVertexAttribArray(2)
                GLES30.glVertexAttribPointer(2, 2, GLES30.GL_FLOAT, false, 32, 24)
                GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ibo[0])
                GLES30.glBindVertexArray(0)
                prims.add(GlPrim(vao[0], vbo[0], ibo[0], p.indices.size, indexType, p.material))
            }
            gpuMeshes.add(prims)
        }
        val nodes = ArrayList<GlNode>()
        for (n in model.nodes) {
            nodes.add(GlNode(
                n.name, n.mesh, n.translation[0], n.translation[1], n.translation[2],
                n.rotation[0], n.rotation[1], n.rotation[2], n.rotation[3],
                n.extraString("role"), n.extraString("kind"), n.extraString("side"),
                n.extraFloat("s_frac", 0f), n.extraFloat("lat", 0f), n.extraFloat("scale", 1f),
                n.extraInt("index", -1), n.extras != null
            ))
        }
        return GlModel(gpuMeshes, model.materials, nodes, model.animations)
    }

    private fun getTexture(path: String): Int {
        textures[path]?.let { return it }
        val assets = MainActivity.appAssets ?: return 0
        val bmp: Bitmap = ModelLoader.loadBitmap(assets, path, 512) ?: return 0
        val ids = IntArray(1); GLES30.glGenTextures(1, ids, 0)
        val id = ids[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_REPEAT)
        bmp.recycle()
        textures[path] = id
        return id
    }

    private fun circuitSlug(): String = GameController.CIRCUIT_IDS[
        controller.track.circuitId.coerceIn(0, GameController.CIRCUIT_IDS.size - 1)]

    private fun loadCircuitResources() {
        val track = controller.track
        if (track === builtTrackRef && builtCircuit == track.circuitId && trackLayers.isNotEmpty()) return
        if (track.n < 3) return
        for (layer in trackLayers) layer.dispose()
        trackLayers.clear()
        if (propsModel != null && propsCircuit != track.circuitId) {
            propsModel?.dispose()
            propsModel = null
        }
        if (propsModel == null) {
            val cid = circuitSlug()
            propsModel = loadModel("models/circuits/${cid}_props.glb")
            propsCircuit = track.circuitId
        }
        buildTrackLayers(track)
        builtTrackRef = track
        builtCircuit = track.circuitId
    }

    // ------------------------------------------------------------------
    // Track geometry generation from TrackData ribbons
    // ------------------------------------------------------------------
    private fun buildTrackLayers(track: TrackData) {
        val slug = circuitSlug()
        val segs = 900
        val asphalt = ArrayList<Float>(segs * 6 * 8)
        val kerb = ArrayList<Float>(segs * 6 * 8 * 2)
        val runoff = ArrayList<Float>(segs * 6 * 8 * 2)
        val grass = ArrayList<Float>(segs * 6 * 8 * 2)
        val walls = ArrayList<Float>(segs * 6 * 8 * 2)
        val hw = track.halfWidth
        val kw = track.kerbWidth
        val rw = track.runoffWidth
        val total = track.totalLen

        fun posAt(s: Float, lat: Float, hOff: Float): FloatArray {
            track.worldAt(s, lat, hOff, worldTmp)
            val elev = worldTmp[7]
            val bank = worldTmp[8]
            val y = elev + lat * sin(bank) + hOff
            return floatArrayOf(worldTmp[0], y, worldTmp[2], worldTmp[5], worldTmp[6], worldTmp[3], worldTmp[4], bank)
        }

        fun addQuad(arr: ArrayList<Float>, p00: FloatArray, p01: FloatArray, p10: FloatArray, p11: FloatArray,
                    u0: Float, u1: Float, v0: Float, v1: Float, nOut: FloatArray) {
            fun emit(p: FloatArray, u: Float, v: Float) {
                arr.add(p[0]); arr.add(p[1]); arr.add(p[2])
                arr.add(nOut[0]); arr.add(nOut[1]); arr.add(nOut[2])
                arr.add(u); arr.add(v)
            }
            val nx = nOut[0]; val ny = nOut[1]; val nz = nOut[2]
            arr.add(p00[0]); arr.add(p00[1]); arr.add(p00[2]); arr.add(nx); arr.add(ny); arr.add(nz); arr.add(u0); arr.add(v0)
            arr.add(p10[0]); arr.add(p10[1]); arr.add(p10[2]); arr.add(nx); arr.add(ny); arr.add(nz); arr.add(u1); arr.add(v0)
            arr.add(p01[0]); arr.add(p01[1]); arr.add(p01[2]); arr.add(nx); arr.add(ny); arr.add(nz); arr.add(u0); arr.add(v1)
            arr.add(p10[0]); arr.add(p10[1]); arr.add(p10[2]); arr.add(nx); arr.add(ny); arr.add(nz); arr.add(u1); arr.add(v0)
            arr.add(p11[0]); arr.add(p11[1]); arr.add(p11[2]); arr.add(nx); arr.add(ny); arr.add(nz); arr.add(u1); arr.add(v1)
            arr.add(p01[0]); arr.add(p01[1]); arr.add(p01[2]); arr.add(nx); arr.add(ny); arr.add(nz); arr.add(u0); arr.add(v1)
        }

        val up = floatArrayOf(0f, 1f, 0f)
        for (j in 0 until segs) {
            val s0 = total * j / segs
            val s1 = total * (j + 1) / segs
            val v0 = s0 / 6f
            val v1 = s1 / 6f
            // Asphalt ribbon
            val aL0 = posAt(s0, -hw, 0.01f); val aR0 = posAt(s0, hw, 0.01f)
            val aL1 = posAt(s1, -hw, 0.01f); val aR1 = posAt(s1, hw, 0.01f)
            addQuad(asphalt, aL0, aR0, aL1, aR1, -hw / 4f, hw / 4f, v0 * 1.5f, v1 * 1.5f, up)
            // Runoff strips both sides
            val roL0 = posAt(s0, -hw - kw, -0.02f); val roL1 = posAt(s1, -hw - kw, -0.02f)
            val roLO0 = posAt(s0, -hw - kw - rw, -0.10f); val roLO1 = posAt(s1, -hw - kw - rw, -0.10f)
            addQuad(runoff, roLO0, roL0, roLO1, roL1, -rw / 4f, 0f, v0, v1, up)
            val roR0 = posAt(s0, hw + kw, -0.02f); val roR1 = posAt(s1, hw + kw, -0.02f)
            val roRO0 = posAt(s0, hw + kw + rw, -0.10f); val roRO1 = posAt(s1, hw + kw + rw, -0.10f)
            addQuad(runoff, roR0, roRO0, roR1, roRO1, 0f, rw / 4f, v0, v1, up)
            // Grass / terrain apron out to 140 m both sides
            val gLat = hw + kw + rw + 140f
            val gL0 = posAt(s0, -gLat, -0.30f); val gL1 = posAt(s1, -gLat, -0.30f)
            addQuad(grass, gL0, roLO0, gL1, roLO1, -gLat / 12f, -(hw + kw + rw) / 12f, v0 * 1.5f, v1 * 1.5f, up)
            val gR0 = posAt(s0, gLat, -0.30f); val gR1 = posAt(s1, gLat, -0.30f)
            addQuad(grass, roRO0, gR0, roRO1, gR1, (hw + kw + rw) / 12f, gLat / 12f, v0 * 1.5f, v1 * 1.5f, up)
            // Kerbs only where track metadata enables them.
            val k0 = track.kerb[(j * track.n / segs) % track.n] > 0.45f
            val k1 = track.kerb[(((j + 1) * track.n / segs) % track.n)] > 0.45f
            if (k0 || k1) {
                val kL0a = posAt(s0, -hw, 0.02f); val kL0b = posAt(s0, -hw - kw, 0.02f)
                val kL1a = posAt(s1, -hw, 0.02f); val kL1b = posAt(s1, -hw - kw, 0.02f)
                addQuad(kerb, kL0b, kL0a, kL1b, kL1a, 0f, 1f, v0 * 2f, v1 * 2f, up)
                val kR0a = posAt(s0, hw, 0.02f); val kR0b = posAt(s0, hw + kw, 0.02f)
                val kR1a = posAt(s1, hw, 0.02f); val kR1b = posAt(s1, hw + kw, 0.02f)
                addQuad(kerb, kR0a, kR0b, kR1a, kR1b, 0f, 1f, v0 * 2f, v1 * 2f, up)
            }
            // Barrier walls at the outer edge both sides.
            val wLat = track.barrierLat()
            for (side in intArrayOf(-1, 1)) {
                val lat = wLat * side
                val w0 = posAt(s0, lat, 0f)
                val w1 = posAt(s1, lat, 0f)
                val t0 = posAt(s0, lat, 1.15f)
                val t1 = posAt(s1, lat, 1.15f)
                val nrm = if (side < 0) floatArrayOf(-w0[5], 0f, -w0[6]) else floatArrayOf(w0[5], 0f, w0[6])
                if (side < 0) addQuad(walls, w1, w0, t1, t0, v1 * 0.7f, v0 * 0.7f, 0f, 1f, nrm)
                else addQuad(walls, w0, w1, t0, t1, v0 * 0.7f, v1 * 0.7f, 0f, 1f, nrm)
            }
        }
        val specs = listOf(
            Triple("asphalt", asphalt, "${slug}/asphalt"),
            Triple("kerb", kerb, "${slug}/kerb"),
            Triple("runoff", runoff, "${slug}/runoff"),
            Triple("grass", grass, "${slug}/grass"),
            Triple("wall", walls, "${slug}/wall")
        )
        for ((_, arr, texBase) in specs) {
            if (arr.isEmpty()) continue
            val floats = arr.size
            val buf = ByteBuffer.allocateDirect(floats * 4).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            buf.put(arr.toFloatArray()); buf.flip()
            val vbo = IntArray(1); GLES30.glGenBuffers(1, vbo, 0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, floats * 4, buf, GLES30.GL_STATIC_DRAW)
            val vao = IntArray(1); GLES30.glGenVertexArrays(1, vao, 0)
            GLES30.glBindVertexArray(vao[0])
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 32, 0)
            GLES30.glEnableVertexAttribArray(1)
            GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, 32, 12)
            GLES30.glEnableVertexAttribArray(2)
            GLES30.glVertexAttribPointer(2, 2, GLES30.GL_FLOAT, false, 32, 24)
            GLES30.glBindVertexArray(0)
            val texName = if (slug == "desert" && texBase.endsWith("/asphalt")) "tarmac_night" else texBase.substringAfterLast("/")
            trackLayers.add(TrackLayer(vao[0], vbo[0], floats / 8, "textures/circuits/${slug}/${texName}_albedo.png"))
        }
    }

    // ------------------------------------------------------------------
    // Per-frame state interpolation and environment
    // ------------------------------------------------------------------
    private fun interp(field: Int): Float = controller.interp(field)
    private fun interpCar(i: Int, field: Int): Float = controller.interpCar(i, field)

    private fun syncSnapshot(dt: Float) {
        val s = controller.currSnap
        val totalCars = interp(Snap.TOTAL_CARS).toInt().coerceIn(1, 20)
        for (i in 0 until 20) {
            val active = if (i == 0) 1f else if (i < totalCars) interpCar(i, Snap.CAR_ACTIVE) else 0f
            val rx = interpCar(i, Snap.CAR_X)
            val ry = interpCar(i, Snap.CAR_Y)
            val h = interpCar(i, Snap.CAR_HEADING)
            val elev = interpCar(i, Snap.CAR_ELEV)
            carHeading[i] = h
            carWorld[i][0] = rx
            carWorld[i][1] = elev + 0.0f
            carWorld[i][2] = -ry
            carFwd[i][0] = cos(h); carFwd[i][1] = 0f; carFwd[i][2] = -sin(h)
            carRight[i][0] = -sin(h); carRight[i][1] = 0f; carRight[i][2] = -cos(h)
            val sp = max(0f, interpCar(i, Snap.CAR_SPEED)) / 3.6f
            carSpeed[i] = sp
            wheelSpin[i] += sp / 0.36f * dt
            if (wheelSpin[i] > 10000f) wheelSpin[i] = 0f
            val drs = interpCar(i, Snap.CAR_DRS_STATE)
            val target = if (drs > 1.5f) 1f else 0f
            drsAnim[i] += (target - drsAnim[i]) * min(1f, dt * 10f)
            if (active < 0.5f) carElev[i] = elev else carElev[i] = elev
        }
        val scX = s[Snap.EXTRA_SC_X]
        val scY = s[Snap.EXTRA_SC_Y]
        val scPrevX = controller.prevSnap[Snap.EXTRA_SC_X]
        val scPrevY = controller.prevSnap[Snap.EXTRA_SC_Y]
        val a = controller.alpha
        val ix = scPrevX + (scX - scPrevX) * a
        val iy = scPrevY + (scY - scPrevY) * a
        var sh0 = controller.prevSnap[Snap.EXTRA_SC_HEADING]
        var sh1 = s[Snap.EXTRA_SC_HEADING]
        var dh = sh1 - sh0
        while (dh > PI_F) dh -= 2f * PI_F
        while (dh < -PI_F) dh += 2f * PI_F
        safetyHeading = sh0 + dh * a
        // Safety car sits on track surface at its s position.
        val scS = s[Snap.SC_S]
        val scLat = s[Snap.SC_LAT]
        var sy = 0f
        if (controller.track.n > 2) {
            controller.track.worldAt(scS, scLat, 0f, worldTmp)
            sy = worldTmp[7] + scLat * sin(worldTmp[8])
        }
        safetyWorld[0] = ix
        safetyWorld[1] = sy
        safetyWorld[2] = -iy
        safetyActive = s[Snap.EXTRA_SC_ACTIVE] > 0.5f && s[Snap.SC_ACTIVE] > 0.5f
    }

    private fun normalize3(a: FloatArray) {
        val l = sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2])
        if (l > 1e-5f) { a[0] /= l; a[1] /= l; a[2] /= l }
    }

    private fun setupEnvironment() {
        val track = controller.track
        val s = controller.currSnap
        val rain = interp(Snap.WEATHER_RAIN).coerceIn(0f, 1f)
        var night = 0f
        when (track.timeOfDay) {
            0 -> { // parkland day
                sunDir = floatArrayOf(0.45f, 0.82f, 0.35f)
                sunColor = floatArrayOf(1.15f, 1.08f, 0.95f)
                ambient = floatArrayOf(0.30f, 0.36f, 0.44f)
                skyTop = floatArrayOf(0.10f, 0.36f, 0.78f)
                skyHorizon = floatArrayOf(0.64f, 0.80f, 0.95f)
                fogColor = floatArrayOf(0.62f, 0.75f, 0.88f)
                fogDensity = 0.0024f
            }
            1 -> { // figure8 morning
                sunDir = floatArrayOf(-0.55f, 0.66f, 0.45f)
                sunColor = floatArrayOf(1.2f, 1.02f, 0.80f)
                ambient = floatArrayOf(0.32f, 0.34f, 0.40f)
                skyTop = floatArrayOf(0.20f, 0.42f, 0.76f)
                skyHorizon = floatArrayOf(0.90f, 0.82f, 0.70f)
                fogColor = floatArrayOf(0.80f, 0.78f, 0.72f)
                fogDensity = 0.0028f
            }
            2 -> { // mountain overcast
                sunDir = floatArrayOf(0.25f, 0.88f, -0.30f)
                sunColor = floatArrayOf(0.62f, 0.68f, 0.78f)
                ambient = floatArrayOf(0.30f, 0.34f, 0.42f)
                skyTop = floatArrayOf(0.34f, 0.40f, 0.50f)
                skyHorizon = floatArrayOf(0.66f, 0.70f, 0.76f)
                fogColor = floatArrayOf(0.62f, 0.66f, 0.72f)
                fogDensity = 0.0045f
            }
            3 -> { // harbor afternoon
                sunDir = floatArrayOf(0.60f, 0.72f, 0.25f)
                sunColor = floatArrayOf(1.12f, 1.04f, 0.92f)
                ambient = floatArrayOf(0.32f, 0.38f, 0.46f)
                skyTop = floatArrayOf(0.14f, 0.40f, 0.78f)
                skyHorizon = floatArrayOf(0.70f, 0.82f, 0.92f)
                fogColor = floatArrayOf(0.66f, 0.76f, 0.86f)
                fogDensity = 0.0026f
            }
            4 -> { // desert night
                night = 1f
                sunDir = floatArrayOf(-0.25f, 0.70f, 0.40f)
                sunColor = floatArrayOf(0.16f, 0.20f, 0.34f)
                ambient = floatArrayOf(0.045f, 0.055f, 0.095f)
                skyTop = floatArrayOf(0.012f, 0.016f, 0.045f)
                skyHorizon = floatArrayOf(0.055f, 0.065f, 0.115f)
                fogColor = floatArrayOf(0.035f, 0.04f, 0.075f)
                fogDensity = 0.0030f
            }
            else -> { // coastal sunset
                sunDir = floatArrayOf(-0.85f, 0.22f, 0.35f)
                sunColor = floatArrayOf(1.35f, 0.72f, 0.38f)
                ambient = floatArrayOf(0.30f, 0.26f, 0.34f)
                skyTop = floatArrayOf(0.18f, 0.24f, 0.56f)
                skyHorizon = floatArrayOf(0.98f, 0.55f, 0.28f)
                fogColor = floatArrayOf(0.78f, 0.48f, 0.36f)
                fogDensity = 0.0034f
            }
        }
        nightAmount = night
        if (rain > 0.02f) {
            val grey = 0.55f + 0.25f * (1f - rain)
            skyTop = floatArrayOf(skyTop[0] * 0.6f + 0.12f, skyTop[1] * 0.6f + 0.14f, skyTop[2] * 0.6f + 0.17f)
            skyHorizon = floatArrayOf(grey * 0.78f, grey * 0.82f, grey * 0.88f)
            fogColor = floatArrayOf(fogColor[0] * 0.72f + 0.10f, fogColor[1] * 0.72f + 0.11f, fogColor[2] * 0.72f + 0.13f)
            sunColor = floatArrayOf(sunColor[0] * (0.45f + 0.4f * (1f - rain)), sunColor[1] * (0.45f + 0.4f * (1f - rain)), sunColor[2] * (0.5f + 0.4f * (1f - rain)))
            ambient = floatArrayOf(ambient[0] * 1.08f, ambient[1] * 1.08f, ambient[2] * 1.12f)
            fogDensity *= 1f + rain * 1.4f
            nightAmount = night * (1f - rain * 0.35f)
        }
        normalize3(sunDir)

        // Point lights
        numPointLights = 0
        val slug = circuitSlug()
        if (slug == "desert" && night > 0.5f) {
            val fracs = floatArrayOf(0.10f, 0.30f, 0.52f, 0.74f, 0.92f)
            for (f in fracs) {
                track.worldAt(f * track.totalLen, 0f, 0f, worldTmp)
                val elev = worldTmp[7]
                addPointLight(worldTmp[0], elev + 12.4f, worldTmp[2], 58f, 1.75f, 1.55f, 1.25f)
            }
        }
        if (slug == "harbor") {
            for (f in floatArrayOf(0.575f, 0.605f, 0.635f, 0.665f)) {
                track.worldAt(f * track.totalLen, 0f, 0f, worldTmp)
                addPointLight(worldTmp[0], worldTmp[7] + 5.0f, worldTmp[2], 27f, 1.35f, 0.92f, 0.52f)
            }
        }
        if (slug == "sunset" || slug == "parkland" || slug == "figure8" || slug == "mountain") {
            // Pit building glow in low light.
        }
        // Player headlight in tunnel/night/rain.
        val inTunnel = slug == "harbor"
        val headlightOn = (inTunnel || night > 0.5f || rain > 0.25f)
        if (headlightOn && numPointLights < MAX_POINT_LIGHTS) {
            val hx = carWorld[0][0] + carFwd[0][0] * 2.2f
            val hy = carWorld[0][1] + 0.85f
            val hz = carWorld[0][2] + carFwd[0][2] * 2.2f
            addPointLight(hx, hy, hz, 34f, 1.7f, 1.65f, 1.5f)
        }
        // Brighten ambient slightly for harbor tunnel zone is handled by lamps + headlight.
    }

    private fun addPointLight(x: Float, y: Float, z: Float, range: Float, r: Float, g: Float, b: Float) {
        if (numPointLights >= MAX_POINT_LIGHTS) return
        val i = numPointLights
        pointLights[i * 4 + 0] = x
        pointLights[i * 4 + 1] = y
        pointLights[i * 4 + 2] = z
        pointLights[i * 4 + 3] = range
        pointLightColors[i * 3 + 0] = r
        pointLightColors[i * 3 + 1] = g
        pointLightColors[i * 3 + 2] = b
        numPointLights++
    }

    // ------------------------------------------------------------------
    // Matrix helpers
    // ------------------------------------------------------------------
    private fun setBasis(dst: FloatArray, xAxis: FloatArray, yAxis: FloatArray, zAxis: FloatArray, pos: FloatArray) {
        Matrix.setIdentityM(dst, 0)
        dst[0] = xAxis[0]; dst[1] = xAxis[1]; dst[2] = xAxis[2]; dst[3] = 0f
        dst[4] = yAxis[0]; dst[5] = yAxis[1]; dst[6] = yAxis[2]; dst[7] = 0f
        dst[8] = zAxis[0]; dst[9] = zAxis[1]; dst[10] = zAxis[2]; dst[11] = 0f
        dst[12] = pos[0]; dst[13] = pos[1]; dst[14] = pos[2]; dst[15] = 1f
    }

    private fun quatToMatrix(qx: Float, qy: Float, qz: Float, qw: Float, dst: FloatArray) {
        val xx = qx * qx; val yy = qy * qy; val zz = qz * qz
        val xy = qx * qy; val xz = qx * qz; val yz = qy * qz
        val wx = qw * qx; val wy = qw * qy; val wz = qw * qz
        Matrix.setIdentityM(dst, 0)
        dst[0] = 1f - 2f * (yy + zz); dst[1] = 2f * (xy + wz); dst[2] = 2f * (xz - wy)
        dst[4] = 2f * (xy - wz); dst[5] = 1f - 2f * (xx + zz); dst[6] = 2f * (yz + wx)
        dst[8] = 2f * (xz + wy); dst[9] = 2f * (yz - wx); dst[10] = 1f - 2f * (xx + yy)
    }

    private fun buildCarBase(i: Int, out: FloatArray) {
        val up = floatArrayOf(0f, 1f, 0f)
        setBasis(out, carRight[i], up, carFwd[i], carWorld[i])
    }

    private fun buildHeadingBase(pos: FloatArray, heading: Float, out: FloatArray) {
        val fwd = floatArrayOf(cos(heading), 0f, -sin(heading))
        val right = floatArrayOf(-sin(heading), 0f, -cos(heading))
        setBasis(out, right, floatArrayOf(0f, 1f, 0f), fwd, pos)
    }

    private fun buildPropPlacement(track: TrackData, sFrac: Float, lat: Float, scale: Float, out: FloatArray) {
        track.worldAt(sFrac * track.totalLen, lat, 0f, worldTmp)
        val pos = floatArrayOf(worldTmp[0], worldTmp[7] + lat * sin(worldTmp[8]), worldTmp[2])
        val right = floatArrayOf(worldTmp[5], 0f, worldTmp[6])
        val fwd = floatArrayOf(worldTmp[3], 0f, worldTmp[4])
        setBasis(out, right, floatArrayOf(0f, 1f, 0f), fwd, pos)
        if (scale != 1f) {
            Matrix.scaleM(out, 0, scale, scale, scale)
        }
    }

    // ------------------------------------------------------------------
    // Drawing
    // ------------------------------------------------------------------
    private fun setPbrGlobals(prog: Int, viewProjM: FloatArray, camPosArr: FloatArray,
                              reflectionPass: Boolean, enableReflectionSample: Boolean) {
        GLES30.glUseProgram(prog)
        GLES30.glUniformMatrix4fv(u(uPbr, "uViewProj"), 1, false, viewProjM, 0)
        GLES30.glUniformMatrix4fv(u(uPbr, "uLightSpace"), 1, false, lightSpace, 0)
        GLES30.glUniformMatrix4fv(u(uPbr, "uReflectionVP"), 1, false, reflViewProj, 0)
        GLES30.glUniform3f(u(uPbr, "uCamPos"), camPosArr[0], camPosArr[1], camPosArr[2])
        GLES30.glUniform3f(u(uPbr, "uSunDir"), sunDir[0], sunDir[1], sunDir[2])
        GLES30.glUniform3f(u(uPbr, "uSunColor"), sunColor[0], sunColor[1], sunColor[2])
        GLES30.glUniform3f(u(uPbr, "uAmbient"), ambient[0], ambient[1], ambient[2])
        GLES30.glUniform3f(u(uPbr, "uFogColor"), fogColor[0], fogColor[1], fogColor[2])
        GLES30.glUniform1f(u(uPbr, "uWetness"), interp(Snap.TRACK_WETNESS).coerceIn(0f, 1f))
        GLES30.glUniform1f(u(uPbr, "uRain"), interp(Snap.WEATHER_RAIN).coerceIn(0f, 1f))
        GLES30.glUniform1f(u(uPbr, "uFogDensity"), fogDensity)
        GLES30.glUniform1f(u(uPbr, "uNight"), nightAmount)
        GLES30.glUniform1f(u(uPbr, "uShadowStrength"), if (nightAmount > 0.6f) 0.45f else 0.92f)
        GLES30.glUniform1f(u(uPbr, "uKeel"), 0f)
        val headlight = if (circuitSlug() == "harbor" || nightAmount > 0.5f || interp(Snap.WEATHER_RAIN) > 0.25f) 1f else 0f
        GLES30.glUniform1f(u(uPbr, "uHeadlight"), headlight)
        GLES30.glUniform3f(u(uPbr, "uPlayerPos"), carWorld[0][0], carWorld[0][1], carWorld[0][2])
        GLES30.glUniform3f(u(uPbr, "uPlayerFwd"), carFwd[0][0], carFwd[0][1], carFwd[0][2])
        GLES30.glUniform1i(u(uPbr, "uNumLights"), numPointLights)
        if (numPointLights > 0) {
            GLES30.glUniform4fv(u(uPbr, "uLights[0]"), numPointLights, pointLights, 0)
            GLES30.glUniform3fv(u(uPbr, "uLightColor[0]"), numPointLights, pointLightColors, 0)
        }
        // Environment cubemap + planar reflection + per-draw defaults.
        GLES30.glUniform1f(u(uPbr, "uEnvMaxLod"), max(envMapMaxLod, 0.001f))
        GLES30.glUniform3f(u(uPbr, "uEnvTint"), envTint[0], envTint[1], envTint[2])
        GLES30.glUniform1f(u(uPbr, "uClearcoat"), 0f)
        GLES30.glUniform1f(u(uPbr, "uClearcoatRough"), 0.045f)
        GLES30.glUniform1f(u(uPbr, "uCarMode"), 0f)
        GLES30.glUniform3f(u(uPbr, "uCarOrigin"), 0f, 0f, 0f)
        GLES30.glUniform3f(u(uPbr, "uCarRight"), 1f, 0f, 0f)
        GLES30.glUniform3f(u(uPbr, "uCarFwd"), 0f, 0f, 1f)
        GLES30.glUniform1f(u(uPbr, "uCarWheelX"), 0.86f)
        GLES30.glUniform1f(u(uPbr, "uCarWheelZ"), 1.62f)
        GLES30.glUniform1f(u(uPbr, "uHasReflection"), if (enableReflectionSample) 1f else 0f)
        GLES30.glUniform1i(u(uPbr, "uRoadSurface"), 0)
        GLES30.glUniform1f(u(uPbr, "uTrackHalfWidth"), controller.track.halfWidth)
        if (reflectionPass) {
            // Keep only geometry above the local road mirror plane.
            GLES30.glUniform1f(u(uPbr, "uClipEnable"), 1f)
            GLES30.glUniform4f(u(uPbr, "uClipPlane"), 0f, 1f, 0f, -roadPlaneY)
        } else {
            GLES30.glUniform1f(u(uPbr, "uClipEnable"), 0f)
            GLES30.glUniform4f(u(uPbr, "uClipPlane"), 0f, 1f, 0f, 0f)
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0); GLES30.glUniform1i(u(uPbr, "uAlbedoTex"), 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1); GLES30.glUniform1i(u(uPbr, "uNormalTex"), 1)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2); GLES30.glUniform1i(u(uPbr, "uRoughTex"), 2)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE3); GLES30.glUniform1i(u(uPbr, "uShadowMap"), 3)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shadowTex)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE4); GLES30.glUniform1i(u(uPbr, "uWetMaskTex"), 4)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shadowTex)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE5); GLES30.glUniform1i(u(uPbr, "uReflectionTex"), 5)
        val reflTex = if (enableReflectionSample && reflTarget.tex != 0) reflTarget.tex else shadowTex
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, reflTex)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE6); GLES30.glUniform1i(u(uPbr, "uEnvMap"), 6)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_CUBE_MAP, envMapTex)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shadowTex)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shadowTex)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shadowTex)
    }

    private fun bindShadowUniform(prog: Int, map: HashMap<String, Int>) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shadowTex)
        GLES30.glUniform1i(u(map, "uShadowMap"), 3)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    private fun drawSky(invVP: FloatArray = invViewProj, cam: FloatArray = camPos) {
        GLES30.glUseProgram(skyProg)
        GLES30.glDepthMask(false)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glUniformMatrix4fv(u(uSky, "uInvViewProj"), 1, false, invVP, 0)
        GLES30.glUniform3f(u(uSky, "uCamPos"), cam[0], cam[1], cam[2])
        GLES30.glUniform3f(u(uSky, "uSunDir"), sunDir[0], sunDir[1], sunDir[2])
        GLES30.glUniform3f(u(uSky, "uSunColor"), sunColor[0], sunColor[1], sunColor[2])
        GLES30.glUniform3f(u(uSky, "uSkyTop"), skyTop[0], skyTop[1], skyTop[2])
        GLES30.glUniform3f(u(uSky, "uSkyHorizon"), skyHorizon[0], skyHorizon[1], skyHorizon[2])
        GLES30.glUniform3f(u(uSky, "uFogColor"), fogColor[0], fogColor[1], fogColor[2])
        GLES30.glUniform1f(u(uSky, "uNight"), nightAmount)
        GLES30.glUniform1f(u(uSky, "uRain"), interp(Snap.WEATHER_RAIN).coerceIn(0f, 1f))
        GLES30.glUniform1f(u(uSky, "uClipEnable"), 0f)
        GLES30.glUniform4f(u(uSky, "uClipPlane"), 0f, 1f, 0f, 0f)
        GLES30.glBindVertexArray(emptyVao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glBindVertexArray(0)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthMask(true)
    }

    private fun drawTrack() {
        if (trackLayers.isEmpty()) return
        val prog = pbrProg
        val slug = circuitSlug()
        val wet = interp(Snap.TRACK_WETNESS).coerceIn(0f, 1f)
        val nightTarmac = slug == "desert" && nightAmount > 0.5f
        for (layer in trackLayers) {
            val layerName = layer.texName.substringAfterLast("/").removeSuffix("_albedo.png")
            var albedoPath = layer.texName
            if (nightTarmac && layerName == "asphalt") {
                albedoPath = "textures/circuits/$slug/tarmac_night_albedo.png"
            }
            val base = albedoPath.removeSuffix("_albedo.png")
            val albedo = getTexture(albedoPath)
            val normal = try { getTexture(base + "_normal.png") } catch (e: Throwable) { 0 }
            val rough = getTexture(base + "_roughness.png")
            val wetMask = try { getTexture("textures/circuits/$slug/wet_mask.png") } catch (e: Throwable) { 0 }
            if (albedo == 0) continue
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, albedo)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, if (normal != 0) normal else rough)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE2); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rough)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE4); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, if (wetMask != 0) wetMask else shadowTex)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            val isRoad = layerName == "asphalt" || layerName == "tarmac_night"
            GLES30.glUniform1f(u(uPbr, "uRoadSurface"), if (isRoad) 1f else 0f)
            GLES30.glUniform1f(u(uPbr, "uClearcoat"), 0f)
            GLES30.glUniform1f(u(uPbr, "uCarMode"), 0f)
            GLES30.glUniform1i(u(uPbr, "uTexMode"), if (normal != 0) 1 else 2)
            GLES30.glUniform3f(u(uPbr, "uBaseColor"), 1f, 1f, 1f)
            GLES30.glUniform3f(u(uPbr, "uEmissive"), 0f, 0f, 0f)
            GLES30.glUniform1f(u(uPbr, "uAlpha"), 1f)
            val isGrass = layerName == "grass"
            GLES30.glUniform1f(u(uPbr, "uMetallic"), if (layerName == "wall") 0.15f else 0.0f)
            GLES30.glUniform1f(u(uPbr, "uRoughness"), when (layerName) {
                "asphalt" -> 0.90f
                "tarmac_night" -> 0.64f
                "kerb" -> 0.72f
                "wall" -> 0.65f
                "grass" -> 0.96f
                else -> 0.86f
            })
            if (isGrass) {
                // Grass does not get glossy from rain.
                GLES30.glUniform1f(u(uPbr, "uWetness"), wet * 0.15f)
            } else {
                GLES30.glUniform1f(u(uPbr, "uWetness"), wet)
            }
            val identity = FloatArray(16); Matrix.setIdentityM(identity, 0)
            GLES30.glUniformMatrix4fv(u(uPbr, "uModel"), 1, false, identity, 0)
            GLES30.glBindVertexArray(layer.vao)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, layer.vertexCount)
            GLES30.glBindVertexArray(0)
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    private fun drawProps(progIsDepth: Boolean) {
        val model = propsModel ?: return
        val track = controller.track
        val startLights = interp(Snap.START_LIGHTS).toInt()
        for (node in model.nodes) {
            if (node.mesh < 0 || node.mesh >= model.meshes.size) continue
            val prims = model.meshes[node.mesh]
            if (prims.isEmpty()) continue
            val isLightNode = node.kind == "start_light"
            buildPropPlacement(track, node.sFrac, node.lat, node.scale, propPlace)
            val dxp = propPlace[12] - camPos[0]
            val dzp = propPlace[14] - camPos[2]
            val d2 = dxp * dxp + dzp * dzp
            if (progIsDepth && d2 > 140f * 140f) continue
            if (!progIsDepth && d2 > 460f * 460f) continue
            // local node transform
            Matrix.setIdentityM(tmpA, 0)
            Matrix.rotateM(tmpA, 0, 0f, 1f, 0f, 0f)
            val quat = FloatArray(16); quatToMatrix(node.rx, node.ry, node.rz, node.rw, quat)
            Matrix.translateM(quat, 0, node.tx, node.ty, node.tz)
            Matrix.multiplyMM(tmpM, 0, propPlace, 0, quat, 0)
            if (progIsDepth) {
                GLES30.glUniformMatrix4fv(u(uDepth, "uModel"), 1, false, tmpM, 0)
                for (prim in prims) {
                    GLES30.glBindVertexArray(prim.vao)
                    GLES30.glDrawElements(GLES30.GL_TRIANGLES, prim.indexCount, prim.indexType, 0)
                }
                continue
            }
            GLES30.glUniformMatrix4fv(u(uPbr, "uModel"), 1, false, tmpM, 0)
            GLES30.glUniform1i(u(uPbr, "uTexMode"), 0)
            GLES30.glUniform1f(u(uPbr, "uAlpha"), 1f)
            GLES30.glUniform1f(u(uPbr, "uRoadSurface"), 0f)
            GLES30.glUniform1f(u(uPbr, "uCarMode"), 0f)
            for (prim in prims) {
                val mat = model.materials.getOrNull(prim.material) ?: continue
                var br = mat.baseColor[0]; var bg = mat.baseColor[1]; var bb = mat.baseColor[2]
                var er = mat.emissive[0]; var eg = mat.emissive[1]; var eb = mat.emissive[2]
                var rough = mat.roughness
                var metal = mat.metallic
                var cc = 0f; var ccRough = 0.045f
                when (mat.name) {
                    "start_light" -> {
                        if (isLightNode && node.lightIndex < startLights && startLights in 1..5) {
                            er = 3.2f; eg = 0.08f; eb = 0.05f
                            br = 1f; bg = 0.08f; bb = 0.05f
                        } else {
                            er = 0.02f; eg = 0.005f; eb = 0.005f
                            br = 0.12f; bg = 0.03f; bb = 0.03f
                        }
                    }
                    "floodlight_lamp" -> {
                        if (nightAmount > 0.4f) { er = 4.2f; eg = 3.8f; eb = 3.1f } else { er = 0.5f; eg = 0.48f; eb = 0.4f }
                    }
                    "tunnel_lamp" -> { er = 2.4f; eg = 1.7f; eb = 0.9f }
                    "prop_water" -> { rough = 0.08f; metal = 0.45f; cc = 0.85f; ccRough = 0.03f }
                    "prop_glass" -> { cc = 1f; ccRough = 0.035f }
                    "prop_steel" -> { cc = 0.35f; ccRough = 0.09f }
                    "prop_roof" -> { cc = 0.45f; ccRough = 0.10f }
                }
                GLES30.glUniform1f(u(uPbr, "uClearcoat"), cc)
                GLES30.glUniform1f(u(uPbr, "uClearcoatRough"), ccRough)
                GLES30.glUniform3f(u(uPbr, "uBaseColor"), br, bg, bb)
                GLES30.glUniform3f(u(uPbr, "uEmissive"), er, eg, eb)
                GLES30.glUniform1f(u(uPbr, "uMetallic"), metal)
                GLES30.glUniform1f(u(uPbr, "uRoughness"), rough)
                GLES30.glUniform1f(u(uPbr, "uWetness"), 0f)
                GLES30.glBindVertexArray(prim.vao)
                GLES30.glDrawElements(GLES30.GL_TRIANGLES, prim.indexCount, prim.indexType, 0)
            }
        }
    }

    private val compoundColors = arrayOf(
        floatArrayOf(0.78f, 0.10f, 0.10f),
        floatArrayOf(0.86f, 0.70f, 0.10f),
        floatArrayOf(0.86f, 0.86f, 0.88f),
        floatArrayOf(0.10f, 0.66f, 0.24f),
        floatArrayOf(0.10f, 0.36f, 0.82f)
    )

    private fun drawCars(depthOnly: Boolean) {
        val totalCars = interp(Snap.TOTAL_CARS).toInt().coerceIn(1, 20)
        val f1 = f1Model
        if (f1 != null) {
            for (i in 0 until totalCars) {
                val retired = if (i == 0) interp(Snap.RETIRED) else interpCar(i, Snap.CAR_RETIRED)
                if (retired > 0.5f) continue
                if (i > 0 && interpCar(i, Snap.CAR_ACTIVE) < 0.5f) continue
                val cdx = carWorld[i][0] - camPos[0]
                val cdz = carWorld[i][2] - camPos[2]
                val cd2 = cdx * cdx + cdz * cdz
                if (depthOnly && cd2 > 95f * 95f) continue
                if (!depthOnly && cd2 > 330f * 330f) continue
                buildCarBase(i, tmpM)
                drawCarModel(f1, tmpM, i, depthOnly)
            }
        }
        // Time-trial ghost car
        if (!depthOnly && interp(Snap.SESSION_MODE).toInt() == Snap.SESSION_TIME_TRIAL && interp(Snap.EXTRA_GHOST_ACTIVE) > 0.5f) {
            val gx = interp(Snap.EXTRA_GHOST_X)
            val gy = interp(Snap.EXTRA_GHOST_Y)
            val gh = interp(Snap.EXTRA_GHOST_HEADING)
            var elev = 0f
            if (controller.track.n > 2) {
                controller.track.worldAt(0f, 0f, 0f, worldTmp)
                elev = 0f
            }
            val pos = floatArrayOf(gx, carWorld[0][1] * 0.0f + 0.0f + elev, -gy)
            // Use interpolated elevation from ghost position via track lookup.
            pos[1] = ghostElevation(gx, gy)
            buildHeadingBase(pos, gh, tmpB)
            f1Model?.let { drawCarModel(it, tmpB, 0, false, ghost = true) }
        }
        // Safety car
        if (safetyActive && !depthOnly) {
            val sc = safetyModel
            if (sc != null) {
                buildHeadingBase(safetyWorld, safetyHeading, tmpM)
                drawSafetyModel(sc, tmpM)
            }
        } else if (safetyActive && depthOnly) {
            val sc = safetyModel
            if (sc != null) {
                buildHeadingBase(safetyWorld, safetyHeading, tmpM)
                drawSafetyModelDepth(sc, tmpM)
            }
        }
    }

    private fun ghostElevation(rx: Float, ry: Float): Float {
        val track = controller.track
        if (track.n < 3) return 0f
        // Nearest sample search (coarse) for terrain height.
        var best = 1e18f
        var bestI = 0
        val step = max(1, track.n / 128)
        var i = 0
        while (i < track.n) {
            val dx = track.px[i] - rx
            val dy = track.py[i] - ry
            val d = dx * dx + dy * dy
            if (d < best) { best = d; bestI = i }
            i += step
        }
        return track.elev[bestI]
    }

    private fun drawCarModel(model: GlModel, base: FloatArray, carIdx: Int, depthOnly: Boolean, ghost: Boolean = false) {
        val isPlayer = carIdx == 0
        val team = if (ghost) 0 else interpCar(carIdx, Snap.CAR_TEAM).toInt().coerceIn(0, 9)
        val compound = if (isPlayer && !ghost) interp(Snap.COMPOUND).toInt() else interpCar(carIdx, Snap.COMPOUND).toInt()
        val steer = if (isPlayer && !ghost) interp(Snap.STEER) else 0f
        val brake = if (isPlayer && !ghost) interp(Snap.BRAKE) else 0f
        val dmgSeverity = if (isPlayer && !ghost) 0f else interpCar(carIdx, Snap.CAR_DAMAGE)
        val wingL = if (isPlayer && !ghost) interp(Snap.WING_LEFT) else min(1f, dmgSeverity * 0.55f)
        val wingR = if (isPlayer && !ghost) interp(Snap.WING_RIGHT) else min(1f, dmgSeverity * 0.55f)
        val wet = interp(Snap.TRACK_WETNESS)
        val drsOpen = if (ghost) 0f else drsAnim[carIdx]
        val spinDeg = Math.toDegrees((wheelSpin[carIdx] % (2f * PI_F * 100f)).toDouble()).toFloat()
        val rad2deg = 180f / PI_F
        val livery = if (!depthOnly) getTexture("textures/teams/livery_${team % 10}.png") else 0
        if (!depthOnly) {
            GLES30.glUniform1f(u(uPbr, "uCarMode"), 1f)
            GLES30.glUniform1f(u(uPbr, "uRoadSurface"), 0f)
            GLES30.glUniform3f(u(uPbr, "uCarOrigin"), base[12], base[13], base[14])
            GLES30.glUniform3f(u(uPbr, "uCarRight"), base[0], base[1], base[2])
            GLES30.glUniform3f(u(uPbr, "uCarFwd"), base[8], base[9], base[10])
            GLES30.glUniform1f(u(uPbr, "uCarWheelX"), 0.86f)
            GLES30.glUniform1f(u(uPbr, "uCarWheelZ"), 1.62f)
        }

        for (node in model.nodes) {
            if (node.mesh < 0 || node.mesh >= model.meshes.size) continue
            val prims = model.meshes[node.mesh]
            if (prims.isEmpty()) continue
            val role = node.role
            // Build local transform
            when (role) {
                "front_wing_damage" -> {
                    val dmg = if (node.side == "left") wingL else wingR
                    if (dmg > 0.80f) continue
                    Matrix.setIdentityM(tmpA, 0)
                    if (dmg > 0.01f) {
                        Matrix.translateM(tmpA, 0, 0f, -0.10f * dmg, 0.05f * dmg)
                        val ang = (if (node.side == "left") 1f else -1f) * dmg * 28f
                        Matrix.rotateM(tmpA, 0, ang, 0f, 0f, 1f)
                        Matrix.rotateM(tmpA, 0, dmg * 10f, 1f, 0f, 0f)
                    }
                    val q = FloatArray(16); quatToMatrix(node.rx, node.ry, node.rz, node.rw, q)
                    Matrix.translateM(q, 0, node.tx, node.ty, node.tz)
                    Matrix.multiplyMM(localM, 0, tmpA, 0, q, 0)
                }
                "wheel" -> {
                    val front = node.name.endsWith("fl") || node.name.endsWith("fr")
                    Matrix.setIdentityM(localM, 0)
                    Matrix.translateM(localM, 0, node.tx, node.ty, node.tz)
                    if (front) Matrix.rotateM(localM, 0, steer * 26f, 0f, 1f, 0f)
                    Matrix.rotateM(localM, 0, spinDeg, 1f, 0f, 0f)
                }
                "drs_flap" -> {
                    Matrix.setIdentityM(localM, 0)
                    Matrix.translateM(localM, 0, node.tx, node.ty, node.tz)
                    Matrix.rotateM(localM, 0, -drsOpen * 52f, 1f, 0f, 0f)
                }
                "steering_wheel" -> {
                    Matrix.setIdentityM(localM, 0)
                    Matrix.translateM(localM, 0, 0f, 0.62f, 0.12f)
                    Matrix.rotateM(localM, 0, -steer * 120f, 0f, 0f, 1f)
                    Matrix.translateM(localM, 0, 0f, -0.62f, -0.12f)
                    val q = FloatArray(16); quatToMatrix(node.rx, node.ry, node.rz, node.rw, q)
                    Matrix.translateM(q, 0, node.tx, node.ty, node.tz)
                    Matrix.multiplyMM(localM, 0, localM, 0, q, 0)
                }
                "floor_damage" -> {
                    Matrix.setIdentityM(localM, 0)
                    if (isPlayer && !ghost) {
                        val fd = interp(Snap.FLOOR_DAMAGE)
                        Matrix.translateM(localM, 0, 0f, -0.04f * fd, 0f)
                    }
                    val q = FloatArray(16); quatToMatrix(node.rx, node.ry, node.rz, node.rw, q)
                    Matrix.translateM(q, 0, node.tx, node.ty, node.tz)
                    Matrix.multiplyMM(localM, 0, localM, 0, q, 0)
                }
                else -> {
                    val q = FloatArray(16); quatToMatrix(node.rx, node.ry, node.rz, node.rw, q)
                    Matrix.translateM(q, 0, node.tx, node.ty, node.tz)
                    System.arraycopy(q, 0, localM, 0, 16)
                }
            }
            Matrix.multiplyMM(nodeM, 0, base, 0, localM, 0)
            if (depthOnly) {
                GLES30.glUniformMatrix4fv(u(uDepth, "uModel"), 1, false, nodeM, 0)
                for (prim in prims) {
                    GLES30.glBindVertexArray(prim.vao)
                    GLES30.glDrawElements(GLES30.GL_TRIANGLES, prim.indexCount, prim.indexType, 0)
                }
                continue
            }
            if (ghost) GLES30.glDepthMask(false)
            GLES30.glUniformMatrix4fv(u(uPbr, "uModel"), 1, false, nodeM, 0)
            GLES30.glUniform1f(u(uPbr, "uAlpha"), if (ghost) 0.34f else 1f)
            for (prim in prims) {
                val mat = model.materials.getOrNull(prim.material) ?: continue
                var br = mat.baseColor[0]; var bg = mat.baseColor[1]; var bb = mat.baseColor[2]
                var er = mat.emissive[0] * 0.35f; var eg = mat.emissive[1] * 0.35f; var eb = mat.emissive[2] * 0.35f
                var rough = mat.roughness
                var metal = mat.metallic
                var texMode = 0
                var texId = 0
                var cc = 0f
                var ccRough = 0.045f
                when (mat.name) {
                    "livery" -> {
                        if (livery != 0) { texMode = 2; texId = livery }
                        br = 1f; bg = 1f; bb = 1f
                        metal = 0.38f; rough = 0.24f
                        cc = 1.0f; ccRough = 0.045f
                    }
                    "carbon_fibre" -> { cc = 1.0f; ccRough = 0.045f }
                    "helmet_shell" -> {
                        val tc = GameController.TEAM_COLORS[team % 10]
                        br = ((tc shr 16) and 0xFF) / 255f * 0.6f + 0.3f
                        bg = ((tc shr 8) and 0xFF) / 255f * 0.6f + 0.3f
                        bb = (tc and 0xFF) / 255f * 0.6f + 0.3f
                        cc = 1.0f; ccRough = 0.045f
                    }
                    "helmet_visor" -> { cc = 1.0f; ccRough = 0.045f }
                    "drs_flap" -> { cc = 1.0f; ccRough = 0.045f }
                    "wheel_rim" -> { cc = 0.60f; ccRough = 0.08f }
                    "suspension_metal" -> { cc = 0.35f; ccRough = 0.09f }
                    "rain_light" -> {
                        val lit = wet > 0.08f || brake > 0.35f || nightAmount > 0.5f || isPlayer && interp(Snap.WEATHER_RAIN) > 0.05f
                        if (lit) { er = 3.4f; eg = 0.12f; eb = 0.08f } else { er = 0.18f; eg = 0.01f; eb = 0.01f }
                        cc = 0.50f; ccRough = 0.05f
                    }
                    "tyre_compound" -> {
                        val c = compoundColors[compound.coerceIn(0, 4)]
                        br = 0.045f + c[0] * 0.28f
                        bg = 0.045f + c[1] * 0.28f
                        bb = 0.045f + c[2] * 0.28f
                        rough = 0.86f; metal = 0.0f
                    }
                    "tyre" -> { /* safety car tyre */ }
                }
                if (mat.name == "livery" && texMode == 2) {
                    GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
                }
                GLES30.glUniform1i(u(uPbr, "uTexMode"), texMode)
                GLES30.glUniform1f(u(uPbr, "uClearcoat"), cc)
                GLES30.glUniform1f(u(uPbr, "uClearcoatRough"), ccRough)
                GLES30.glUniform3f(u(uPbr, "uBaseColor"), br, bg, bb)
                GLES30.glUniform3f(u(uPbr, "uEmissive"), er, eg, eb)
                GLES30.glUniform1f(u(uPbr, "uMetallic"), metal)
                GLES30.glUniform1f(u(uPbr, "uRoughness"), rough)
                GLES30.glUniform1f(u(uPbr, "uWetness"), wet * 0.55f)
                GLES30.glBindVertexArray(prim.vao)
                GLES30.glDrawElements(GLES30.GL_TRIANGLES, prim.indexCount, prim.indexType, 0)
            }
            if (ghost) GLES30.glDepthMask(true)
        }
    }

    private fun drawSafetyModel(model: GlModel, base: FloatArray) {
        val spinDeg = Math.toDegrees((wheelSpin[0] * 0.85f % (2f * PI_F * 100f)).toDouble()).toFloat()
        val pulse = 0.65f + 0.35f * sin(timeSec * 9f)
        GLES30.glUniform1f(u(uPbr, "uCarMode"), 1f)
        GLES30.glUniform1f(u(uPbr, "uRoadSurface"), 0f)
        GLES30.glUniform3f(u(uPbr, "uCarOrigin"), base[12], base[13], base[14])
        GLES30.glUniform3f(u(uPbr, "uCarRight"), base[0], base[1], base[2])
        GLES30.glUniform3f(u(uPbr, "uCarFwd"), base[8], base[9], base[10])
        GLES30.glUniform1f(u(uPbr, "uCarWheelX"), 0.84f)
        GLES30.glUniform1f(u(uPbr, "uCarWheelZ"), 1.42f)
        for (node in model.nodes) {
            if (node.mesh < 0 || node.mesh >= model.meshes.size) continue
            val prims = model.meshes[node.mesh]
            if (prims.isEmpty()) continue
            Matrix.setIdentityM(localM, 0)
            if (node.role == "wheel") {
                Matrix.translateM(localM, 0, node.tx, node.ty, node.tz)
                Matrix.rotateM(localM, 0, spinDeg, 1f, 0f, 0f)
            } else {
                Matrix.translateM(localM, 0, node.tx, node.ty, node.tz)
            }
            Matrix.multiplyMM(nodeM, 0, base, 0, localM, 0)
            GLES30.glUniformMatrix4fv(u(uPbr, "uModel"), 1, false, nodeM, 0)
            GLES30.glUniform1f(u(uPbr, "uAlpha"), 1f)
            GLES30.glUniform1i(u(uPbr, "uTexMode"), 0)
            for (prim in prims) {
                val mat = model.materials.getOrNull(prim.material) ?: continue
                var er = mat.emissive[0]; var eg = mat.emissive[1]; var eb = mat.emissive[2]
                var cc = 0f; var ccRough = 0.045f
                when (mat.name) {
                    "amber_lightbar" -> { er = 3.0f * pulse; eg = 1.55f * pulse; eb = 0.08f; cc = 0.5f; ccRough = 0.06f }
                    "headlight" -> { er = if (nightAmount > 0.4f) 3.2f else 0.6f; eg = if (nightAmount > 0.4f) 3.0f else 0.6f; eb = if (nightAmount > 0.4f) 2.7f else 0.65f; cc = 0.5f; ccRough = 0.05f }
                    "taillight" -> { er = 2.6f; eg = 0.10f; eb = 0.08f; cc = 0.5f; ccRough = 0.05f }
                    "safety_white", "safety_carbon" -> { cc = 1.0f; ccRough = 0.045f }
                    "glass" -> { cc = 1.0f; ccRough = 0.035f }
                    "rim" -> { cc = 0.6f; ccRough = 0.08f }
                    "metal" -> { cc = 0.35f; ccRough = 0.09f }
                }
                GLES30.glUniform1f(u(uPbr, "uClearcoat"), cc)
                GLES30.glUniform1f(u(uPbr, "uClearcoatRough"), ccRough)
                GLES30.glUniform3f(u(uPbr, "uBaseColor"), mat.baseColor[0], mat.baseColor[1], mat.baseColor[2])
                GLES30.glUniform3f(u(uPbr, "uEmissive"), er, eg, eb)
                GLES30.glUniform1f(u(uPbr, "uMetallic"), mat.metallic)
                GLES30.glUniform1f(u(uPbr, "uRoughness"), mat.roughness)
                GLES30.glUniform1f(u(uPbr, "uWetness"), interp(Snap.TRACK_WETNESS) * 0.5f)
                GLES30.glBindVertexArray(prim.vao)
                GLES30.glDrawElements(GLES30.GL_TRIANGLES, prim.indexCount, prim.indexType, 0)
            }
        }
    }

    private fun drawSafetyModelDepth(model: GlModel, base: FloatArray) {
        for (node in model.nodes) {
            if (node.mesh < 0 || node.mesh >= model.meshes.size) continue
            val prims = model.meshes[node.mesh]
            Matrix.setIdentityM(localM, 0)
            Matrix.translateM(localM, 0, node.tx, node.ty, node.tz)
            Matrix.multiplyMM(nodeM, 0, base, 0, localM, 0)
            GLES30.glUniformMatrix4fv(u(uDepth, "uModel"), 1, false, nodeM, 0)
            for (prim in prims) {
                GLES30.glBindVertexArray(prim.vao)
                GLES30.glDrawElements(GLES30.GL_TRIANGLES, prim.indexCount, prim.indexType, 0)
            }
        }
    }

    // Extra scratch matrices kept as fields to avoid per-node allocation in draw calls.
    private val localM = FloatArray(16)
    private val nodeM = FloatArray(16)

    // ------------------------------------------------------------------
    // Camera
    // ------------------------------------------------------------------
    private var currentFov = 62f

    private fun updateCamera(dt: Float) {
        val car = carWorld[0]
        val fwd = carFwd[0]
        val speed = interp(Snap.SPEED_KMH)
        val showroom = controller.screen != UiScreen.RACE
        var fov = 62f
        if (showroom) {
            val ang = timeSec * 0.32f + 0.8f
            val radius = 7.6f
            val desiredX = car[0] + cos(ang) * radius
            val desiredZ = car[2] + sin(ang) * radius
            val desiredY = car[1] + 2.35f + 0.35f * sin(timeSec * 0.5f)
            if (!camInit) {
                camPos[0] = desiredX; camPos[1] = desiredY; camPos[2] = desiredZ
                camTarget[0] = car[0]; camTarget[1] = car[1] + 0.55f; camTarget[2] = car[2]
                camInit = true
            } else {
                val k = 1f - exp(-dt * 3.5f)
                camPos[0] += (desiredX - camPos[0]) * k
                camPos[1] += (desiredY - camPos[1]) * k
                camPos[2] += (desiredZ - camPos[2]) * k
                camTarget[0] = car[0]; camTarget[1] = car[1] + 0.55f; camTarget[2] = car[2]
            }
            camUp[0] = 0f; camUp[1] = 1f; camUp[2] = 0f
            fov = 44f
        } else when (cameraMode) {
            0 -> { // Horizon-locked chase camera
                val back = 8.3f + speed * 0.0035f
                val height = 3.15f + speed * 0.0012f
                val dx = car[0] - fwd[0] * back
                val dy = car[1] + height
                val dz = car[2] - fwd[2] * back
                fov = (60f + speed * 0.085f).coerceIn(60f, 72f)
                if (!camInit) {
                    camPos[0] = dx; camPos[1] = dy; camPos[2] = dz
                    camTarget[0] = car[0] + fwd[0] * 6f
                    camTarget[1] = car[1] + 0.95f
                    camTarget[2] = car[2] + fwd[2] * 6f
                    camInit = true
                } else {
                    val kp = 1f - exp(-dt * 7.5f)
                    val kt = 1f - exp(-dt * 11f)
                    camPos[0] += (dx - camPos[0]) * kp
                    camPos[1] += (dy - camPos[1]) * kp
                    camPos[2] += (dz - camPos[2]) * kp
                    val tx = car[0] + fwd[0] * 6f
                    val ty = car[1] + 0.95f
                    val tz = car[2] + fwd[2] * 6f
                    camTarget[0] += (tx - camTarget[0]) * kt
                    camTarget[1] += (ty - camTarget[1]) * kt
                    camTarget[2] += (tz - camTarget[2]) * kt
                }
                camUp[0] = 0f; camUp[1] = 1f; camUp[2] = 0f
            }
            1 -> { // Onboard T-cam above halo
                val px = car[0] + fwd[0] * -0.15f
                val py = car[1] + 1.42f
                val pz = car[2] + fwd[2] * -0.15f
                val tx = px + fwd[0] * 16f
                val ty = py - 0.42f
                val tz = pz + fwd[2] * 16f
                if (!camInit) { camPos[0] = px; camPos[1] = py; camPos[2] = pz; camInit = true }
                val k = 1f - exp(-dt * 32f)
                camPos[0] += (px - camPos[0]) * k
                camPos[1] += (py - camPos[1]) * k
                camPos[2] += (pz - camPos[2]) * k
                camTarget[0] = tx; camTarget[1] = ty; camTarget[2] = tz
                camUp[0] = 0f; camUp[1] = 1f; camUp[2] = 0f
                fov = 76f
            }
            2 -> { // Helmet camera
                val px = car[0] + fwd[0] * 0.05f
                val py = car[1] + 1.03f
                val pz = car[2] + fwd[2] * 0.05f
                val tx = px + fwd[0] * 15f
                val ty = py - 0.16f
                val tz = pz + fwd[2] * 15f
                if (!camInit) { camPos[0] = px; camPos[1] = py; camPos[2] = pz; camInit = true }
                val k = 1f - exp(-dt * 40f)
                camPos[0] += (px - camPos[0]) * k
                camPos[1] += (py - camPos[1]) * k
                camPos[2] += (pz - camPos[2]) * k
                camTarget[0] = tx; camTarget[1] = ty; camTarget[2] = tz
                camUp[0] = 0f; camUp[1] = 1f; camUp[2] = 0f
                fov = 82f
            }
            3 -> { // Trackside / TV camera
                val track = controller.track
                var dx = car[0] - trackCamPos[0]
                var dz = car[2] - trackCamPos[2]
                var dist = sqrt(dx * dx + dz * dz)
                if (!trackCamValid || dist > 105f) {
                    // Find nearest track sample to player and pick a point ahead beside the barrier.
                    var bi = 0
                    var bd = 1e18f
                    val step = max(1, track.n / 160)
                    var i = 0
                    while (i < track.n) {
                        val ex = track.px[i] - car[0]
                        val ey = track.py[i] + car[2]
                        val d = ex * ex + ey * ey
                        if (d < bd) { bd = d; bi = i }
                        i += step
                    }
                    val s = ((bi.toFloat() / track.n) + 0.014f) % 1f * track.totalLen
                    val side = if ((bi / max(1, step)) % 2 == 0) 1f else -1f
                    val lat = side * (track.halfWidth + track.kerbWidth + 9f + track.runoffWidth * 0.35f)
                    track.worldAt(s, lat, 0f, worldTmp)
                    trackCamPos[0] = worldTmp[0]
                    trackCamPos[1] = worldTmp[7] + 4.6f
                    trackCamPos[2] = worldTmp[2]
                    trackCamValid = true
                    dx = car[0] - trackCamPos[0]
                    dz = car[2] - trackCamPos[2]
                    dist = sqrt(dx * dx + dz * dz)
                }
                camPos[0] = trackCamPos[0]; camPos[1] = trackCamPos[1]; camPos[2] = trackCamPos[2]
                camTarget[0] = car[0]; camTarget[1] = car[1] + 0.55f; camTarget[2] = car[2]
                camUp[0] = 0f; camUp[1] = 1f; camUp[2] = 0f
                fov = (22f + dist * 0.55f).coerceIn(26f, 52f)
            }
            else -> { // Cinematic replay orbit
                val heading = carHeading[0]
                val ang = heading + 2.35f + 0.35f * sin(timeSec * 0.33f)
                val radius = 6.4f + 0.8f * sin(timeSec * 0.21f)
                camPos[0] = car[0] - cos(ang) * radius
                camPos[1] = car[1] + 1.75f + 0.35f * sin(timeSec * 0.27f)
                camPos[2] = car[2] + sin(ang) * radius
                camTarget[0] = car[0] + fwd[0] * 0.8f
                camTarget[1] = car[1] + 0.65f
                camTarget[2] = car[2] + fwd[2] * 0.8f
                camUp[0] = 0f; camUp[1] = 1f; camUp[2] = 0f
                fov = 48f
            }
        }
        // Surface vibration / kerb shake for onboard cameras.
        val vibrating = interp(Snap.VIBRATION) > 0.5f || interp(Snap.SURFACE).toInt() == 1
        if (!showroom && vibrating && cameraMode in 0..2 && controller.playing) {
            val amp = if (cameraMode == 0) 0.018f else 0.012f
            camPos[1] += sin(timeSec * 71f) * amp
            camPos[0] += sin(timeSec * 53f) * amp * 0.6f
            camTarget[1] += sin(timeSec * 67f) * amp
        }
        currentFov += (fov - currentFov) * min(1f, dt * 6f)
        val aspect = viewW.toFloat() / viewH.toFloat().coerceAtLeast(1f)
        Matrix.perspectiveM(projMatrix, 0, currentFov.coerceIn(25f, 95f), aspect, 0.12f, 950f)
        Matrix.setLookAtM(viewMatrix, 0, camPos[0], camPos[1], camPos[2],
            camTarget[0], camTarget[1], camTarget[2], camUp[0], camUp[1], camUp[2])
        Matrix.multiplyMM(viewProj, 0, projMatrix, 0, viewMatrix, 0)
        Matrix.invertM(invViewProj, 0, viewProj, 0)
    }

    // ------------------------------------------------------------------
    // 2048x2048 texel-snapped PCF shadow pass
    // ------------------------------------------------------------------
    private fun renderShadowMap() {
        val focus = carWorld[0]
        val eyeX = focus[0] + sunDir[0] * 70f
        val eyeY = focus[1] + sunDir[1] * 70f + 1f
        val eyeZ = focus[2] + sunDir[2] * 70f
        Matrix.orthoM(tmpA, 0, -45f, 45f, -45f, 45f, 1f, 160f)
        val upY = if (abs(sunDir[1]) > 0.95f) 0f else 1f
        Matrix.setLookAtM(tmpB, 0, eyeX, eyeY, eyeZ, focus[0], focus[1] + 0.6f, focus[2],
            0f, upY, if (upY == 0f) 1f else 0f)
        Matrix.multiplyMM(lightSpace, 0, tmpA, 0, tmpB, 0)
        // Snap shadow origin to texel grid in light space to reduce shimmering.
        val texel = 90f / SHADOW_SIZE
        val lx = lightSpace[12] / lightSpace[15]
        val ly = lightSpace[13] / lightSpace[15]
        val sx = floor(lx / texel) * texel - lx
        val sy = floor(ly / texel) * texel - ly
        Matrix.translateM(lightSpace, 0, sx, sy, 0f)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, shadowFbo)
        GLES30.glViewport(0, 0, SHADOW_SIZE, SHADOW_SIZE)
        GLES30.glDepthMask(true)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glClear(GLES30.GL_DEPTH_BUFFER_BIT)
        GLES30.glUseProgram(depthProg)
        GLES30.glUniformMatrix4fv(u(uDepth, "uLightSpace"), 1, false, lightSpace, 0)
        drawProps(true)
        drawCars(true)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, viewW, viewH)
        GLES30.glEnable(GLES30.GL_BLEND)
    }

    // ------------------------------------------------------------------
    // Particles, rain, spray, sparks, gravel and skid marks
    // ------------------------------------------------------------------
    private val skidLastL = FloatArray(3)
    private val skidLastR = FloatArray(3)
    private val skidLastLValid = BooleanArray(1)
    private val skidLastRValid = BooleanArray(1)
    private var skidQuads = 0

    private fun spawnParticle(x: Float, y: Float, z: Float, vx: Float, vy: Float, vz: Float,
                              life: Float, r: Float, g: Float, b: Float, a: Float, gravity: Float) {
        if (particles.size >= 400) return
        particles.add(Particle(x, y, z, vx, vy, vz, life, life, r, g, b, a, 1f, gravity))
    }

    private fun updateEffects(dt: Float) {
        val wet = interp(Snap.TRACK_WETNESS).coerceIn(0f, 1f)
        val rain = interp(Snap.WEATHER_RAIN).coerceIn(0f, 1f)
        val totalCars = interp(Snap.TOTAL_CARS).toInt().coerceIn(1, 20)
        val surface = interp(Snap.SURFACE).toInt()
        val lock = interp(Snap.WHEEL_LOCK)
        val brake = interp(Snap.BRAKE)
        val damage = interp(Snap.WING_LEFT) + interp(Snap.WING_RIGHT) + interp(Snap.FLOOR_DAMAGE)

        if (controller.playing) {
            for (i in 0 until totalCars) {
                if (i > 0 && interpCar(i, Snap.CAR_ACTIVE) < 0.5f) continue
                val sp = carSpeed[i]
                if ((wet > 0.06f || rain > 0.12f) && sp > 8f) {
                    val rate = (sp / 42f) * (0.25f + wet * 0.75f) * 2.6f
                    var n = rate * dt * 60f
                    while (n > 0f) {
                        if (rng.nextFloat() < n) {
                            val side = if (rng.nextBoolean()) 1f else -1f
                            val bx = carWorld[i][0] - carFwd[i][0] * 1.75f + carRight[i][0] * 0.78f * side
                            val bz = carWorld[i][2] - carFwd[i][2] * 1.75f + carRight[i][2] * 0.78f * side
                            val by = carWorld[i][1] + 0.14f
                            spawnParticle(bx, by, bz,
                                -carFwd[i][0] * sp * 0.16f + (rng.nextFloat() - 0.5f) * 0.8f,
                                1.1f + rng.nextFloat() * 1.9f,
                                -carFwd[i][2] * sp * 0.16f + (rng.nextFloat() - 0.5f) * 0.8f,
                                0.45f + rng.nextFloat() * 0.35f,
                                0.72f, 0.78f, 0.84f, 0.22f + 0.16f * wet, 1.4f)
                        }
                        n -= 1f
                    }
                }
            }
            // Player gravel dust on runoff.
            val speed = interp(Snap.SPEED_KMH)
            if (surface == 2 && speed > 10f) {
                var n = dt * 70f
                while (n > 0f) {
                    if (rng.nextFloat() < n) {
                        val side = if (rng.nextBoolean()) 1f else -1f
                        val bx = carWorld[0][0] - carFwd[0][0] * 1.5f + carRight[0][0] * 0.8f * side
                        val bz = carWorld[0][2] - carFwd[0][2] * 1.5f + carRight[0][2] * 0.8f * side
                        spawnParticle(bx, carWorld[0][1] + 0.12f, bz,
                            -carFwd[0][0] * speed * 0.08f + (rng.nextFloat() - 0.5f) * 1.5f,
                            0.5f + rng.nextFloat() * 1.1f,
                            -carFwd[0][2] * speed * 0.08f + (rng.nextFloat() - 0.5f) * 1.5f,
                            0.7f + rng.nextFloat() * 0.4f,
                            0.55f, 0.47f, 0.35f, 0.42f, 0.5f)
                    }
                    n -= 1f
                }
            }
            // Lockup sparks at front wheels.
            if ((lock > 0.35f || (brake > 0.8f && speed > 120f) || (damage > 0.9f && speed > 60f)) && surface != 2) {
                var n = dt * 95f
                while (n > 0f) {
                    if (rng.nextFloat() < n) {
                        val side = if (rng.nextBoolean()) 1f else -1f
                        val bx = carWorld[0][0] + carFwd[0][0] * 1.55f + carRight[0][0] * 0.8f * side
                        val bz = carWorld[0][2] + carFwd[0][2] * 1.55f + carRight[0][2] * 0.8f * side
                        spawnParticle(bx, carWorld[0][1] + 0.08f, bz,
                            -carFwd[0][0] * (2f + rng.nextFloat() * 4f) + (rng.nextFloat() - 0.5f) * 3.5f,
                            0.6f + rng.nextFloat() * 2.2f,
                            -carFwd[0][2] * (2f + rng.nextFloat() * 4f) + (rng.nextFloat() - 0.5f) * 3.5f,
                            0.20f + rng.nextFloat() * 0.22f,
                            1.0f, 0.62f + rng.nextFloat() * 0.25f, 0.16f, 0.95f, 7.5f)
                    }
                    n -= 1f
                }
            }
        }
        // Advance particles.
        var i = 0
        while (i < particles.size) {
            val p = particles[i]
            p.life -= dt
            if (p.life <= 0f) {
                val last = particles.size - 1
                particles[i] = particles[last]
                particles.removeAt(last)
                continue
            }
            p.vy -= p.gravity * dt
            p.x += p.vx * dt
            p.y += p.vy * dt
            p.z += p.vz * dt
            if (p.y < carWorld[0][1] - 2f) p.y = carWorld[0][1] - 2f
            i++
        }
        updateSkid(dt)
    }

    private fun updateSkid(dt: Float) {
        val speed = interp(Snap.SPEED_KMH)
        val lock = interp(Snap.WHEEL_LOCK)
        val brake = interp(Snap.BRAKE)
        val surface = interp(Snap.SURFACE).toInt()
        val skidding = controller.playing && speed > 8f && surface != 2 &&
            (lock > 0.30f || brake > 0.78f || (interp(Snap.TYRE_GRAINING) > 0.55f && brake > 0.5f))
        if (!skidding) {
            skidLastLValid[0] = false
            skidLastRValid[0] = false
            return
        }
        val fwd = carFwd[0]
        val right = carRight[0]
        val cx = carWorld[0][0] - fwd[0] * 1.58f
        val cz = carWorld[0][2] - fwd[2] * 1.58f
        val cy = carWorld[0][1] + 0.045f
        val lx = cx - right[0] * 0.78f; val lz = cz - right[2] * 0.78f
        val rx = cx + right[0] * 0.78f; val rz = cz + right[2] * 0.78f
        val state = controller.currSnap
        if (skidLastLValid[0]) {
            emitSkidQuad(skidLastL[0], skidLastL[1], skidLastL[2], lx, cy, lz, right[0], right[2])
        }
        if (skidLastRValid[0]) {
            emitSkidQuad(skidLastR[0], skidLastR[1], skidLastR[2], rx, cy, rz, right[0], right[2])
        }
        skidLastL[0] = lx; skidLastL[1] = cy; skidLastL[2] = lz; skidLastLValid[0] = true
        skidLastR[0] = rx; skidLastR[1] = cy; skidLastR[2] = rz; skidLastRValid[0] = true
    }

    private fun emitSkidQuad(x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float, rx: Float, rz: Float) {
        val batch = skidBatch ?: return
        val maxQuads = 900
        if (skidQuads >= maxQuads) {
            skidQuads = 0
            skidLastLValid[0] = false
            skidLastRValid[0] = false
        }
        val w = 0.115f
        val ax = x0 - rx * w; val az = z0 - rz * w
        val bx = x0 + rx * w; val bz = z0 + rz * w
        val cx = x1 - rx * w; val cz = z1 - rz * w
        val dx = x1 + rx * w; val dz = z1 + rz * w
        val d = batch.data
        var o = skidQuads * 6 * 7
        fun v(x: Float, y: Float, z: Float) {
            d[o++] = x; d[o++] = y; d[o++] = z
            d[o++] = 0.015f; d[o++] = 0.015f; d[o++] = 0.018f; d[o++] = 0.58f
        }
        v(ax, y0, az); v(bx, y0, bz); v(cx, y1, cz)
        v(bx, y0, bz); v(dx, y1, dz); v(cx, y1, cz)
        skidQuads++
    }

    private fun drawFxBatch(batch: FxBatch, floats: Int, mode: Int, round: Boolean) {
        if (floats <= 0) return
        GLES30.glUseProgram(fxProg)
        GLES30.glUniformMatrix4fv(u(uFx, "uViewProj"), 1, false, viewProj, 0)
        GLES30.glUniform1f(u(uFx, "uPointScale"), 24f * viewH / 1080f)
        GLES30.glUniform1i(u(uFx, "uRound"), if (round) 1 else 0)
        batch.upload(floats)
        GLES30.glBindVertexArray(batch.vao)
        GLES30.glDrawArrays(mode, 0, floats / 7)
        GLES30.glBindVertexArray(0)
    }

    private fun drawEffects() {
        GLES30.glDepthMask(false)
        // Skid marks (dark translucent strips on track).
        val skid = skidBatch
        if (skid != null && skidQuads > 0) {
            drawFxBatch(skid, skidQuads * 6 * 7, GLES30.GL_TRIANGLES, false)
        }
        // Particles: spray, gravel dust, sparks.
        val pts = pointBatch
        if (pts != null && particles.isNotEmpty()) {
            val d = pts.data
            var o = 0
            for (p in particles) {
                if (o + 7 > d.size) break
                val fade = (p.life / p.maxLife).coerceIn(0f, 1f)
                d[o++] = p.x; d[o++] = p.y; d[o++] = p.z
                d[o++] = p.r; d[o++] = p.g; d[o++] = p.b; d[o++] = p.a * (0.35f + 0.65f * fade)
            }
            GLES30.glUseProgram(fxProg)
            GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            drawFxBatch(pts, o, GLES30.GL_POINTS, true)
        }
        // Rain streaks
        val rain = interp(Snap.WEATHER_RAIN).coerceIn(0f, 1f)
        val lines = lineBatch
        if (rain > 0.02f && lines != null) {
            val dropCount = 700
            if (!rainInit) {
                for (i in 0 until dropCount) {
                    rainDrops[i * 4 + 0] = (rng.nextFloat() - 0.5f) * 44f
                    rainDrops[i * 4 + 1] = (rng.nextFloat() - 0.3f) * 22f
                    rainDrops[i * 4 + 2] = (rng.nextFloat() - 0.5f) * 44f
                    rainDrops[i * 4 + 3] = 20f + rng.nextFloat() * 12f
                }
                rainInit = true
            }
            val dt = min(0.05f, max(0.001f, controller.lastDt))
            val windX = 2.4f
            val windZ = -1.3f
            val d = lines.data
            var o = 0
            val alpha = 0.18f + 0.30f * rain
            for (i in 0 until dropCount) {
                var x = rainDrops[i * 4 + 0]
                var y = rainDrops[i * 4 + 1]
                var z = rainDrops[i * 4 + 2]
                val sp = rainDrops[i * 4 + 3]
                y -= sp * dt
                x += windX * dt
                z += windZ * dt
                if (y < -6f) y += 24f
                if (x > 22f) x -= 44f else if (x < -22f) x += 44f
                if (z > 22f) z -= 44f else if (z < -22f) z += 44f
                rainDrops[i * 4 + 0] = x
                rainDrops[i * 4 + 1] = y
                rainDrops[i * 4 + 2] = z
                val wx = camPos[0] + x
                val wy = camPos[1] + y - 2f
                val wz = camPos[2] + z
                val len = 0.34f + sp * 0.018f
                if (o + 14 > d.size) break
                d[o++] = wx; d[o++] = wy; d[o++] = wz
                d[o++] = 0.74f; d[o++] = 0.80f; d[o++] = 0.90f; d[o++] = alpha
                d[o++] = wx - windX * 0.018f; d[o++] = wy + len; d[o++] = wz - windZ * 0.018f
                d[o++] = 0.80f; d[o++] = 0.86f; d[o++] = 0.96f; d[o++] = alpha * 0.25f
            }
            GLES30.glUseProgram(fxProg)
            GLES30.glUniformMatrix4fv(u(uFx, "uViewProj"), 1, false, viewProj, 0)
            GLES30.glUniform1i(u(uFx, "uRound"), 0)
            lines.upload(o)
            GLES30.glBindVertexArray(lines.vao)
            GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            GLES30.glDrawArrays(GLES30.GL_LINES, 0, o / 7)
            GLES30.glBindVertexArray(0)
        }
        GLES30.glDepthMask(true)
    }

    // ------------------------------------------------------------------
    // Frame
    // ------------------------------------------------------------------
    private fun setUniform1f(name: String, v: Float) {
        val loc = u(uPbr, name)
        if (loc >= 0) GLES30.glUniform1f(loc, v)
    }

    // ------------------------------------------------------------------
    // Planar reflection, planar geometry clip and offscreen pipeline
    // ------------------------------------------------------------------
    private fun drawFullscreen(prog: Int) {
        GLES30.glUseProgram(prog)
        GLES30.glBindVertexArray(emptyVao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glBindVertexArray(0)
    }

    private fun renderReflectionPass() {
        if (reflTarget.fbo == 0 || reflTarget.tex == 0) return
        // Mirror matrix across horizontal road plane y = roadPlaneY.
        Matrix.setIdentityM(mirrorM, 0)
        mirrorM[5] = -1f
        mirrorM[13] = 2f * roadPlaneY
        Matrix.multiplyMM(reflViewProj, 0, viewProj, 0, mirrorM, 0)
        Matrix.invertM(invReflViewProj, 0, reflViewProj, 0)
        reflCamPos[0] = camPos[0]
        reflCamPos[1] = 2f * roadPlaneY - camPos[1]
        reflCamPos[2] = camPos[2]

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, reflTarget.fbo)
        GLES30.glViewport(0, 0, reflTarget.w, reflTarget.h)
        GLES30.glDepthMask(true)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)

        // Sky dome from the mirrored camera (reflected eye below the road).
        drawSky(invReflViewProj, reflCamPos)

        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        setPbrGlobals(pbrProg, reflViewProj, reflCamPos, reflectionPass = true, enableReflectionSample = false)
        // Asphalt/track is skipped in the mirror pass so it cannot self-occlude.
        drawProps(false)
        drawCars(false)
    }

    private fun runBlurPass(src: FboTarget, dst: FboTarget, dx: Float, dy: Float) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, dst.fbo)
        GLES30.glViewport(0, 0, dst.w, dst.h)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, src.tex)
        GLES30.glUseProgram(bloomBlurProg)
        GLES30.glUniform1i(u(uBlur, "uTex"), 0)
        GLES30.glUniform2f(u(uBlur, "uDir"), dx, dy)
        GLES30.glBindVertexArray(emptyVao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glBindVertexArray(0)
    }

    private fun renderBloom() {
        if (bloomA.fbo == 0 || bloomB.fbo == 0) return
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDepthMask(false)

        // Bright-extract into 0.5x pyramid level.
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, bloomA.fbo)
        GLES30.glViewport(0, 0, bloomA.w, bloomA.h)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sceneTarget.tex)
        GLES30.glUseProgram(bloomExtractProg)
        GLES30.glUniform1i(u(uExtract, "uSceneTex"), 0)
        GLES30.glUniform2f(u(uExtract, "uTexel"), 1f / sceneTarget.w, 1f / sceneTarget.h)
        GLES30.glUniform1f(u(uExtract, "uThreshold"), if (targetSupportsHdr) 1.0f else 0.72f)
        GLES30.glUniform1f(u(uExtract, "uKnee"), 0.45f)
        GLES30.glBindVertexArray(emptyVao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glBindVertexArray(0)
        // Separable Gaussian blur at 0.5x.
        runBlurPass(bloomA, bloomB, 1f / bloomA.w, 0f)
        runBlurPass(bloomB, bloomA, 0f, 1f / bloomB.h)

        if (bloomLevels > 1 && quarterA.fbo != 0 && quarterB.fbo != 0) {
            // Downsample 0.5x -> 0.25x.
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, quarterA.fbo)
            GLES30.glViewport(0, 0, quarterA.w, quarterA.h)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, bloomA.tex)
            GLES30.glUseProgram(bloomDownProg)
            GLES30.glUniform1i(u(uDown, "uTex"), 0)
            GLES30.glUniform2f(u(uDown, "uTexel"), 1f / bloomA.w, 1f / bloomA.h)
            GLES30.glBindVertexArray(emptyVao)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
            GLES30.glBindVertexArray(0)
            // Separable Gaussian blur at 0.25x.
            runBlurPass(quarterA, quarterB, 1f / quarterA.w, 0f)
            runBlurPass(quarterB, quarterA, 0f, 1f / quarterB.h)
        }
    }

    private fun renderComposite() {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, viewW, viewH)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDepthMask(false)

        val halfTex = if (bloomA.tex != 0) bloomA.tex else sceneTarget.tex
        val quarterValid = bloomLevels > 1 && quarterA.tex != 0
        val quarterTex = if (quarterValid) quarterA.tex else halfTex
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sceneTarget.tex)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, halfTex)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, quarterTex)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glUseProgram(compositeProg)
        GLES30.glUniform1i(u(uComposite, "uSceneTex"), 0)
        GLES30.glUniform1i(u(uComposite, "uBloomHalfTex"), 1)
        GLES30.glUniform1i(u(uComposite, "uBloomQuarterTex"), 2)
        GLES30.glUniform1f(u(uComposite, "uBloomStrength"), if (targetSupportsHdr) 0.55f else 0.30f)
        GLES30.glUniform1f(u(uComposite, "uQuarterStrength"), if (quarterValid) 0.80f else 0f)
        GLES30.glUniform1f(u(uComposite, "uExposure"), 1.0f)
        GLES30.glUniform1f(u(uComposite, "uVignette"), 0.16f)
        GLES30.glUniform1f(u(uComposite, "uDither"), 1.0f)
        GLES30.glBindVertexArray(emptyVao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glBindVertexArray(0)
        GLES30.glDepthMask(true)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    override fun onDrawFrame(gl: GL10?) {
        val now = System.nanoTime()
        var dt = if (lastNs == 0L) 1f / 60f else (now - lastNs) / 1_000_000_000f
        lastNs = now
        dt = dt.coerceIn(0.0005f, 0.05f)
        timeSec += dt
        controller.onFrame(dt)
        if (!glReady) return
        val track = controller.track
        if (track.n < 3 || viewW < 2 || viewH < 2) return

        syncSnapshot(dt)
        setupEnvironment()
        loadCircuitResources()
        loadEnvironmentMap()
        updateCamera(dt)
        updateEffects(dt)

        renderShadowMap()
        ensureRenderTargets()
        if (sceneTarget.fbo == 0 || sceneTarget.tex == 0) return

        // Horizontal road mirror plane at the player's local road elevation.
        roadPlaneY = carWorld[0][1] + 0.015f

        // 1) Half-resolution planar reflection pass (BALANCED: 0.35x).
        renderReflectionPass()

        // 2) Main scene into HDR offscreen target (linear, pre-tonemap).
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, sceneTarget.fbo)
        GLES30.glViewport(0, 0, sceneTarget.w, sceneTarget.h)
        GLES30.glDepthMask(true)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)

        drawSky()

        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        setPbrGlobals(pbrProg, viewProj, camPos, reflectionPass = false,
            enableReflectionSample = reflTarget.tex != 0)
        drawTrack()
        drawProps(false)
        drawCars(false)
        drawEffects()

        // 3) Bloom pyramid (0.5x -> 0.25x) and ACES composite to screen.
        renderBloom()
        renderComposite()

        GLES30.glBindVertexArray(0)
        GLES30.glUseProgram(0)
    }
}
