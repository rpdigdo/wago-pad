package com.boss.wagopad

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.app.DownloadManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.animation.ValueAnimator
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Base64
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.ConsoleMessage
import android.webkit.ServiceWorkerController
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.ScrollView
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * WaGo Pad spike v0.1.0 — WhatsApp Web wrapper + injected privacy blur.
 * Single Activity, plain WebView, no AndroidX.
 */
class MainActivity : Activity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var root: FrameLayout
    private var webView: WebView? = null
    private lateinit var veil: FrameLayout
    private lateinit var veilText: TextView
    private lateinit var eyeButton: ImageButton
    private lateinit var panel: LinearLayout
    private var blurAcked = false
    private var activityResumed = false
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var pendingPermission: PermissionRequest? = null
    private lateinit var blurJsTemplate: String
    private lateinit var updateStatus: TextView
    private lateinit var updateButton: Button
    private lateinit var installButton: Button
    private var pendingUpdateUrl: String? = null
    private var pendingUpdateName: String? = null
    private var downloadedApk: File? = null
    private var updateBusy = false
    private val diagLog = ArrayDeque<String>()
    private lateinit var diagText: TextView
    // Floating WaGo button state (Boss: frameless master icon, draggable).
    private var eyeDragging = false
    private var eyeSnapAnimator: ValueAnimator? = null
    private val eyeHandler = Handler(Looper.getMainLooper())

    companion object {
        private const val WA_URL = "https://web.whatsapp.com"
        // Plain desktop Chrome UA — no app/Electron tokens (those get refused).
        // Chrome version is derived from the real WebView engine at runtime:
        // claiming a newer Chrome than the engine makes WhatsApp serve code
        // paths the engine cannot run, which can stall initial sync.
        private fun desktopUa(context: Context): String {
            val def = try {
                WebSettings.getDefaultUserAgent(context)
            } catch (e: Exception) {
                ""
            }
            val chrome = Regex("Chrome/([0-9.]+)").find(def)?.groupValues?.get(1)
                ?: "131.0.0.0"
            return "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/$chrome Safari/537.36"
        }
        private const val REQ_FILE = 1001
        private const val REQ_PERMS = 1002
        private const val REQ_NOTIF = 1003
        private const val CHANNEL_ID = "wago_messages"
        private const val UPDATE_API =
            "https://api.github.com/repos/rpdigdo/wago-pad/releases/latest"
        // Floating icon: 44dp touch target, icon drawn at ~40dp inside
        // 2dp padding (Boss: v0.1.5 64dp was too big).
        private const val FLOAT_SIZE_DP = 44f
        private val CATEGORIES = listOf(
            "enabled" to "Privacy blur",
            "names" to "Names",
            "previews" to "Previews",
            "messages" to "Messages",
            "avatars" to "Profile pictures",
            "media" to "Media & stickers",
            "composer" to "Composer"
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("wago_blur", Context.MODE_PRIVATE)
        blurJsTemplate = assets.open("blur.js").bufferedReader().readText()

        root = FrameLayout(this)
        root.setBackgroundColor(Color.parseColor("#0B141A"))
        setContentView(root)

        createNotificationChannel()
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF)
        }

        buildWebView()
        buildVeil()
        buildEyeButton()
        buildPanel()
        updateEyeIcon()
        // Rotation / keyboard resize: re-clamp floating button + panel
        // from the persisted edge + y-fraction so they never end up
        // off-screen or under the keyboard.
        root.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, orr, ob ->
            if ((r - l) != (orr - ol) || (b - t) != (ob - ot)) {
                if (!eyeDragging) positionEye()
                if (panel.visibility == View.VISIBLE) positionPanel()
            }
        }
        root.post { positionEye() }

        webView?.loadUrl(WA_URL)
    }

    /** Tap outside the open panel (and not on the icon) closes it. */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN &&
            ::panel.isInitialized && panel.visibility == View.VISIBLE
        ) {
            val loc = IntArray(2)
            panel.getLocationOnScreen(loc)
            val inPanel = event.rawX >= loc[0] && event.rawX <= loc[0] + panel.width &&
                event.rawY >= loc[1] && event.rawY <= loc[1] + panel.height
            eyeButton.getLocationOnScreen(loc)
            val inIcon = event.rawX >= loc[0] && event.rawX <= loc[0] + eyeButton.width &&
                event.rawY >= loc[1] && event.rawY <= loc[1] + eyeButton.height
            if (!inPanel && !inIcon) panel.visibility = View.GONE
        }
        return super.dispatchTouchEvent(event)
    }

    // ---------- settings ----------

    private fun setting(key: String): Boolean = prefs.getBoolean(key, true)

    private fun settingsJson(): String {
        val parts = CATEGORIES.joinToString(",") { (k, _) -> "\"$k\":${setting(k)}" }
        return "{$parts}"
    }

    private fun applySettingsToPage() {
        webView?.evaluateJavascript("window.__wagoSet && window.__wagoSet(${settingsJson()});", null)
        updateEyeIcon()
    }

    private fun blurScript(): String = blurJsTemplate.replace("__WAGO_SETTINGS__", settingsJson())

    // ---------- WebView ----------

    private fun buildWebView() {
        val wv = WebView(this)
        webView = wv
        root.addView(
            wv,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        with(wv.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            userAgentString = desktopUa(this@MainActivity)
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = true
            allowContentAccess = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_DEFAULT
            useWideViewPort = true
            loadWithOverviewMode = true
            if (Build.VERSION.SDK_INT >= 26) safeBrowsingEnabled = true
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
        if (Build.VERSION.SDK_INT >= 24) {
            try {
                ServiceWorkerController.getInstance().serviceWorkerWebSettings.apply {
                    allowContentAccess = true
                    allowFileAccess = false
                    cacheMode = WebSettings.LOAD_DEFAULT
                }
            } catch (e: Exception) {
                diag("ServiceWorker settings gagal: ${e.message}")
            }
        }
        if (Build.VERSION.SDK_INT >= 26) {
            wv.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        }
        wv.addJavascriptInterface(Bridge(), "WaGoBridge")
        wv.setDownloadListener(DownloadHandler())

        wv.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                blurAcked = false
                showVeil("WaGo — memuat WhatsApp Web…")
                view.evaluateJavascript(blurScript(), null)
            }

            override fun onPageFinished(view: WebView, url: String) {
                view.evaluateJavascript(blurScript(), null)
                CookieManager.getInstance().flush()
                // Fail-closed: veil only lifts on blurReady ack from the page.
                veil.postDelayed({
                    if (!blurAcked) {
                        veilText.text = "Blur belum terkonfirmasi.\nKetuk untuk memuat ulang."
                    }
                }, 10000)
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url.toString()
                val host = request.url.host ?: ""
                return if (host.endsWith("whatsapp.com") || host.endsWith("whatsapp.net") ||
                    url.startsWith("blob:") || url.startsWith("data:")
                ) {
                    false
                } else {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, request.url))
                    } catch (e: Exception) {
                        // no handler; ignore
                    }
                    true
                }
            }

            override fun onReceivedError(
                view: WebView, request: WebResourceRequest,
                error: android.webkit.WebResourceError
            ) {
                diag("Net error ${error.errorCode} ${error.description} ${request.url}")
            }

            override fun onReceivedHttpError(
                view: WebView, request: WebResourceRequest,
                response: android.webkit.WebResourceResponse
            ) {
                if (request.isForMainFrame || response.statusCode >= 500) {
                    diag("HTTP ${response.statusCode} ${request.url}")
                }
            }

            override fun onReceivedSslError(
                view: WebView, handler: android.webkit.SslErrorHandler,
                error: android.net.http.SslError
            ) {
                diag("SSL error ${error.primaryError} ${error.url}")
                handler.cancel()
            }

            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                // HyperOS / memory kill of renderer: rebuild instead of crashing.
                root.removeView(view)
                view.destroy()
                webView = null
                buildWebView()
                // keep veil/eye/panel on top
                veil.bringToFront(); panel.bringToFront(); eyeButton.bringToFront()
                webView?.loadUrl(WA_URL)
                return true
            }
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(msg: ConsoleMessage): Boolean {
                if (msg.messageLevel() == ConsoleMessage.MessageLevel.ERROR ||
                    msg.messageLevel() == ConsoleMessage.MessageLevel.WARNING
                ) {
                    diag("Console ${msg.messageLevel()}: ${msg.message()} (${msg.sourceId()}:${msg.lineNumber()})")
                }
                return true
            }

            override fun onShowFileChooser(
                view: WebView,
                callback: ValueCallback<Array<Uri>>,
                params: FileChooserParams
            ): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                return try {
                    @Suppress("DEPRECATION")
                    startActivityForResult(params.createIntent(), REQ_FILE)
                    true
                } catch (e: Exception) {
                    fileCallback = null
                    false
                }
            }

            override fun onPermissionRequest(request: PermissionRequest) {
                val needed = mutableListOf<String>()
                for (res in request.resources) {
                    when (res) {
                        PermissionRequest.RESOURCE_AUDIO_CAPTURE ->
                            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                                needed.add(Manifest.permission.RECORD_AUDIO)
                        PermissionRequest.RESOURCE_VIDEO_CAPTURE ->
                            if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
                                needed.add(Manifest.permission.CAMERA)
                    }
                }
                if (needed.isEmpty()) {
                    request.grant(request.resources)
                } else {
                    pendingPermission = request
                    requestPermissions(needed.toTypedArray(), REQ_PERMS)
                }
            }
        }
    }

    // ---------- downloads (http + blob/data via JS bridge) ----------

    private inner class DownloadHandler : DownloadListener {
        override fun onDownloadStart(
            url: String, userAgent: String, contentDisposition: String,
            mimeType: String, contentLength: Long
        ) {
            val name = URLUtil.guessFileName(url, contentDisposition, mimeType)
            if (url.startsWith("blob:") || url.startsWith("data:")) {
                val js = """
                    (function(){
                      fetch(${jsString(url)}).then(function(r){return r.blob();}).then(function(b){
                        var rd=new FileReader();
                        rd.onload=function(){
                          var s=String(rd.result); var i=s.indexOf(',');
                          WaGoBridge.saveBase64(${jsString(name)}, ${jsString(mimeType)}, s.substring(i+1));
                        };
                        rd.readAsDataURL(b);
                      }).catch(function(e){ WaGoBridge.downloadFailed(String(e)); });
                    })();
                """.trimIndent()
                webView?.evaluateJavascript(js, null)
            } else {
                try {
                    val req = DownloadManager.Request(Uri.parse(url))
                        .setMimeType(mimeType)
                        .addRequestHeader("User-Agent", desktopUa(this@MainActivity))
                        .addRequestHeader("Cookie", CookieManager.getInstance().getCookie(url) ?: "")
                        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                        .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
                    (getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
                    toast("Mengunduh $name")
                } catch (e: Exception) {
                    toast("Unduhan gagal: ${e.message}")
                }
            }
        }
    }

    private fun jsString(s: String): String =
        "'" + s.replace("\\", "\\\\").replace("'", "\\'").replace("\n", " ") + "'"

    // ---------- JS bridge ----------

    inner class Bridge {
        @JavascriptInterface
        fun blurReady() {
            runOnUiThread {
                blurAcked = true
                veil.visibility = View.GONE
            }
        }

        @JavascriptInterface
        fun notify(title: String, body: String) {
            runOnUiThread { postNotification(title, body) }
        }

        @JavascriptInterface
        fun unread(count: Int) {
            runOnUiThread {
                if (count > 0 && !activityResumed) {
                    postNotification("WaGo", "$count pesan belum dibaca")
                } else if (count == 0) {
                    (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(42)
                }
            }
        }

        @JavascriptInterface
        fun saveBase64(name: String, mime: String, base64: String) {
            Thread {
                try {
                    val bytes = Base64.decode(base64, Base64.DEFAULT)
                    val dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                        ?: filesDir
                    val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
                    val out = File(dir, safe)
                    FileOutputStream(out).use { it.write(bytes) }
                    runOnUiThread { toast("Tersimpan: ${out.absolutePath}") }
                } catch (e: Exception) {
                    runOnUiThread { toast("Simpan gagal: ${e.message}") }
                }
            }.start()
        }

        @JavascriptInterface
        fun downloadFailed(message: String) {
            runOnUiThread { toast("Unduhan gagal: $message") }
        }
    }

    // ---------- notifications ----------

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val ch = NotificationChannel(
                CHANNEL_ID, "Pesan WaGo", NotificationManager.IMPORTANCE_DEFAULT
            )
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(ch)
        }
    }

    private fun postNotification(title: String, body: String) {
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pi = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = android.app.Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.eye)
            .setContentTitle(if (title.isBlank()) "WaGo" else title)
            .setContentText(body)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(42, n)
    }

    // ---------- overlay UI: veil, eye button, toggle panel ----------

    private fun roundedBg(color: String, radiusDp: Float): GradientDrawable =
        GradientDrawable().apply {
            setColor(Color.parseColor(color))
            cornerRadius = radiusDp * resources.displayMetrics.density
        }

    private fun buildVeil() {
        veil = FrameLayout(this)
        veil.setBackgroundColor(Color.parseColor("#0B141A"))
        veilText = TextView(this).apply {
            text = "WaGo — memuat WhatsApp Web…"
            setTextColor(Color.parseColor("#E9EDEF"))
            textSize = 18f
            gravity = Gravity.CENTER
        }
        veil.addView(
            veilText,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )
        veil.setOnClickListener {
            if (!blurAcked) webView?.reload()
        }
        root.addView(
            veil,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
    }

    private fun showVeil(message: String) {
        veilText.text = message
        veil.visibility = View.VISIBLE
        veil.bringToFront()
        panel.bringToFront()
        eyeButton.bringToFront()
    }

    // ----- floating WaGo button (Boss request, v0.1.5 candidate) -----
    // The WaGo master icon itself, frameless: no plate, outline, border
    // or shadow frame, transparent background. Drag anywhere; on release
    // it snaps to the nearest left/right edge. Position (edge + y
    // fraction) persists. Tap opens the blur panel anchored to that
    // side; long-press resets to the default corner. The icon is always
    // the verbatim full-colour WaGo icon (Boss v0.1.6: no grayscale, no
    // dimming, no idle fade — colour must match the WaGo icon); blur
    // on/off state is shown in the panel, not on the icon.

    private fun dp(v: Float): Int = (v * resources.displayMetrics.density).toInt()

    private fun eyeEdgeRight(): Boolean = prefs.getBoolean("eye_edge_right", true)

    private fun eyeYFrac(): Float =
        prefs.getFloat("eye_y_frac", 0.88f).coerceIn(0f, 1f)

    private fun buildEyeButton() {
        eyeButton = ImageButton(this).apply {
            setImageResource(R.drawable.wago_floating)
            background = null
            setPadding(dp(2f), dp(2f), dp(2f), dp(2f))
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "Privacy blur"
            visibility = View.INVISIBLE // until first positionEye()
        }
        val lp = FrameLayout.LayoutParams(dp(FLOAT_SIZE_DP), dp(FLOAT_SIZE_DP), Gravity.TOP or Gravity.START)
        root.addView(eyeButton, lp)
        installEyeTouch()
    }

    private fun applyEyeAppearance() {
        // Always verbatim full colour, full opacity (Boss v0.1.6).
        eyeButton.colorFilter = null
        eyeButton.alpha = 1f
        eyeButton.contentDescription =
            if (setting("enabled")) "Privacy blur on" else "Privacy blur off"
    }

    private fun updateEyeIcon() = applyEyeAppearance()

    /** Place the button from persisted edge + y-fraction, clamped. */
    private fun positionEye() {
        if (root.width == 0 || root.height == 0) return
        val size = dp(FLOAT_SIZE_DP)
        val edge = dp(10f)
        val safe = dp(10f)
        val lp = eyeButton.layoutParams as FrameLayout.LayoutParams
        lp.leftMargin = if (eyeEdgeRight()) root.width - size - edge else edge
        val usable = (root.height - size - safe * 2).coerceAtLeast(0)
        lp.topMargin = safe + (eyeYFrac() * usable).toInt()
        eyeButton.layoutParams = lp
        eyeButton.visibility = View.VISIBLE
    }

    private fun persistEyePosition() {
        val size = dp(FLOAT_SIZE_DP)
        val safe = dp(10f)
        val lp = eyeButton.layoutParams as FrameLayout.LayoutParams
        val usable = (root.height - size - safe * 2).coerceAtLeast(1)
        val frac = ((lp.topMargin - safe).toFloat() / usable).coerceIn(0f, 1f)
        val right = lp.leftMargin + size / 2 >= root.width / 2
        prefs.edit()
            .putBoolean("eye_edge_right", right)
            .putFloat("eye_y_frac", frac)
            .apply()
    }

    private fun snapEyeToEdge() {
        val size = dp(FLOAT_SIZE_DP)
        val edge = dp(10f)
        val lp = eyeButton.layoutParams as FrameLayout.LayoutParams
        val target = if (lp.leftMargin + size / 2 >= root.width / 2) {
            root.width - size - edge
        } else {
            edge
        }
        eyeSnapAnimator?.cancel()
        eyeSnapAnimator = ValueAnimator.ofInt(lp.leftMargin, target).apply {
            duration = 220
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val p = eyeButton.layoutParams as FrameLayout.LayoutParams
                p.leftMargin = anim.animatedValue as Int
                eyeButton.layoutParams = p
            }
            start()
        }
        persistEyePosition()
    }

    private fun resetEyePosition() {
        prefs.edit()
            .putBoolean("eye_edge_right", true)
            .putFloat("eye_y_frac", 0.88f)
            .apply()
        eyeSnapAnimator?.cancel()
        val lp = eyeButton.layoutParams as FrameLayout.LayoutParams
        val size = dp(FLOAT_SIZE_DP)
        val targetX = root.width - size - dp(10f)
        val usable = (root.height - size - dp(20f)).coerceAtLeast(0)
        val targetY = dp(10f) + (0.88f * usable).toInt()
        val startX = lp.leftMargin
        val startY = lp.topMargin
        eyeSnapAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 260
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                val p = eyeButton.layoutParams as FrameLayout.LayoutParams
                p.leftMargin = startX + ((targetX - startX) * f).toInt()
                p.topMargin = startY + ((targetY - startY) * f).toInt()
                eyeButton.layoutParams = p
            }
            start()
        }
        Toast.makeText(this, "Posisi tombol WaGo direset", Toast.LENGTH_SHORT).show()
    }

    private fun togglePanel() {
        if (panel.visibility == View.VISIBLE) {
            panel.visibility = View.GONE
        } else {
            positionPanel()
            panel.visibility = View.VISIBLE
            panel.bringToFront()
            eyeButton.bringToFront() // icon stays visible above panel
        }
    }

    private fun installEyeTouch() {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var startLeft = 0
        var startTop = 0
        var longPressed = false
        val longPressRunnable = Runnable {
            if (!eyeDragging) {
                longPressed = true
                eyeButton.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                if (panel.visibility == View.VISIBLE) panel.visibility = View.GONE
                resetEyePosition()
            }
        }
        eyeButton.setOnTouchListener { _, event ->
            val size = dp(FLOAT_SIZE_DP)
            val lp = eyeButton.layoutParams as FrameLayout.LayoutParams
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    eyeSnapAnimator?.cancel()
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startLeft = lp.leftMargin
                    startTop = lp.topMargin
                    eyeDragging = false
                    longPressed = false
                    eyeHandler.postDelayed(longPressRunnable, 550)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!eyeDragging &&
                        kotlin.math.hypot(dx, dy) > slop
                    ) {
                        eyeDragging = true
                        eyeHandler.removeCallbacks(longPressRunnable)
                        if (panel.visibility == View.VISIBLE) {
                            panel.visibility = View.GONE
                        }
                    }
                    if (eyeDragging) {
                        lp.leftMargin = (startLeft + dx.toInt())
                            .coerceIn(0, (root.width - size).coerceAtLeast(0))
                        lp.topMargin = (startTop + dy.toInt())
                            .coerceIn(dp(4f), (root.height - size - dp(4f)).coerceAtLeast(dp(4f)))
                        eyeButton.layoutParams = lp
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    eyeHandler.removeCallbacks(longPressRunnable)
                    when {
                        longPressed -> Unit
                        eyeDragging -> snapEyeToEdge()
                        event.actionMasked == MotionEvent.ACTION_UP -> togglePanel()
                    }
                    eyeDragging = false
                    true
                }
                else -> false
            }
        }
    }

    /**
     * Panel popup anchored above or below the floating icon, whichever
     * side has more room (Boss v0.1.6), with a gap so the icon is never
     * covered. Height is capped to the space on the chosen side; the
     * panel's middle ScrollView absorbs any overflow while header and
     * update footer stay pinned. Horizontally the panel edge aligns
     * with the icon's edge side, clamped inside the screen margins.
     */
    private fun positionPanel() {
        if (root.width == 0 || root.height == 0) return
        val margin = dp(10f)
        val gap = dp(8f)
        val size = dp(FLOAT_SIZE_DP)
        val eyeLp = eyeButton.layoutParams as FrameLayout.LayoutParams
        val iconTop = eyeLp.topMargin
        val iconBottom = iconTop + size
        val spaceAbove = iconTop - gap - margin
        val spaceBelow = root.height - iconBottom - gap - margin
        val above = spaceAbove > spaceBelow
        val available = (if (above) spaceAbove else spaceBelow).coerceAtLeast(1)
        val width = minOf(dp(320f), root.width - margin * 2)
        val height = minOf(dp(640f), available)
        val lp = panel.layoutParams as FrameLayout.LayoutParams
        lp.width = width
        lp.height = height
        lp.leftMargin = if (eyeEdgeRight()) {
            (eyeLp.leftMargin + size - width)
                .coerceIn(margin, (root.width - width - margin).coerceAtLeast(margin))
        } else {
            eyeLp.leftMargin
                .coerceIn(margin, (root.width - width - margin).coerceAtLeast(margin))
        }
        lp.topMargin = if (above) iconTop - gap - height else iconBottom + gap
        panel.layoutParams = lp
    }

    private fun buildPanel() {
        val density = resources.displayMetrics.density
        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#1F2C34", 16f)
            setPadding((20 * density).toInt(), (16 * density).toInt(), (20 * density).toInt(), (16 * density).toInt())
            visibility = View.GONE
            elevation = 12f
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        header.addView(ImageView(this).apply {
            setImageResource(R.drawable.clipboard)
            layoutParams = LinearLayout.LayoutParams((36 * density).toInt(), (36 * density).toInt())
        })
        header.addView(TextView(this).apply {
            text = "  Privacy blur"
            setTextColor(Color.parseColor("#E9EDEF"))
            textSize = 18f
        })
        panel.addView(header)

        // Scrollable middle: toggles + diagnostics. Header above and the
        // update footer below stay pinned, so "Check for update" can never
        // be clipped off-screen when the content is taller than the panel
        // (v0.1.2 bug: diagnostics pushed the footer past the panel height
        // and LinearLayout silently clipped the last children).
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        panel.addView(ScrollView(this).apply {
            isFillViewport = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            addView(content)
        })

        for ((key, label) in CATEGORIES) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (6 * density).toInt(), 0, (6 * density).toInt())
            }
            row.addView(TextView(this).apply {
                text = label
                setTextColor(Color.parseColor("#E9EDEF"))
                textSize = 16f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(Switch(this).apply {
                isChecked = setting(key)
                setOnCheckedChangeListener { _, checked ->
                    prefs.edit().putBoolean(key, checked).apply()
                    applySettingsToPage()
                }
            })
            content.addView(row)
        }
        content.addView(TextView(this).apply {
            text = "Tekan-tahan elemen untuk mengintip. Lepas = tertutup lagi.\n" +
                "Ikon WaGo bisa digeser; lepas = menempel ke tepi. " +
                "Tekan-lama ikon = posisi awal."
            setTextColor(Color.parseColor("#8696A0"))
            textSize = 12f
            setPadding(0, (8 * density).toInt(), 0, 0)
        })

        // ----- diagnostics: button only, details live in a popup so the
        // panel stays compact (Boss request, v0.1.4 candidate) -----
        content.addView(View(this).apply {
            setBackgroundColor(Color.parseColor("#2A3942"))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (1 * density).toInt()
            ).apply { topMargin = (12 * density).toInt() }
        })
        content.addView(Button(this).apply {
            text = "Diagnostics"
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (10 * density).toInt() }
            setOnClickListener { showDiagnosticsDialog() }
        })

        // ----- update footer (manual check only) -----
        panel.addView(View(this).apply {
            setBackgroundColor(Color.parseColor("#2A3942"))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (1 * density).toInt()
            ).apply { topMargin = (12 * density).toInt() }
        })
        panel.addView(TextView(this).apply {
            text = "WaGo v${currentVersion()}"
            setTextColor(Color.parseColor("#E9EDEF"))
            textSize = 14f
            setPadding(0, (10 * density).toInt(), 0, 0)
        })
        updateStatus = TextView(this).apply {
            text = "Update dicek manual dari GitHub Releases."
            setTextColor(Color.parseColor("#8696A0"))
            textSize = 12f
            setPadding(0, (4 * density).toInt(), 0, (8 * density).toInt())
        }
        panel.addView(updateStatus)
        updateButton = Button(this).apply {
            text = "Check for update"
            setOnClickListener { checkForUpdate() }
        }
        panel.addView(updateButton)
        installButton = Button(this).apply {
            text = "Download & install"
            visibility = View.GONE
            setOnClickListener { downloadAndInstall() }
        }
        panel.addView(installButton)

        // Absolute position, set by positionPanel() when opened: popup
        // above/below the floating icon (larger side), height capped to
        // that side's space; header + pinned update footer always fit,
        // the middle ScrollView scrolls any overflow.
        val lp = FrameLayout.LayoutParams(
            (320 * density).toInt(),
            (640 * density).toInt(),
            Gravity.TOP or Gravity.START
        )
        root.addView(panel, lp)
    }

    // ---------- diagnostics ----------

    /** Diagnostics popup: panel stays compact, details on demand. */
    private fun showDiagnosticsDialog() {
        val density = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * density).toInt(), (12 * density).toInt(),
                (20 * density).toInt(), (4 * density).toInt())
        }
        diagText = TextView(this).apply {
            text = diagSummary()
            textSize = 12f
            setTextIsSelectable(true)
            setPadding(0, 0, 0, (8 * density).toInt())
        }
        box.addView(ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                minOf((360 * density).toInt(),
                    resources.displayMetrics.heightPixels / 2)
            )
            addView(diagText)
        })
        box.addView(Button(this).apply {
            text = "Reload"
            setOnClickListener { webView?.reload() }
        })
        box.addView(Button(this).apply {
            text = "Clear cache & reload"
            setOnClickListener {
                // Cache only: session/IndexedDB/cookies are NOT cleared.
                webView?.clearCache(true)
                diag("Cache dibersihkan manual, reload")
                webView?.reload()
            }
        })
        box.addView(Button(this).apply {
            text = "Copy diagnostics"
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE)
                    as android.content.ClipboardManager
                cm.setPrimaryClip(
                    android.content.ClipData.newPlainText("WaGo diagnostics", diagSummary())
                )
                toast("Diagnostics tersalin")
            }
        })
        AlertDialog.Builder(this)
            .setTitle("Diagnostics")
            .setView(box)
            .setPositiveButton("Close", null)
            .show()
    }

    private fun diag(msg: String) {
        val line = msg.take(300)
        synchronized(diagLog) {
            diagLog.addLast(line)
            while (diagLog.size > 30) diagLog.removeFirst()
        }
        runOnUiThread {
            if (::diagText.isInitialized) diagText.text = diagSummary()
        }
    }

    private fun diagSummary(): String {
        val wvPkg = if (Build.VERSION.SDK_INT >= 26) {
            try {
                WebView.getCurrentWebViewPackage()?.let {
                    "${it.packageName} ${it.versionName}"
                } ?: "?"
            } catch (e: Exception) {
                "?"
            }
        } else "?"
        val errs = synchronized(diagLog) {
            if (diagLog.isEmpty()) "(belum ada error tercatat)"
            else diagLog.joinToString("\n")
        }
        // Sum PSS across all processes of this uid (app + WebView renderer),
        // so the number Boss reads is the real footprint, not just the shell.
        val pssMb = try {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val pids = am.runningAppProcesses
                ?.filter { it.uid == Process.myUid() }
                ?.map { it.pid }?.toIntArray()
                ?: intArrayOf(Process.myPid())
            val infos = am.getProcessMemoryInfo(pids)
            if (infos.isNotEmpty()) infos.sumOf { it.totalPss } / 1024 else -1
        } catch (e: Exception) {
            -1
        }
        val memLine = if (pssMb >= 0) "Memori app (PSS): $pssMb MB" else "Memori app (PSS): ?"
        return "WebView: $wvPkg\nUA: ${desktopUa(this)}\n" +
            "$memLine\n" +
            "Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) ${Build.MODEL}\n" +
            "Errors:\n$errs"
    }

    // ---------- in-app update (GitHub Releases, manual check) ----------

    private fun currentVersion(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "0.0.0"
    } catch (e: Exception) {
        "0.0.0"
    }

    /** "v0.1.1-spike" -> [0,1,1]; non-numeric suffixes ignored. */
    private fun versionParts(v: String): List<Int> =
        v.trim().removePrefix("v").substringBefore("-").split(".")
            .map { it.filter { c -> c.isDigit() }.toIntOrNull() ?: 0 }

    private fun isNewer(remote: String, local: String): Boolean {
        val r = versionParts(remote)
        val l = versionParts(local)
        for (i in 0 until maxOf(r.size, l.size)) {
            val rv = r.getOrElse(i) { 0 }
            val lv = l.getOrElse(i) { 0 }
            if (rv != lv) return rv > lv
        }
        return false
    }

    private fun setUpdateStatus(msg: String) {
        runOnUiThread { updateStatus.text = msg }
    }

    private fun checkForUpdate() {
        if (updateBusy) return
        updateBusy = true
        updateButton.isEnabled = false
        installButton.visibility = View.GONE
        setUpdateStatus("Mengecek update…")
        Thread {
            try {
                val conn = URL(UPDATE_API).openConnection() as HttpURLConnection
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                conn.setRequestProperty("User-Agent", "WaGo")
                conn.connectTimeout = 15000
                conn.readTimeout = 15000
                if (conn.responseCode != 200) throw Exception("HTTP ${conn.responseCode}")
                val json = JSONObject(conn.inputStream.bufferedReader().readText())
                val tag = json.optString("tag_name")
                val notes = json.optString("body").trim()
                var apkUrl: String? = null
                var apkName: String? = null
                val assets = json.optJSONArray("assets")
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val a = assets.getJSONObject(i)
                        val name = a.optString("name")
                        if (name.endsWith(".apk")) {
                            apkName = name
                            apkUrl = a.optString("browser_download_url")
                            break
                        }
                    }
                }
                runOnUiThread {
                    updateBusy = false
                    updateButton.isEnabled = true
                    when {
                        tag.isBlank() || apkUrl.isNullOrBlank() ->
                            updateStatus.text = "Release terbaru tidak punya APK."
                        isNewer(tag, currentVersion()) -> {
                            pendingUpdateUrl = apkUrl
                            pendingUpdateName = apkName
                            downloadedApk = null
                            val snippet = notes.take(280)
                            updateStatus.text =
                                "Versi baru $tag tersedia (sekarang v${currentVersion()})." +
                                    if (snippet.isNotBlank()) "\n$snippet" else ""
                            installButton.text = "Download & install"
                            installButton.visibility = View.VISIBLE
                        }
                        else ->
                            updateStatus.text = "Sudah versi terbaru (v${currentVersion()})."
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    updateBusy = false
                    updateButton.isEnabled = true
                    updateStatus.text = "Cek update gagal: ${e.message}"
                    toast("Cek update gagal: ${e.message}")
                }
            }
        }.start()
    }

    private fun downloadAndInstall() {
        downloadedApk?.let {
            if (it.exists()) {
                launchInstaller(it)
                return
            }
        }
        val url = pendingUpdateUrl ?: return
        val name = pendingUpdateName ?: "WaGo-update.apk"
        if (updateBusy) return
        updateBusy = true
        installButton.isEnabled = false
        setUpdateStatus("Mengunduh $name…")
        Thread {
            try {
                val dir = File(cacheDir, "updates").apply { mkdirs() }
                val out = File(dir, File(name).name)
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.setRequestProperty("User-Agent", "WaGo")
                conn.instanceFollowRedirects = true
                conn.connectTimeout = 15000
                conn.readTimeout = 30000
                if (conn.responseCode != 200) throw Exception("HTTP ${conn.responseCode}")
                val total = conn.contentLengthLong
                conn.inputStream.use { input ->
                    FileOutputStream(out).use { output ->
                        val buf = ByteArray(64 * 1024)
                        var done = 0L
                        var lastPct = -1
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            output.write(buf, 0, n)
                            done += n
                            if (total > 0) {
                                val pct = (done * 100 / total).toInt()
                                if (pct != lastPct) {
                                    lastPct = pct
                                    setUpdateStatus("Mengunduh $name… $pct%")
                                }
                            }
                        }
                    }
                }
                runOnUiThread {
                    updateBusy = false
                    installButton.isEnabled = true
                    downloadedApk = out
                    installButton.text = "Install update"
                    updateStatus.text = "Unduhan selesai. Ketuk Install update."
                    launchInstaller(out)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    updateBusy = false
                    installButton.isEnabled = true
                    updateStatus.text = "Unduh update gagal: ${e.message}"
                    toast("Unduh update gagal: ${e.message}")
                }
            }
        }.start()
    }

    private fun launchInstaller(apk: File) {
        if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
            updateStatus.text =
                "Izinkan WaGo memasang aplikasi, lalu ketuk Install update lagi."
            toast("Izinkan \"Install unknown apps\" untuk WaGo dulu")
            try {
                startActivity(
                    Intent(
                        android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (e: Exception) {
                toast("Buka Settings > Install unknown apps > WaGo")
            }
            return
        }
        val uri = Uri.parse("content://com.boss.wagopad.fileprovider/${apk.name}")
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            startActivity(intent)
        } catch (e: Exception) {
            updateStatus.text = "Installer gagal dibuka: ${e.message}"
            toast("Installer gagal dibuka: ${e.message}")
        }
    }

    // ---------- lifecycle / results ----------

    override fun onResume() {
        super.onResume()
        activityResumed = true
        webView?.onResume()
    }

    override fun onPause() {
        activityResumed = false
        CookieManager.getInstance().flush()
        // Do not pause WebView timers: keeps socket/notif shim alive longer.
        super.onPause()
    }

    override fun onDestroy() {
        webView?.destroy()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            panel.visibility == View.VISIBLE -> panel.visibility = View.GONE
            webView?.canGoBack() == true -> webView?.goBack()
            else -> super.onBackPressed()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_FILE) {
            val uris: Array<Uri>? = if (resultCode == RESULT_OK && data != null) {
                val clip = data.clipData
                when {
                    clip != null -> Array(clip.itemCount) { clip.getItemAt(it).uri }
                    data.data != null -> arrayOf(data.data!!)
                    else -> null
                }
            } else null
            fileCallback?.onReceiveValue(uris)
            fileCallback = null
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMS) {
            val req = pendingPermission
            pendingPermission = null
            if (req != null) {
                if (grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
                    req.grant(req.resources)
                } else {
                    req.deny()
                    toast("Izin mic/kamera ditolak")
                }
            }
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
