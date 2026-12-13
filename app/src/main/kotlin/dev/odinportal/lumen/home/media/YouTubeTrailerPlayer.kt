package dev.odinportal.lumen.home.media

import dev.odinportal.lumen.core.diagnostics.LumenLog
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.viewinterop.AndroidView

/**
 * YouTube trailers through YouTube's official IFrame Player API in one reused [WebView]: nothing is downloaded and no
 * stream is extracted (YouTube's terms). The page is local; the player is muted until the trailer-sound setting says
 * otherwise, has no controls, never takes focus or touch (Lumen is controller-first), and reports its first frame only
 * once YouTube says PLAYING so its loading chrome stays hidden behind the fade. Every trailer loads into the same
 * WebView. A stopped player loads `about:blank`; a released one (Lumen hidden, or memory trimmed) leaves its parent and
 * is destroyed with its pending callbacks dropped, and WebView timers are paused until the next trailer.
 */
class YouTubeTrailerPlayer(context: Context) : TrailerPlayer {
    override var listener: TrailerPlayer.Listener? = null

    private val main = Handler(Looper.getMainLooper())
    private var generation = 0
    private var reportedFrame = false
    private var looping = false
    private var muted = true
    private var released = false

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    internal val webView: WebView = WebView(context).apply {
        settings.javaScriptEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.domStorageEnabled = true
        // the page is an inline embed: it never needs the device's files or other apps' content
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.setSupportZoom(false)
        settings.builtInZoomControls = false
        setBackgroundColor(android.graphics.Color.BLACK)
        setLayerType(View.LAYER_TYPE_HARDWARE, null)
        isFocusable = false
        isFocusableInTouchMode = false
        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        isVerticalScrollBarEnabled = false
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        setOnTouchListener { _, _ -> true }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = request.isForMainFrame
        }
        webChromeClient = object : WebChromeClient() {
            override fun getDefaultVideoPoster(): Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        }
        addJavascriptInterface(Bridge(), BRIDGE)
    }

    override fun play(source: TrailerSource, muted: Boolean, loop: Boolean) {
        check(!released) { "play() after release()" }
        require(source.format == TrailerFormat.YOUTUBE) { "Not a YouTube trailer: ${source.format}" }
        require(VIDEO_ID.matches(source.uri)) { "Not a YouTube video id: ${source.uri}" }
        generation++
        reportedFrame = false
        looping = loop
        this.muted = muted
        webView.resumeTimers()
        webView.onResume()
        webView.loadDataWithBaseURL(BASE_URL, embedHtml(source.uri, muted, loop, generation), "text/html", "utf-8", null)
    }

    override fun setMuted(muted: Boolean) {
        this.muted = muted
        if (released) return
        webView.evaluateJavascript("typeof lumenSetMuted === 'function' && lumenSetMuted($muted)", null)
    }

    override fun stop() {
        if (released) return
        generation++
        webView.loadUrl("about:blank")
        webView.onPause()
    }

    override fun release() {
        if (released) return
        stop()
        released = true
        listener = null
        main.removeCallbacksAndMessages(null)
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.pauseTimers()
        webView.removeJavascriptInterface(BRIDGE)
        webView.destroy()
    }

    @Composable
    override fun Surface(modifier: Modifier) {
        // The WebView keeps one 16:9 size that covers the slot (a Spotlight card grows into 16:9 while the trailer loads):
        // the page's fit-to-width zoom is set once at load, so a WebView that resized mid-load showed the video off-centre
        // with a black band. The growing slot reveals it from the centre instead.
        BoxWithConstraints(modifier.clipToBounds().background(Color.Black), contentAlignment = Alignment.Center) {
            val width = maxOf(maxWidth, maxHeight * 16f / 9f)
            AndroidView(
                factory = { webView.also { (it.parent as? ViewGroup)?.removeView(it) } },
                modifier = Modifier.wrapContentSize(unbounded = true).requiredSize(width, width * 9f / 16f).graphicsLayer {
                    scaleX = CROP_SCALE
                    scaleY = CROP_SCALE
                },
            )
        }
    }

    private fun onState(fromGeneration: Int, state: Int) {
        if (fromGeneration != generation || released) return
        when (state) {
            STATE_PLAYING -> if (!reportedFrame) {
                reportedFrame = true
                webView.evaluateJavascript("typeof lumenSetMuted === 'function' && lumenSetMuted($muted)", null)
                main.postDelayed({ if (fromGeneration == generation && !released) listener?.onFirstFrame() }, CHROME_HIDE_DELAY_MS)
            }
            STATE_ENDED -> if (!looping) listener?.onEnded()
        }
    }

    private fun onError(fromGeneration: Int, code: Int) {
        if (fromGeneration != generation || released) return
        LumenLog.w(TAG, "YouTube embed error $code")
        if (code in UNPLAYABLE_ERRORS) listener?.onUnplayable("YouTube error $code") else listener?.onError("YouTube error $code")
    }

    /** Called by the page on a WebView thread; everything is handed to the main thread. */
    private inner class Bridge {
        @JavascriptInterface
        fun onState(fromGeneration: Int, state: Int) {
            main.post { this@YouTubeTrailerPlayer.onState(fromGeneration, state) }
        }

        @JavascriptInterface
        fun onError(fromGeneration: Int, code: Int) {
            main.post { this@YouTubeTrailerPlayer.onError(fromGeneration, code) }
        }
    }

    companion object {
        private const val TAG = "LumenTrailer"
        private const val BRIDGE = "LumenTrailer"

        /** The page's origin, sent to YouTube as the embedding site (embeds without a referrer are refused). */
        const val BASE_URL = "https://dev.odinportal.lumen"

        /** Slight zoom so YouTube's title bar and corner branding fall outside the slot. */
        const val CROP_SCALE = 1.06f
        private const val STATE_ENDED = 0
        private const val STATE_PLAYING = 1

        /** 100 removed or private, 101 and 150 embedding disabled by the owner. */
        val UNPLAYABLE_ERRORS = setOf(100, 101, 150)
        private val VIDEO_ID = Regex("^[A-Za-z0-9_-]{11}$")

        /**
         * The page is a fixed 1280x720 CSS px stage scaled into the slot: YouTube then picks a 720p stream, and the
         * player never sees the zero height the WebView's layout viewport reports here.
         */
        private const val LAYOUT_WIDTH_CSS_PX = 1280
        private const val LAYOUT_HEIGHT_CSS_PX = 720

        /** Crops the title bar and corner buttons YouTube draws over an embed. */
        private const val CHROME_CROP_SCALE = 1.16

        /** YouTube hides its title bar a few seconds into playback; the slot is revealed after that. */
        private const val CHROME_HIDE_DELAY_MS = 1_000L

        fun embedHtml(videoId: String, muted: Boolean, loop: Boolean, generation: Int): String = """
            <!DOCTYPE html>
            <html><head>
            <meta name="viewport" content="width=$LAYOUT_WIDTH_CSS_PX">
            <style>
            html, body { margin: 0; padding: 0; width: ${LAYOUT_WIDTH_CSS_PX}px; height: ${LAYOUT_HEIGHT_CSS_PX}px; background: #000; overflow: hidden; }
            #player, iframe { position: fixed; top: 0; left: 0; width: ${LAYOUT_WIDTH_CSS_PX}px; height: ${LAYOUT_HEIGHT_CSS_PX}px; border: 0; pointer-events: none; transform: scale($CHROME_CROP_SCALE); transform-origin: center; }
            </style>
            </head><body>
            <div id="player"></div>
            <script>
            var player = null;
            function onYouTubeIframeAPIReady() {
              player = new YT.Player('player', {
                host: 'https://www.youtube-nocookie.com',
                width: '100%',
                height: '100%',
                videoId: '$videoId',
                playerVars: {
                  autoplay: 1, mute: 1, controls: 0, modestbranding: 1, rel: 0, playsinline: 1,
                  iv_load_policy: 3, disablekb: 1, fs: 0, loop: ${if (loop) 1 else 0},${if (loop) " playlist: '$videoId'," else ""}
                  origin: '$BASE_URL'
                },
                events: {
                  onReady: function (event) {
                    if (!$muted) { event.target.unMute(); event.target.setVolume(100); }
                    event.target.playVideo();
                  },
                  onStateChange: function (event) {
                    if ($loop && event.data === 0) { event.target.seekTo(0, true); event.target.playVideo(); }
                    $BRIDGE.onState($generation, event.data);
                  },
                  onError: function (event) { $BRIDGE.onError($generation, event.data); }
                }
              });
            }
            function lumenSetMuted(muted) {
              if (!player || !player.mute) return;
              if (muted) { player.mute(); return; }
              player.unMute();
              player.setVolume(100);
              if (player.getPlayerState && player.getPlayerState() === 2) { player.playVideo(); }
            }
            </script>
            <script src="https://www.youtube.com/iframe_api"></script>
            </body></html>
        """.trimIndent()
    }
}
