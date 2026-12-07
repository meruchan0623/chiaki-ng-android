// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.render

import android.content.Context
import android.hardware.display.DisplayManager
import android.opengl.EGL14
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.Display
import android.view.Gravity
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.FrameLayout
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay
import javax.microedition.khronos.egl.EGLSurface
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Dual-mode video surface host:
 * 1. Zero-copy [SurfaceView] directly connected to MediaCodec for FIT / ZOOM_TO_FILL / STRETCH
 *    whenever no GL post-processing shader is active (preserves HWC overlay & 10-bit HDR).
 * 2. OpenGL ES 3.0 [GLSurfaceView] + [ChiakiGlRenderer] when ShadowBoost, CAS/RCAS, Debanding,
 *    Color Adjustments, custom zoom, or forceGlPipeline are active.
 */
class VideoSurfaceHost @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    companion object {
        private const val EGL_GL_COLORSPACE_KHR = 0x309D
        private const val EGL_GL_COLORSPACE_BT2020_PQ_EXT = 0x3340
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var currentConfig: ShaderConfig = ShaderConfig()
    private var usingGlPipeline: Boolean = false

    private var surfaceView: SurfaceView? = null
    private var glSurfaceView: GLSurfaceView? = null
    private var glRenderer: ChiakiGlRenderer? = null

    private var videoWidth = 1920
    private var videoHeight = 1080
    private var targetFps = 60

    val isZeroCopyActive: Boolean get() = !usingGlPipeline
    var activeSurface: Surface? = null
        private set
    private var displaySurface: Surface? = null
    var initialTargetRefreshHz: Float? = null

    var onSurfaceReady: ((Surface) -> Unit)? = null
    var onSurfaceDestroyed: (() -> Unit)? = null
    var onRefreshRateReset: (() -> Unit)? = null
    var onPointerCaptureChangedCallback: ((Boolean) -> Unit)? = null

    override fun onPointerCaptureChange(hasCapture: Boolean) {
        super.onPointerCaptureChange(hasCapture)
        onPointerCaptureChangedCallback?.invoke(hasCapture)
    }

