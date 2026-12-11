package dev.odinportal.lumen.home.launch

import android.accessibilityservice.AccessibilityService
import android.app.ActivityOptions
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.HardwareBuffer
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.ImageView
import dev.odinportal.lumen.home.MainActivity

/**
 * Lumen coming forward over a game as a crossfade. A picture of the game goes over the screen at once (an accessibility
 * overlay), Lumen comes forward under it with no window animation, and the picture fades out in place (no shrink: user,
 * 2026-12-10, who didn't like it; a window animation can't do this, as Android draws a task switch started from the
 * background through black). Lumen is in front where
 * the player left it, not sent home. A game that can't be pictured (a secure window, a screenshot asked too soon) gets
 * a plain fade into Lumen instead. Main thread.
 */
internal class GuideFade(private val service: AccessibilityService) {
    private val main = Handler(Looper.getMainLooper())
    private var picture: android.view.View? = null
    private var pictureImage: ImageView? = null
    private var pictureShade: android.view.View? = null
    private var buffer: HardwareBuffer? = null
    private var fading = false

    /** Set while the picture is Lumen's, over the game [leave] brings back: it fades once that game is in front. */
    private var toGame: String? = null

    fun enter() {
        removePicture()
        service.takeScreenshot(
            Display.DEFAULT_DISPLAY,
            service.mainExecutor,
            object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    // The overlay can end up drawn in software, which throws on a hardware bitmap: draw a software copy.
                    val bitmap = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                        ?.let { hardware -> hardware.copy(Bitmap.Config.ARGB_8888, false).also { hardware.recycle() } }
                    if (bitmap == null || !showPicture(bitmap, result.hardwareBuffer)) {
                        result.hardwareBuffer.close()
                        openLumen(fade = true)
                        return
                    }
                    openLumen(fade = false)
                    main.postDelayed(::fadePicture, REVEAL_LATEST_MS)
                    main.postDelayed(::removePicture, GIVE_UP_MS)
                }

                override fun onFailure(errorCode: Int) {
                    openLumen(fade = true)
                }
            },
        )
    }

    /**
     * Back to the game [gamePackage] the same way (user, 2026-12-10): a picture of Lumen covers the screen, [start] brings
     * the game forward under it with no window animation, and the picture dissolves once the game is in front. When Lumen
     * can't be pictured, [start] runs at once with the usual animation.
     */
    fun leave(gamePackage: String, start: (quiet: Boolean) -> Unit) {
        removePicture()
        service.takeScreenshot(
            Display.DEFAULT_DISPLAY,
            service.mainExecutor,
            object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    val bitmap = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                        ?.let { hardware -> hardware.copy(Bitmap.Config.ARGB_8888, false).also { hardware.recycle() } }
                    if (bitmap == null || !showPicture(bitmap, result.hardwareBuffer)) {
                        result.hardwareBuffer.close()
                        start(false)
                        return
                    }
                    toGame = gamePackage
                    start(true)
                    main.postDelayed(::fadePicture, REVEAL_LATEST_MS)
                    main.postDelayed(::removePicture, GIVE_UP_MS)
                }

                override fun onFailure(errorCode: Int) {
                    start(false)
                }
            },
        )
    }

    /** The game [leave] brings back is in front: its first frames come a moment later, under the picture. */
    fun gameInFront(gamePackage: String) {
        if (picture == null || fading || toGame != gamePackage) return
        main.postDelayed(::fadePicture, GAME_REVEAL_AFTER_MS)
    }

    private fun showPicture(bitmap: Bitmap, hardwareBuffer: HardwareBuffer): Boolean {
        val image = ImageView(service).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            setImageBitmap(bitmap)
        }
        // a light shade under the picture: hidden while the picture covers it, it lets Lumen come up from a little dim
        val shade = android.view.View(service).apply {
            setBackgroundColor(android.graphics.Color.BLACK)
            alpha = SHADE_START
        }
        val view = android.widget.FrameLayout(service).apply {
            addView(shade, android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.MATCH_PARENT)
            addView(image, android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.MATCH_PARENT)
        }
        pictureImage = image
        pictureShade = shade
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            // no window animation of its own: removing it ran one that showed the whole picture again for a frame
            windowAnimations = 0
            title = "LumenGuideFade"
        }
        val added = runCatching { service.getSystemService(WindowManager::class.java).addView(view, params) }.isSuccess
        if (added) {
            picture = view
            buffer = hardwareBuffer
        }
        return added
    }

    /** Lumen's window is in front: its first frames are drawn a moment later, under the picture. */
    fun lumenInFront() {
        if (picture == null || fading || toGame != null) return
        main.postDelayed(::fadePicture, REVEAL_AFTER_MS)
    }

    /**
     * The game's picture dissolves over Lumen: a slow, soft fade (user, 2026-12-10, who found the quick 160 ms one
     * abrupt) as it blurs a little, and Lumen comes up from a light shade. Nothing moves or scales.
     */
    private fun fadePicture() {
        val view = picture ?: return
        val image = pictureImage ?: return
        val shade = pictureShade ?: return
        if (fading) return
        fading = true
        val ease = PathInterpolator(0.45f, 0f, 0.55f, 1f)
        val blurPx = service.resources.displayMetrics.density * BLUR_DP
        android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = FADE_MS
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener {
                val t = it.animatedValue as Float
                image.alpha = 1f - ease.getInterpolation(t)
                // the blur leads the fade, so the picture is soft by the time Lumen shows through
                val blur = blurPx * ease.getInterpolation((t * 1.6f).coerceAtMost(1f))
                image.setRenderEffect(if (blur < 0.5f) null else android.graphics.RenderEffect.createBlurEffect(blur, blur, android.graphics.Shader.TileMode.CLAMP))
                shade.alpha = SHADE_START * (1f - ease.getInterpolation(t))
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    // hidden first, removed a couple of frames later, so its last frame on screen is an empty one
                    view.visibility = android.view.View.INVISIBLE
                    main.postDelayed({ if (picture === view) removePicture() }, REMOVE_AFTER_HIDDEN_MS)
                }
            })
            start()
        }
    }

    private fun removePicture() {
        main.removeCallbacksAndMessages(null)
        val view = picture
        picture = null
        pictureImage = null
        pictureShade = null
        toGame = null
        fading = false
        if (view != null) runCatching { service.getSystemService(WindowManager::class.java).removeView(view) }
        buffer?.close()
        buffer = null
    }

    private fun openLumen(fade: Boolean) {
        val intent = Intent(service, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        if (!fade) intent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
        val options = if (fade) {
            ActivityOptions.makeCustomAnimation(service, android.R.anim.fade_in, android.R.anim.fade_out).toBundle()
        } else {
            null
        }
        runCatching { service.startActivity(intent, options) }
    }

    private companion object {
        /** Lumen has drawn (it says so two frames after resuming): the crossfade starts on the next frame. */
        const val REVEAL_AFTER_MS = 16L

        /** The crossfade starts by then even if Lumen's window was never seen in front. */
        const val REVEAL_LATEST_MS = 400L

        /** A game just unfrozen takes a little longer than Lumen to draw its first frame. */
        const val GAME_REVEAL_AFTER_MS = 100L
        const val FADE_MS = 350L

        /** How dim Lumen is as the dissolve starts, and how soft the game gets. */
        const val SHADE_START = 0.3f
        const val BLUR_DP = 12f
        const val REMOVE_AFTER_HIDDEN_MS = 50L
        const val GIVE_UP_MS = 1_500L
    }
}
