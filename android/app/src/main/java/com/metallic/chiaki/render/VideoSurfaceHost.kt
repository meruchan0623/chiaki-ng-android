// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.render

import android.content.Context
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.Gravity
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.FrameLayout

/**
 * Dual-mode video surface host:
 * 1. Zero-copy [SurfaceView] directly connected to MediaCodec when [ShaderConfig.needsGlPipeline] is false.
 * 2. OpenGL ES 3.0 [GLSurfaceView] + [ChiakiGlRenderer] when ShadowBoost, CAS/RCAS, Debanding,
 *    Color Adjustments, or Zoom-to-Fill are active.
 */
class VideoSurfaceHost @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var currentConfig: ShaderConfig = ShaderConfig()
    private var usingGlPipeline: Boolean = false

    private var surfaceView: SurfaceView? = null
    private var glSurfaceView: GLSurfaceView? = null
    private var glRenderer: ChiakiGlRenderer? = null

    private var videoWidth = 1920
    private var videoHeight = 1080

    var onSurfaceReady: ((Surface) -> Unit)? = null
    var onSurfaceDestroyed: (() -> Unit)? = null

    private val zeroCopyCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            onSurfaceReady?.invoke(holder.surface)
        }

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            onSurfaceReady?.invoke(holder.surface)
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) {
            onSurfaceDestroyed?.invoke()
        }
    }

    init {
        setBackgroundColor(android.graphics.Color.BLACK)
        mountZeroCopySurface()
    }

    fun updateShaderConfig(config: ShaderConfig) {
        currentConfig = config
        val needsGl = config.needsGlPipeline()
        if (needsGl != usingGlPipeline) {
            if (needsGl) {
                mountGlSurface()
            } else {
                mountZeroCopySurface()
            }
        }
        glRenderer?.updateConfig(config)
    }

    fun setVideoSize(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        videoWidth = width
        videoHeight = height
        glRenderer?.setVideoSize(width, height)
        if (!usingGlPipeline) {
            updateZeroCopyAspectRatio()
        }
    }

    fun onResume() {
        glSurfaceView?.onResume()
    }

    fun onPause() {
        glSurfaceView?.onPause()
    }

    fun release() {
        tearDownCurrentSurface()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!usingGlPipeline) {
            post { updateZeroCopyAspectRatio() }
        }
    }

    private fun mountZeroCopySurface() {
        tearDownCurrentSurface()
        usingGlPipeline = false
        val sv = SurfaceView(context).apply {
            holder.addCallback(zeroCopyCallback)
        }
        surfaceView = sv
        addView(sv, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER))
        updateZeroCopyAspectRatio()
    }

    private fun mountGlSurface() {
        tearDownCurrentSurface()
        usingGlPipeline = true
        val glView = GLSurfaceView(context).apply {
            setEGLContextClientVersion(3)
            preserveEGLContextOnPause = true
        }
        val renderer = ChiakiGlRenderer(
            requestRender = { runCatching { glView.requestRender() } },
            onSurfaceAvailable = { surface ->
                mainHandler.post { onSurfaceReady?.invoke(surface) }
            },
            onSurfaceReleased = {
                mainHandler.post { onSurfaceDestroyed?.invoke() }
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

    private fun tearDownCurrentSurface() {
        surfaceView?.holder?.removeCallback(zeroCopyCallback)
        glRenderer?.release()
        glSurfaceView?.onPause()
        removeAllViews()
        surfaceView = null
        glSurfaceView = null
        glRenderer = null
    }

    private fun updateZeroCopyAspectRatio() {
        val sv = surfaceView ?: return
        val parentW = width
        val parentH = height
        if (parentW <= 0 || parentH <= 0 || videoWidth <= 0 || videoHeight <= 0) return

        val viewAspect = parentW.toFloat() / parentH.toFloat()
        val videoAspect = videoWidth.toFloat() / videoHeight.toFloat()
        val targetW: Int
        val targetH: Int
        if (viewAspect > videoAspect) {
            targetH = parentH
            targetW = (parentH * videoAspect).toInt()
        } else {
            targetW = parentW
            targetH = (parentW / videoAspect).toInt()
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
