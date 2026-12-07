// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.render

import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * OpenGL ES 3.0 renderer for Chiaki video stream post-processing.
 * Receives decoded frames via [SurfaceTexture] backed by [GLES11Ext.GL_TEXTURE_EXTERNAL_OES]
 * and renders them through the ShadowBoost / CAS / RCAS / Debanding / Color / Zoom-to-Fill pipeline.
 */
class ChiakiGlRenderer(
    private val requestRender: () -> Unit,
    private val onSurfaceAvailable: (Surface) -> Unit,
    private val onSurfaceReleased: () -> Unit
) : GLSurfaceView.Renderer {

    companion object {
        private const val TAG = "ChiakiGlRenderer"

        // Fullscreen quad: X, Y, U, V
        private val QUAD_VERTICES = floatArrayOf(
            -1.0f, -1.0f, 0.0f, 0.0f,
             1.0f, -1.0f, 1.0f, 0.0f,
            -1.0f,  1.0f, 0.0f, 1.0f,
             1.0f,  1.0f, 1.0f, 1.0f
        )
    }

    private val configRef = AtomicReference(ShaderConfig())
    private val frameAvailable = AtomicBoolean(false)

    private val surfaceLock = Any()
    @Volatile
    private var released = false
    private var programId = 0
    private var oesTextureId = 0
    private var vaoId = 0
    private var vboId = 0
    private var surfaceTexture: SurfaceTexture? = null
    private var outputSurface: Surface? = null
    private var frameAvailableThread: HandlerThread? = null
    private var frameAvailableHandler: Handler? = null

    val presentationMetrics = GlPresentationMetrics()

    private var viewWidth = 1
    private var viewHeight = 1
    @Volatile
    private var videoWidth = 1920
    @Volatile
    private var videoHeight = 1080

    private val mvpMatrix = FloatArray(16)
    private val texMatrix = FloatArray(16)
    private val shadowCurveBuf = FloatArray(3)
    private var lastUploadedConfig: ShaderConfig? = null
    private var lastUploadedViewWidth = -1
    private var lastUploadedViewHeight = -1
    private var lastUploadedVideoWidth = -1
    private var lastUploadedVideoHeight = -1
    private var quadCoversViewport = false

    // Uniform locations
    private var uMvpMatrixLoc = -1
    private var uTexMatrixLoc = -1
    private var uTextureLoc = -1
    private var uTexelSizeLoc = -1
    private var uShadowCurveLoc = -1
    private var uSharpenModeLoc = -1
    private var uSharpenStrengthLoc = -1
    private var uDebandEnabledLoc = -1
    private var uDebandThresholdLoc = -1
    private var uDebandIterationsLoc = -1
    private var uColorAdjustActiveLoc = -1
    private var uBrightnessLoc = -1
    private var uContrastLoc = -1
    private var uSaturationLoc = -1
    private var uGammaLoc = -1
    private var uColorTempLoc = -1

    private val vertexBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(QUAD_VERTICES.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(QUAD_VERTICES)
            position(0)
        }

    fun updateConfig(config: ShaderConfig) {
        configRef.set(config)
        requestRender()
    }

    fun setVideoSize(width: Int, height: Int) {
        if (width > 0 && height > 0) {
            videoWidth = width
            videoHeight = height
            requestRender()
        }
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        released = false
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        programId = createProgram(
            ShaderPrograms.VERTEX_SHADER_ES300,
            ShaderPrograms.FRAGMENT_SHADER_ES300
        )
        if (programId == 0) {
            Log.e(TAG, "Failed to create OpenGL ES 3.0 shader program")
            return
        }

        uMvpMatrixLoc = GLES30.glGetUniformLocation(programId, "uMvpMatrix")
        uTexMatrixLoc = GLES30.glGetUniformLocation(programId, "uTexMatrix")
        uTextureLoc = GLES30.glGetUniformLocation(programId, "uTexture")
        uTexelSizeLoc = GLES30.glGetUniformLocation(programId, "uTexelSize")
        uShadowCurveLoc = GLES30.glGetUniformLocation(programId, "uShadowCurve")
        uSharpenModeLoc = GLES30.glGetUniformLocation(programId, "uSharpenMode")
        uSharpenStrengthLoc = GLES30.glGetUniformLocation(programId, "uSharpenStrength")
        uDebandEnabledLoc = GLES30.glGetUniformLocation(programId, "uDebandEnabled")
        uDebandThresholdLoc = GLES30.glGetUniformLocation(programId, "uDebandThreshold")
        uDebandIterationsLoc = GLES30.glGetUniformLocation(programId, "uDebandIterations")
        uColorAdjustActiveLoc = GLES30.glGetUniformLocation(programId, "uColorAdjustActive")
        uBrightnessLoc = GLES30.glGetUniformLocation(programId, "uBrightness")
        uContrastLoc = GLES30.glGetUniformLocation(programId, "uContrast")
        uSaturationLoc = GLES30.glGetUniformLocation(programId, "uSaturation")
        uGammaLoc = GLES30.glGetUniformLocation(programId, "uGamma")
        uColorTempLoc = GLES30.glGetUniformLocation(programId, "uColorTemp")

        // Create static VAO + VBO once to avoid per-frame client-side vertex array overhead
        val vaos = IntArray(1)
        val vbos = IntArray(1)
        GLES30.glGenVertexArrays(1, vaos, 0)
        GLES30.glGenBuffers(1, vbos, 0)
        vaoId = vaos[0]
        vboId = vbos[0]
        GLES30.glBindVertexArray(vaoId)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboId)
        vertexBuffer.position(0)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, QUAD_VERTICES.size * 4, vertexBuffer, GLES30.GL_STATIC_DRAW)
        val stride = 4 * 4
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, stride, 2 * 4)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindVertexArray(0)

        lastUploadedConfig = null
        lastUploadedViewWidth = -1
        lastUploadedViewHeight = -1
        lastUploadedVideoWidth = -1
        lastUploadedVideoHeight = -1
        presentationMetrics.reset()

        val textures = IntArray(1)
        GLES30.glGenTextures(1, textures, 0)
        oesTextureId = textures[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES30.GL_TEXTURE_MIN_FILTER,
            GLES30.GL_LINEAR
        )
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES30.GL_TEXTURE_MAG_FILTER,
            GLES30.GL_LINEAR
        )
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES30.GL_TEXTURE_WRAP_S,
            GLES30.GL_CLAMP_TO_EDGE
        )
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES30.GL_TEXTURE_WRAP_T,
            GLES30.GL_CLAMP_TO_EDGE
        )

        Matrix.setIdentityM(texMatrix, 0)

        val surface = synchronized(surfaceLock) {
            releaseSurfaceResourcesLocked()
            val bgThread = HandlerThread("chiaki-gl-frame", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
            val bgHandler = Handler(bgThread.looper)
            frameAvailableThread = bgThread
            frameAvailableHandler = bgHandler

            val st = SurfaceTexture(oesTextureId).apply {
                setDefaultBufferSize(videoWidth, videoHeight)
                setOnFrameAvailableListener({
                    presentationMetrics.onFrameReady()
                    frameAvailable.set(true)
                    requestRender()
                }, bgHandler)
            }
            surfaceTexture = st
            Surface(st).also { outputSurface = it }
        }
        onSurfaceAvailable(surface)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewWidth = width.coerceAtLeast(1)
        viewHeight = height.coerceAtLeast(1)
        GLES30.glViewport(0, 0, viewWidth, viewHeight)
    }

    override fun onDrawFrame(gl: GL10?) {
        if (released) return
        var consumedNewFrame = false
        synchronized(surfaceLock) {
            val st = surfaceTexture
            if (released || st == null) return
            if (frameAvailable.compareAndSet(true, false)) {
                try {
                    st.updateTexImage()
                    st.getTransformMatrix(texMatrix)
                    presentationMetrics.onFrameConsumed()
                    consumedNewFrame = true
                } catch (e: Exception) {
                    Log.w(TAG, "updateTexImage failed: ${e.message}")
                    return
                }
            }
        }

        if (programId == 0) return
        val submitStartNs = if (consumedNewFrame) System.nanoTime() else 0L
        val cfg = configRef.get()
        val vw = videoWidth.coerceAtLeast(1)
        val vh = videoHeight.coerceAtLeast(1)
        val dimsChanged = viewWidth != lastUploadedViewWidth ||
            viewHeight != lastUploadedViewHeight ||
            vw != lastUploadedVideoWidth ||
            vh != lastUploadedVideoHeight
        val cfgChanged = cfg != lastUploadedConfig

        if (dimsChanged || cfgChanged) {
            computeMvpMatrix(cfg)
        }
        if (!quadCoversViewport) {
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        }

        GLES30.glUseProgram(programId)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES30.glUniformMatrix4fv(uTexMatrixLoc, 1, false, texMatrix, 0)

        if (lastUploadedConfig == null) {
            GLES30.glUniform1i(uTextureLoc, 0)
        }

        if (dimsChanged || cfgChanged) {
            GLES30.glUniformMatrix4fv(uMvpMatrixLoc, 1, false, mvpMatrix, 0)
        }

        if (dimsChanged || lastUploadedConfig == null) {
            GLES30.glUniform2f(uTexelSizeLoc, 1.0f / vw, 1.0f / vh)
            lastUploadedViewWidth = viewWidth
            lastUploadedViewHeight = viewHeight
            lastUploadedVideoWidth = vw
            lastUploadedVideoHeight = vh
        }

        if (cfgChanged) {
            cfg.computeShadowCurveInto(shadowCurveBuf)
            GLES30.glUniform3f(uShadowCurveLoc, shadowCurveBuf[0], shadowCurveBuf[1], shadowCurveBuf[2])

            val sharpenModeInt = when (cfg.sharpeningMode) {
                SharpeningMode.OFF -> 0
                SharpeningMode.CAS -> 1
                SharpeningMode.RCAS -> 2
                SharpeningMode.FSR -> 3
            }
            GLES30.glUniform1i(uSharpenModeLoc, sharpenModeInt)
            GLES30.glUniform1f(uSharpenStrengthLoc, cfg.sharpeningStrength.coerceIn(0f, 1f))

            GLES30.glUniform1i(uDebandEnabledLoc, if (cfg.debandingEnabled) 1 else 0)
            GLES30.glUniform1f(uDebandThresholdLoc, cfg.debandingThreshold.coerceIn(0f, 1f))
            GLES30.glUniform1i(uDebandIterationsLoc, cfg.debandingIterations.coerceIn(1, 4))

            val colorActive = cfg.hasActiveColorAdjust()
            GLES30.glUniform1i(uColorAdjustActiveLoc, if (colorActive) 1 else 0)
            GLES30.glUniform1f(uBrightnessLoc, cfg.brightness.coerceIn(-0.5f, 0.5f))
            GLES30.glUniform1f(uContrastLoc, cfg.contrast.coerceIn(0.5f, 2.0f))
            GLES30.glUniform1f(uSaturationLoc, cfg.saturation.coerceIn(0.0f, 2.0f))
            GLES30.glUniform1f(uGammaLoc, cfg.gamma.coerceIn(0.5f, 2.5f))
            GLES30.glUniform1f(uColorTempLoc, cfg.colorTemperature.coerceIn(-1.0f, 1.0f))
            lastUploadedConfig = cfg
        }

        GLES30.glBindVertexArray(vaoId)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glBindVertexArray(0)

        if (consumedNewFrame) {
            val submitUs = ((System.nanoTime() - submitStartNs) / 1000L).coerceAtLeast(0L)
            presentationMetrics.onFramePresented(submitUs)
        }
    }

    private fun releaseSurfaceResourcesLocked() {
        surfaceTexture?.setOnFrameAvailableListener(null)
        frameAvailableHandler?.removeCallbacksAndMessages(null)
        frameAvailableHandler = null
        frameAvailableThread?.quitSafely()
        frameAvailableThread = null
        outputSurface?.release()
        outputSurface = null
        surfaceTexture?.release()
        surfaceTexture = null
    }

    fun releaseGlObjects() {
        if (vaoId != 0) {
            GLES30.glDeleteVertexArrays(1, intArrayOf(vaoId), 0)
            vaoId = 0
        }
        if (vboId != 0) {
            GLES30.glDeleteBuffers(1, intArrayOf(vboId), 0)
            vboId = 0
        }
        if (programId != 0) {
            GLES30.glDeleteProgram(programId)
            programId = 0
        }
        if (oesTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(oesTextureId), 0)
            oesTextureId = 0
        }
    }

    fun release() {
        released = true
        onSurfaceReleased()
        synchronized(surfaceLock) {
            releaseSurfaceResourcesLocked()
        }
    }

    private fun computeMvpMatrix(cfg: ShaderConfig) {
        Matrix.setIdentityM(mvpMatrix, 0)
        val viewAspect = viewWidth.toFloat() / viewHeight.toFloat()
        val videoAspect = videoWidth.toFloat() / videoHeight.toFloat()
        var scaleX = 1.0f
        var scaleY = 1.0f

        when (cfg.scaleMode) {
            ScaleMode.FIT -> {
                if (viewAspect > videoAspect) {
                    scaleX = videoAspect / viewAspect
                } else {
                    scaleY = viewAspect / videoAspect
                }
            }
            ScaleMode.ZOOM_TO_FILL -> {
                if (viewAspect > videoAspect) {
                    scaleY = viewAspect / videoAspect
                } else {
                    scaleX = videoAspect / viewAspect
                }
            }
            ScaleMode.STRETCH -> {
                scaleX = 1.0f
                scaleY = 1.0f
            }
        }

        val zoom = cfg.customZoom.coerceIn(0.5f, 2.5f)
        val finalScaleX = scaleX * zoom
        val finalScaleY = scaleY * zoom
        quadCoversViewport = kotlin.math.abs(finalScaleX) >= 0.999f && kotlin.math.abs(finalScaleY) >= 0.999f
        Matrix.scaleM(mvpMatrix, 0, finalScaleX, finalScaleY, 1.0f)
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            Log.e(TAG, "Shader compile error: ${GLES30.glGetShaderInfoLog(shader)}")
            GLES30.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    private fun createProgram(vertexSrc: String, fragmentSrc: String): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vertexSrc)
        if (vs == 0) return 0
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fragmentSrc)
        if (fs == 0) {
            GLES30.glDeleteShader(vs)
            return 0
        }
        val program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, vs)
        GLES30.glAttachShader(program, fs)
        GLES30.glLinkProgram(program)
        val status = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, status, 0)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        if (status[0] == 0) {
            Log.e(TAG, "Program link error: ${GLES30.glGetProgramInfoLog(program)}")
            GLES30.glDeleteProgram(program)
            return 0
        }
        return program
    }
}
