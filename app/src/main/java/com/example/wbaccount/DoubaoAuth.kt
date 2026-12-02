package com.example.wbaccount

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 豆包独立登录页：内嵌 WebView 加载豆包官网登录页，用户自行登录。
 * 与 WorkBuddy 的扫码 OAuth 完全独立——豆包是字节系账号体系，
 * 凭据是 doubao.com 会话 Cookie（sessionid），不是 Bearer token。
 *
 * 登录成功判定：CookieManager 中能取到包含 sessionid 的 Cookie 串。
 * 点「我已登录」时提取整串 Cookie 回传主界面，由 SecureStore 加密保存。
 */
class DoubaoLoginActivity : Activity() {

    private lateinit var webView: WebView
    private lateinit var progress: ProgressBar
    private lateinit var tvStatus: TextView
    private lateinit var btnDone: Button
    private var finished = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        window.statusBarColor = Color.TRANSPARENT
        setContentView(buildUi())
        // 支持外部指定目标页（「官网签到」入口复用本页加载官网，登录态 Cookie 已在）
        val target = intent?.getStringExtra("target_url")
            ?.takeIf { it.isNotBlank() } ?: "https://www.doubao.com/chat/"
        webView.loadUrl(target)
        if (intent?.hasExtra("target_url") == true) {
            tvStatus.text = "已登录态打开官网：在页面内找到「天天领额度/签到」入口点一下即可（完成不必点下方按钮）"
        }
        pollSessionCookie()
    }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }

        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(8))
        }
        head.addView(TextView(this).apply {
            text = "豆包登录"
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(29, 36, 51))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        head.addView(TextView(this).apply {
            text = "关闭"
            textSize = 13f
            setTextColor(Color.rgb(59, 130, 246))
            setPadding(dp(8), 0, dp(8), 0)
            setOnClickListener { finish() }
        })
        root.addView(head)

        tvStatus = TextView(this).apply {
            text = "正在打开豆包登录页…登录后点下方「我已登录」"
            textSize = 12f
            setTextColor(Color.rgb(138, 147, 166))
            setPadding(dp(16), 0, dp(16), dp(4))
        }
        root.addView(tvStatus)

        progress = ProgressBar(this).apply {
            visibility = View.GONE
            setPadding(0, dp(8), 0, dp(8))
        }
        root.addView(progress)

        webView = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        root.addView(webView)
        setupWebView(webView)

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(16), dp(10), dp(16), dp(12))
            setBackgroundColor(Color.rgb(255, 255, 255))
        }
        btnDone = Button(this).apply {
            text = "我已登录"
            isAllCaps = false
            textSize = 13f
            setTextColor(Color.WHITE)
            background = rounded(Color.rgb(59, 130, 246), 8)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) }
            setOnClickListener { confirmLogin() }
        }
        bar.addView(btnDone)
        bar.addView(TextView(this).apply {
            text = "登录失败或页面打不开？点此用浏览器打开"
            textSize = 12f
            setTextColor(Color.rgb(59, 130, 246))
            setPadding(dp(12), 0, 0, 0)
            setOnClickListener {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.doubao.com/chat/")))
            }
        })
        root.addView(bar)

        return root
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView(view: WebView) {
        val settings = view.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.loadWithOverviewMode = true
        settings.useWideViewPort = true
        settings.setSupportZoom(false)
        settings.builtInZoomControls = false
        // 豆包官网对 Android WebView 默认 UA 有环境风控（会出「请在浏览器打开」类拦截页）。
        // 伪装成桌面 Chrome，与 DoubaoClient 签到请求的 UA 保持一致。
        settings.userAgentString =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
        view.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                progress.visibility = View.VISIBLE
                // 豆包 Web 环境检测会看 navigator 指纹（platform/plugins/webdriver 等），
                // WebView 与桌面 Chrome 的差异会被判为异常环境。尽早伪装。
                injectDesktopFingerprint(view)
            }

            override fun onPageFinished(view: WebView, url: String) {
                progress.visibility = View.GONE
                injectDesktopFingerprint(view)
                pollSessionCookie()
            }

            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest
            ): Boolean {
                val host = request.url.host ?: ""
                // 只允许豆包域名内跳转，避免被引导到外部应用
                if (host.endsWith("doubao.com") || host.endsWith("bytedance.com") || host.endsWith("snssdk.com")) {
                    return false
                }
                startActivity(Intent(Intent.ACTION_VIEW, request.url))
                return true
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError
            ) {
                if (request.isForMainFrame) {
                    tvStatus.text = "页面加载失败：${error.description}（可点底部「用浏览器打开」）"
                }
            }
        }
    }

    /** 伪装桌面 Chrome 的 navigator 环境指纹（豆包 Web 端环境检测用）。幂等可重复注入。 */
    private fun injectDesktopFingerprint(view: WebView) {
        val js = """
            (function(){
              try {
                Object.defineProperty(navigator, 'platform', {get: function(){ return 'Win32'; }});
                Object.defineProperty(navigator, 'plugins', {get: function(){ return [1,2,3,4,5]; }});
                Object.defineProperty(navigator, 'languages', {get: function(){ return ['zh-CN','zh','en']; }});
                Object.defineProperty(navigator, 'webdriver', {get: function(){ return undefined; }});
                if (!window.chrome) { window.chrome = { runtime: {} }; }
              } catch(e) {}
            })()
        """.trimIndent()
        runOnUiThread { view.evaluateJavascript(js, null) }
    }

    /** 轮询检测 sessionid Cookie：一旦出现就启用「我已登录」，不自动跳转。 */
    private fun pollSessionCookie() {
        Thread {
            var attempts = 0
            while (!finished && attempts < 120) {
                attempts++
                try {
                    val cookie = CookieManager.getInstance().getCookie("https://www.doubao.com/") ?: ""
                    if (cookie.contains("sessionid=")) {
                        runOnUiThread {
                            btnDone.isEnabled = true
                            tvStatus.text = "检测到登录态，点「我已登录」完成"
                        }
                        return@Thread
                    }
                } catch (_: Exception) {
                }
                Thread.sleep(3000)
            }
        }.start()
    }

    private fun confirmLogin() {
        if (finished) return
        btnDone.isEnabled = false
        tvStatus.text = "正在提取登录态…"
        Thread {
            try {
                val cookie = CookieManager.getInstance().getCookie("https://www.doubao.com/") ?: ""
                val hasSession = cookie.contains("sessionid=")
                if (!hasSession || cookie.isBlank()) {
                    runOnUiThread {
                        finished = false
                        btnDone.isEnabled = true
                        tvStatus.text = "未检测到登录态：请在页面内完成登录后重试"
                    }
                    return@Thread
                }
                finished = true
                val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
                runOnUiThread {
                    val intent = Intent().apply {
                        putExtra("cookie", cookie)
                        putExtra("loggedAt", ts)
                    }
                    setResult(RESULT_OK, intent)
                    finish()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    btnDone.isEnabled = true
                    tvStatus.text = "提取失败：${e.message ?: "未知错误"}"
                }
            }
        }.start()
    }

    override fun onBackPressed() {
        if (webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && webView.canGoBack()) {
            webView.goBack()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radius: Int) =
        android.graphics.drawable.GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
        }
}