    private val zeroCopyCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            val surface = holder.surface
            activeSurface = surface
            displaySurface = surface
            applyPreferredFrameRate(displaySurface)
            onSurfaceReady?.invoke(surface)
        }

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            val surface = holder.surface
            activeSurface = surface
            displaySurface = surface
            applyPreferredFrameRate(displaySurface)
            onSurfaceReady?.invoke(surface)
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) {
            activeSurface = null
            displaySurface = null
            onSurfaceDestroyed?.invoke()
        }
    }

    private val glDisplaySurfaceCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            displaySurface = holder.surface
            applyPreferredFrameRate(displaySurface)
        }

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            displaySurface = holder.surface
            applyPreferredFrameRate(displaySurface)
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) {
            displaySurface = null
        }
    }

    init {
        setBackgroundColor(android.graphics.Color.BLACK)
        clipChildren = true
        clipToPadding = true
        mountZeroCopySurface()
    }

    fun updateShaderConfig(config: ShaderConfig) {
        val needsGl = config.needsGlPipeline()
        val hdrChanged = currentConfig.hdrOutput != config.hdrOutput
        if (config == currentConfig && needsGl == usingGlPipeline) {
            return
        }
        currentConfig = config
        if (needsGl != usingGlPipeline || (needsGl && hdrChanged)) {
            if (needsGl) {
                mountGlSurface()
            } else {
                mountZeroCopySurface()
            }
        } else if (!usingGlPipeline) {
            updateZeroCopyLayout()
        }
        glRenderer?.updateConfig(config)
    }

    fun getGlPresentationSnapshot(nowUs: Long = android.os.SystemClock.elapsedRealtimeNanos() / 1000L): GlPresentationSnapshot {
        val renderer = glRenderer
        if (!usingGlPipeline || renderer == null) {
            return GlPresentationSnapshot()
        }
        return renderer.presentationMetrics.snapshot(nowUs)
    }

    fun setVideoSize(width: Int, height: Int, fps: Int = targetFps) {
        if (width <= 0 || height <= 0) return
        videoWidth = width
        videoHeight = height
        if (fps > 0) targetFps = fps
        glRenderer?.setVideoSize(width, height)
        if (!usingGlPipeline) {
            updateZeroCopyLayout()
        }
        applyPreferredFrameRate(displaySurface)
    }

    fun onResume() {
        glSurfaceView?.onResume()
    }

    fun onPause() {
        glSurfaceView?.onPause()
    }

    private fun resolveDisplay(): Display? {
        display?.let { return it }
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        return dm?.getDisplay(Display.DEFAULT_DISPLAY)
    }

    fun getSupportedRefreshRates(): List<Float> {
        val rates = resolveDisplay()?.supportedModes
            ?.map { it.refreshRate }
            ?.filter { it > 0f && it.isFinite() }
            ?.distinct()
            ?.sorted()
        return if (rates.isNullOrEmpty()) listOf(60f) else rates
    }

    fun getCurrentDisplayRefreshRate(): Float = resolveDisplay()?.refreshRate ?: 60f

    fun applyTargetRefreshRate(targetHz: Float, seamlessOnly: Boolean) {
        applyFrameRateToSurface(displaySurface ?: activeSurface, targetHz, seamlessOnly)
    }

    fun release() {
        clearFrameRatePreference(displaySurface)
        if (activeSurface !== displaySurface) {
            clearFrameRatePreference(activeSurface)
        }
        initialTargetRefreshHz = null
        onRefreshRateReset?.invoke()
        tearDownCurrentSurface(notifyDestroyed = true)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!usingGlPipeline) {
            post { updateZeroCopyLayout() }
        }
    }

    private fun applyPreferredFrameRate(surface: Surface?) {
        if (surface == null || !surface.isValid) return
        val explicitInitial = initialTargetRefreshHz
        val preferredRate = if (explicitInitial != null && explicitInitial > 0f) {
            explicitInitial
        } else {
            val currentRefreshHz = resolveDisplay()?.refreshRate ?: 0f
            val streamFps = targetFps.toFloat().coerceAtLeast(30f)
            val ratio = if (currentRefreshHz >= streamFps) currentRefreshHz / streamFps else 0f
            // Keep high refresh rate (e.g. 120Hz on 60fps stream) when it is an exact integer multiple,
            // halving VSync display quantization latency from 16.67ms down to 8.33ms without judder.
            if (ratio >= 1.95f && abs(ratio - ratio.roundToInt()) < 0.05f) {
                currentRefreshHz
            } else {
                streamFps
            }
        }
        applyFrameRateToSurface(surface, preferredRate, seamlessOnly = false)
    }

    private fun applyFrameRateToSurface(surface: Surface?, targetHz: Float, seamlessOnly: Boolean) {
        if (surface == null || !surface.isValid || targetHz <= 0f) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                surface.setFrameRate(
                    targetHz,
                    Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                    if (seamlessOnly) {
                        Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS
                    } else {
                        Surface.CHANGE_FRAME_RATE_ALWAYS
                    }
                )
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                surface.setFrameRate(
                    targetHz,
                    Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE
                )
            }
        }
    }

    private fun clearFrameRatePreference(surface: Surface?) {
        if (surface == null || !surface.isValid) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                surface.setFrameRate(
                    0f,
                    Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                    Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS
                )
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                surface.setFrameRate(0f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
            }
        }
    }

    private fun mountZeroCopySurface() {
        tearDownCurrentSurface(notifyDestroyed = false)
        usingGlPipeline = false
        val sv = SurfaceView(context).apply {
            isFocusable = false
            isFocusableInTouchMode = false
            holder.addCallback(zeroCopyCallback)
        }
        surfaceView = sv
        addView(sv, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER))
        updateZeroCopyLayout()
    }

    private fun mountGlSurface() {
        tearDownCurrentSurface(notifyDestroyed = false)
        usingGlPipeline = true
        val wantHdr = currentConfig.hdrOutput && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
        val glView = GLSurfaceView(context).apply {
            isFocusable = false
            isFocusableInTouchMode = false
            setEGLContextClientVersion(3)
            preserveEGLContextOnPause = true
            setEGLConfigChooser(createNoDepthConfigChooser(wantHdr))
            if (wantHdr) {
                setEGLWindowSurfaceFactory(createPqWindowSurfaceFactory())
            }
            holder.addCallback(glDisplaySurfaceCallback)
        }
        lateinit var renderer: ChiakiGlRenderer
        renderer = ChiakiGlRenderer(
            requestRender = { runCatching { glView.requestRender() } },
            onSurfaceAvailable = { codecInputSurface ->
                mainHandler.post {
                    if (glRenderer !== renderer) return@post
                    activeSurface = codecInputSurface
                    displaySurface = glView.holder?.surface?.takeIf { it.isValid } ?: displaySurface
                    applyPreferredFrameRate(displaySurface)
                    onSurfaceReady?.invoke(codecInputSurface)
                }
            },
            onSurfaceReleased = {
                mainHandler.post {
                    if (glRenderer !== renderer) return@post
                    activeSurface = null
                    onSurfaceDestroyed?.invoke()
                }
            }
        )
        glView.setRenderer(renderer)
        glView.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        renderer.setVideoSize(videoWidth, videoHeight)
        renderer.updateConfig(currentConfig)

        glSurfaceView = glView
        glRenderer = renderer
        addView(glView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER))
    }

    private fun createNoDepthConfigChooser(prefer10Bit: Boolean): GLSurfaceView.EGLConfigChooser {
        return object : GLSurfaceView.EGLConfigChooser {
            override fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig {
                val attempts = mutableListOf<IntArray>()
                if (prefer10Bit) {
                    attempts.add(
                        intArrayOf(
                            EGL10.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                            EGL10.EGL_RED_SIZE, 10,
                            EGL10.EGL_GREEN_SIZE, 10,
                            EGL10.EGL_BLUE_SIZE, 10,
                            EGL10.EGL_ALPHA_SIZE, 2,
                            EGL10.EGL_DEPTH_SIZE, 0,
                            EGL10.EGL_STENCIL_SIZE, 0,
                            EGL10.EGL_NONE
                        )
                    )
                }
                attempts.add(
                    intArrayOf(
                        EGL10.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                        EGL10.EGL_RED_SIZE, 8,
                        EGL10.EGL_GREEN_SIZE, 8,
                        EGL10.EGL_BLUE_SIZE, 8,
                        EGL10.EGL_ALPHA_SIZE, 8,
                        EGL10.EGL_DEPTH_SIZE, 0,
                        EGL10.EGL_STENCIL_SIZE, 0,
                        EGL10.EGL_NONE
                    )
                )

                val numConfig = IntArray(1)
                for (attribs in attempts) {
                    if (egl.eglChooseConfig(display, attribs, null, 0, numConfig) && numConfig[0] > 0) {
                        val configs = arrayOfNulls<EGLConfig>(numConfig[0])
                        if (egl.eglChooseConfig(display, attribs, configs, numConfig[0], numConfig)) {
                            configs.firstOrNull()?.let { return it }
                        }
                    }
                }
                throw IllegalStateException("No matching EGLConfig found")
            }
        }
    }

    private fun createPqWindowSurfaceFactory(): GLSurfaceView.EGLWindowSurfaceFactory {
        return object : GLSurfaceView.EGLWindowSurfaceFactory {
            override fun createWindowSurface(
                egl: EGL10,
                display: EGLDisplay,
                config: EGLConfig,
                nativeWindow: Any
            ): EGLSurface? {
                val pqAttribs = intArrayOf(EGL_GL_COLORSPACE_KHR, EGL_GL_COLORSPACE_BT2020_PQ_EXT, EGL10.EGL_NONE)
                val pqSurface = egl.eglCreateWindowSurface(display, config, nativeWindow, pqAttribs)
                if (pqSurface != null && pqSurface != EGL10.EGL_NO_SURFACE) {
                    return pqSurface
                }
                return egl.eglCreateWindowSurface(display, config, nativeWindow, null)
            }

            override fun destroySurface(egl: EGL10, display: EGLDisplay, surface: EGLSurface) {
                egl.eglDestroySurface(display, surface)
            }
        }
    }

    private fun tearDownCurrentSurface(notifyDestroyed: Boolean = false) {
        val oldRenderer = glRenderer
        val oldGlView = glSurfaceView
        surfaceView?.holder?.removeCallback(zeroCopyCallback)
        oldGlView?.holder?.removeCallback(glDisplaySurfaceCallback)
        glRenderer = null
        glSurfaceView = null
        surfaceView = null
        activeSurface = null
        displaySurface = null
        if (oldGlView != null && oldRenderer != null) {
            oldGlView.queueEvent { oldRenderer.releaseGlObjects() }
            oldGlView.onPause()
            oldRenderer.release()
        } else {
            oldRenderer?.release()
            oldGlView?.onPause()
        }
        removeAllViews()
        if (notifyDestroyed) {
            onSurfaceDestroyed?.invoke()
        }
    }

    private fun updateZeroCopyLayout() {
        val sv = surfaceView ?: return
        val parentW = width
        val parentH = height
        if (parentW <= 0 || parentH <= 0 || videoWidth <= 0 || videoHeight <= 0) return

        val viewAspect = parentW.toFloat() / parentH.toFloat()
        val videoAspect = videoWidth.toFloat() / videoHeight.toFloat()
        val targetW: Int
        val targetH: Int

        when (currentConfig.scaleMode) {
            ScaleMode.STRETCH -> {
                targetW = parentW
                targetH = parentH
            }
            ScaleMode.ZOOM_TO_FILL -> {
                if (viewAspect > videoAspect) {
                    targetW = parentW
                    targetH = (parentW / videoAspect).toInt()
                } else {
                    targetH = parentH
                    targetW = (parentH * videoAspect).toInt()
                }
            }
            ScaleMode.FIT -> {
                if (viewAspect > videoAspect) {
                    targetH = parentH
                    targetW = (parentH * videoAspect).toInt()
                } else {
                    targetW = parentW
                    targetH = (parentW / videoAspect).toInt()
                }
            }
        }

        val lp = sv.layoutParams as? LayoutParams ?: return
        if (lp.width != targetW || lp.height != targetH) {
            lp.width = targetW
            lp.height = targetH
            lp.gravity = Gravity.CENTER
            sv.layoutParams = lp
            sv.requestLayout()
        }
    }
}
