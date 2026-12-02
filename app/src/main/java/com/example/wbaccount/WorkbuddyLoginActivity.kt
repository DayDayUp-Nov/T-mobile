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
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import java.util.concurrent.atomic.AtomicBoolean

/**
 * WorkBuddy 账号「页面内登录」：不依赖另一端（桌面客户端 / 手机 App）已经登录。
 *
 * 依据（2026-12-02 对官方登录页取证，均为可验证事实）：
 * - POST https://copilot.tencent.com/v2/plugin/auth/state?platform=workbuddy 返回的 authUrl 为
 *   https://www.workbuddy.cn/login?platform=workbuddy&state=...；实测未登录态 GET 该 URL 返回
 *   HTTP 200 的完整登录页（22,262 字节 SPA），支持微信扫码 / 手机号 / QQ / 企业微信等登录方式。
 * - 登录页 JS（assets.workbuddy.cn/web/login/.../assets/index-BKz7lg63.js）中，
 *   platform=workbuddy 被判定为 externalOwner / originClient="desktop"，且 i18n 含
 *   loginSuccess.returnToWorkBuddy「请返回 WorkBuddy 继续」。说明该页就是给外部客户端授权用的：
 *   用户在页面内完成登录后，服务端把 state 与账号绑定。
 * - 随后 GET /v2/plugin/auth/token?state=... 与 /v2/plugin/login/account?state=...
 *   即可取得 accessToken / uid / nickname / domain。凭据只认 state，不从 WebView 提取 Cookie。
 * - 未授权 state 实测返回 code=11217「login ing...」，由 LoginPending 处理；终态拒绝码
 *   12005/11212/11216 由 LoginFatal 处理，重试无效。
 *
 * 因此本页只负责展示官方登录页并提供「立即获取账号」入口，凭据一律由
 * OAuthClient.pollLogin(state) 取得。任何一步失败都如实提示，不伪造账号信息。
 */
class WorkbuddyLoginActivity : Activity() {

    companion object {
        const val EXTRA_STATE = "state"
        const val EXTRA_AUTH_URL = "auth_url"
        const val EXTRA_UID = "uid"
        const val EXTRA_NICKNAME = "nickname"
        const val EXTRA_DOMAIN = "domain"
        const val EXTRA_ACCESS_TOKEN = "access_token"
    }

    private lateinit var webView: WebView
    private lateinit var progress: ProgressBar
    private lateinit var tvStatus: TextView
    private lateinit var btnDone: Button
    private val finished = AtomicBoolean(false)
    private var state: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        window.statusBarColor = Color.TRANSPARENT
        setContentView(buildUi())

        state = intent?.getStringExtra(EXTRA_STATE).orEmpty()
        val authUrl = intent?.getStringExtra(EXTRA_AUTH_URL).orEmpty()
        if (state.isBlank() || authUrl.isBlank()) {
            tvStatus.text = "缺少授权参数，请返回后重新点「添加账号」"
            btnDone.isEnabled = false
            return
        }
        webView.loadUrl(authUrl)
        startAutoPoll()
    }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.WHITE)
        }

        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(8))
        }
        head.addView(TextView(this).apply {
            text = "WorkBuddy 页面内登录"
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
            text = "正在打开官方登录页…"
            textSize = 12f
            setTextColor(Color.rgb(138, 147, 166))
            setPadding(dp(16), 0, dp(16), dp(4))
        }
        root.addView(tvStatus)

        root.addView(TextView(this).apply {
            text = "在本页面内完成登录即可，无需桌面端或另一台设备已登录。" +
                "推荐用手机号 / 邮箱验证码；微信、QQ 登录可能要求跳到外部应用。" +
                "登录成功后会自动获取账号信息。"
            textSize = 11f
            setTextColor(Color.rgb(138, 147, 166))
            setPadding(dp(16), 0, dp(16), dp(6))
        })

        progress = ProgressBar(this).apply {
            visibility = View.GONE
            setPadding(0, dp(6), 0, dp(6))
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
            setBackgroundColor(Color.WHITE)
        }
        btnDone = Button(this).apply {
            text = "立即获取账号"
            isAllCaps = false
            textSize = 13f
            setTextColor(Color.WHITE)
            background = rounded(Color.rgb(59, 130, 246), 8)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { rightMargin = dp(6) }
            setOnClickListener {
                tvStatus.text = "正在获取账号信息…"
                Thread { pollOnce(silent = false) }.start()
            }
        }
        bar.addView(btnDone)
        bar.addView(TextView(this).apply {
            text = "页面打不开？用浏览器打开"
            textSize = 12f
            setTextColor(Color.rgb(59, 130, 246))
            setPadding(dp(12), 0, 0, 0)
            setOnClickListener {
                val url = intent?.getStringExtra(EXTRA_AUTH_URL).orEmpty()
                if (url.isNotBlank()) startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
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
        settings.loadWithOverviewMode = true
        settings.useWideViewPort = true
        settings.setSupportZoom(false)
        settings.builtInZoomControls = false
        // platform=workbuddy 在官方登录页被判定为 originClient="desktop"，
        // 用桌面 Chrome UA 与之匹配，避免被当成移动端 WebView 走「不支持微信登录」分支。
        settings.userAgentString =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
        view.webViewClient = object : WebViewClient() {
            override fun onPageStarted(v: WebView, url: String, favicon: android.graphics.Bitmap?) {
                progress.visibility = View.VISIBLE
            }

            override fun onPageFinished(v: WebView, url: String) {
                progress.visibility = View.GONE
                if (!finished.get() && url.contains("signin-callback")) {
                    tvStatus.text = "页面显示登录已完成，正在获取账号信息…"
                }
            }

            override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest): Boolean {
                val host = request.url.host ?: ""
                if (isAllowedHost(host)) return false
                // 非白名单外链（例如微信 / QQ OAuth）交给系统处理。
                // 凭据只认 state，不依赖本 WebView 的 Cookie，所以跳转出去也能取到账号。
                startActivity(Intent(Intent.ACTION_VIEW, request.url))
                return true
            }

            override fun onReceivedError(
                v: WebView,
                request: WebResourceRequest,
                error: WebResourceError
            ) {
                if (request.isForMainFrame) {
                    tvStatus.text = "页面加载失败：${error.description}（可点底部「用浏览器打开」）"
                }
            }
        }
    }

    private fun isAllowedHost(host: String): Boolean {
        if (host.isBlank()) return false
        val h = host.lowercase()
        return listOf(
            "workbuddy.cn", "codebuddy.cn", "workbuddy.link", "ge.site",
            "tencent.com", "tencentcs.com", "qq.com", "weixin.qq.com",
            "wechat.com", "work.weixin.qq.com"
        ).any { h == it || h.endsWith(".$it") }
    }

    /** 后台自动轮询：用户即使不点按钮，登录完成后也会自动取到账号。 */
    private fun startAutoPoll() {
        Thread {
            var attempt = 0
            while (!finished.get() && attempt < 60) {
                attempt++
                pollOnce(silent = true)
                if (finished.get()) return@Thread
                Thread.sleep(3000)
            }
            if (!finished.get()) runOnUiThread {
                tvStatus.text = "还没检测到登录完成。请在本页面内登录后点「立即获取账号」；" +
                    "未取到账号信息时不会伪造数据。"
                btnDone.isEnabled = true
            }
        }.start()
    }

    /** @return true 表示流程已终结（成功或终态拒绝），自动轮询应停止。 */
    private fun pollOnce(silent: Boolean): Boolean {
        if (finished.get()) return true
        return try {
            val result = OAuthClient.pollLogin(state)
            if (!finished.compareAndSet(false, true)) return true
            runOnUiThread {
                val data = Intent().apply {
                    putExtra(EXTRA_UID, result.uid)
                    putExtra(EXTRA_NICKNAME, result.nickname)
                    putExtra(EXTRA_DOMAIN, result.domain)
                    putExtra(EXTRA_ACCESS_TOKEN, result.token.accessToken)
                }
                setResult(RESULT_OK, data)
                finish()
            }
            true
        } catch (e: LoginPending) {
            if (!silent) runOnUiThread { tvStatus.text = "登录确认中（${e.code}），请稍候…" }
            false
        } catch (e: LoginFatal) {
            if (!finished.compareAndSet(false, true)) return true
            runOnUiThread {
                tvStatus.text = "授权被拒绝（${e.code}）：${e.reason}；请返回重新添加账号"
                btnDone.isEnabled = false
            }
            true
        } catch (e: Exception) {
            if (!silent) runOnUiThread {
                tvStatus.text = "获取账号信息失败：${e.message ?: "未知错误"}，可稍后重试"
            }
            false
        }
    }

    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack() else super.onBackPressed()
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
