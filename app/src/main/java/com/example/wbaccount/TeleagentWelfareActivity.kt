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
import org.json.JSONObject

/**
 * 电信 TeleAgent「福利社」页签到（官网页面版）。
 *
 * ## 为什么需要这个页
 *
 * 官网 taweb.js 取证：福利社入口是
 *   `window.open(window.location.origin + "/meter/teleagent/user/portal/star-welfare", "_blank")`
 * 即**签到活动页在官网 Web 端是存在的**，路径固定。而 App 侧直调
 * `checkTask?type=daily_login` 属于非公开接口，官网可能随时改版；
 * 让用户在自己已登录的官网会话里点一次「立即签到」是最稳的兜底。
 *
 * ## 登录态
 *
 * TeleAgent 的 token 在 Cookie `operationToken` 里，而 App 内的 WebView 与
 * TeleagentLoginActivity 共用同一个 CookieManager——所以用户此前在
 * TeleagentLoginActivity 登录过，官网会话（含 operationToken）就已在 WebView 里，
 * 这里打开福利社页天然是已登录状态。
 *
 * 与豆包签到页一样：签到动作由**页面自己的官方前端**完成，App 不伪造任何风控参数；
 * App 只做「找按钮 → 点一下 → 读回显」。
 */
class TeleagentWelfareActivity : Activity() {

    private lateinit var webView: WebView
    private lateinit var progress: ProgressBar
    private lateinit var tvStatus: TextView
    private lateinit var btnAction: Button

    private var clicked = false
    private var finished = false
    private var pageReady = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        window.statusBarColor = Color.TRANSPARENT
        setContentView(buildUi())
        webView.loadUrl(WELFARE_URL)
        startStateWatcher()
    }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(8))
        }
        head.addView(TextView(this).apply {
            text = "电信福利社签到"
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
            text = "正在打开电信福利社页面…"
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
        btnAction = Button(this).apply {
            text = "重新加载页面"
            isAllCaps = false
            textSize = 13f
            setTextColor(Color.WHITE)
            background = rounded(Color.rgb(59, 130, 246), 8)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) }
            setOnClickListener {
                clicked = false
                pageReady = false
                webView.loadUrl(WELFARE_URL)
                setStatus("正在重新加载福利社页面…")
            }
        }
        bar.addView(btnAction)
        bar.addView(TextView(this).apply {
            text = "用浏览器打开"
            textSize = 12f
            setTextColor(Color.rgb(59, 130, 246))
            setPadding(dp(12), 0, dp(12), 0)
            setOnClickListener {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(WELFARE_URL)))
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
        settings.setSupportZoom(false)
        settings.builtInZoomControls = false
        settings.loadWithOverviewMode = true
        settings.useWideViewPort = true
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
        view.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                progress.visibility = View.VISIBLE
            }

            override fun onPageFinished(view: WebView, url: String) {
                progress.visibility = View.GONE
                pageReady = true
                setStatus("福利社页面已加载，正在识别签到按钮…")
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val host = request.url.host ?: ""
                if (host.endsWith("teleai.com.cn") || host.endsWith("chinatelecom.com.cn") ||
                    host.endsWith("189.cn")
                ) {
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
                    setStatus("页面加载失败：${error.description}（可点底部「用浏览器打开」）")
                }
            }
        }
    }

    private fun startStateWatcher() {
        Thread {
            var attempts = 0
            while (!finished && attempts < 60) {
                attempts++
                Thread.sleep(1500)
                if (!pageReady || finished) continue

                val probe = evaluate(PROBE_JS)
                val text = probe.optString("text", "")
                if (probe.optBoolean("looksClaimed", false)) {
                    finishWith(true, "今日已签到", parseDays(text))
                    return@Thread
                }

                if (!clicked) {
                    val found = evaluate(FIND_BUTTON_JS)
                    if (found.optBoolean("found", false)) {
                        clicked = true
                        val label = found.optString("text", "")
                        setStatus("找到签到按钮「$label」，正在点击…")
                        val res = evaluate(CLICK_JS)
                        if (res.optBoolean("ok", false)) {
                            setStatus("已点击「${res.optString("text", label)}」，等待页面回执…")
                        } else {
                            setStatus("点击失败：${res.optString("reason", "未知")}")
                        }
                    } else if (attempts > 12) {
                        setStatus("未在福利社页面找到签到按钮。可手动在下方页面完成签到。")
                    }
                }

                if (clicked) {
                    Thread.sleep(1200)
                    val after = evaluate(PROBE_JS)
                    val txt = after.optString("text", "")
                    val ok = after.optBoolean("looksClaimed", false) || txt.contains("签到成功") ||
                        txt.contains("今日已领") || txt.contains("已领取")
                    if (ok) {
                        finishWith(true, if (txt.contains("签到成功")) "签到成功" else "今日已签到", parseDays(txt))
                        return@Thread
                    }
                    if (attempts > 20) {
                        finishWith(false, "已点击签到，但页面未回显成功提示。可在下方页面手动查看结果。", parseDays(txt))
                        return@Thread
                    }
                }
            }
            if (!finished) {
                finishWith(false, "等待福利社页面超时，请手动在页面内完成签到。")
            }
        }.start()
    }

    private fun evaluate(js: String): JSONObject {
        val latch = java.util.concurrent.CountDownLatch(1)
        var raw: String? = null
        runOnUiThread {
            webView.evaluateJavascript(js) { value ->
                raw = value
                latch.countDown()
            }
        }
        try {
            latch.await(8, java.util.concurrent.TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        val text = raw ?: return JSONObject()
        return try {
            JSONObject(text)
        } catch (_: Exception) {
            try {
                JSONObject(JSONObject("{\"v\":$text}").optString("v"))
            } catch (_: Exception) {
                JSONObject()
            }
        }
    }

    /**
     * 从页面文本读连续签到天数；读不到返回 -1。
     *
     * 排除营销文案「签到30天可得…」——那里的天数是活动规则不是已签天数。
     */
    private fun parseDays(text: String): Int {
        for (p in listOf(
            Regex("已?连续签到\\s*(\\d+)\\s*天"),
            Regex("已签到\\s*(\\d+)\\s*天"),
            Regex("签到\\s*(\\d+)\\s*天(?!\\s*可得)")
        )) {
            val m = p.find(text) ?: continue
            return m.groupValues[1].toIntOrNull() ?: -1
        }
        return -1
    }

    private fun setStatus(text: String) {
        runOnUiThread { tvStatus.text = text }
    }

    private fun finishWith(ok: Boolean, message: String, days: Int = -1) {
        if (finished) return
        finished = true
        val result = Intent().apply {
            putExtra("ok", ok)
            putExtra("message", message)
            putExtra("days", days)
        }
        runOnUiThread {
            setResult(if (ok) RESULT_OK else RESULT_CANCELED, result)
            finish()
        }
    }

    override fun onBackPressed() {
        if (webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    private fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radius: Int) =
        android.graphics.drawable.GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
        }

    companion object {
        /** 官网福利社（签到活动）页路径，取自官网 taweb.js 的 star-welfare 入口。 */
        private const val WELFARE_URL =
            "https://agent.teleai.com.cn/meter/teleagent/user/portal/star-welfare"

        private val PROBE_JS = """
            (function(){
              try {
                var text = (document.body && document.body.innerText) || '';
                var claimed = false;
                var marks = ['今日已签到','今日已领','已领取','签到成功','已签到'];
                for (var i=0;i<marks.length;i++){
                  if (text.indexOf(marks[i]) >= 0){ claimed = true; break; }
                }
                return { text: text.slice(0, 6000), looksClaimed: claimed };
              } catch(e) { return { text:'', looksClaimed:false }; }
            })()
        """.trimIndent()

        private val FIND_BUTTON_JS = """
            (function(){
              try {
                var nodes = document.querySelectorAll('button,[role="button"],a,span,div');
                var best = null;
                for (var i=0;i<nodes.length;i++){
                  var el = nodes[i];
                  if (!el.offsetParent && el.offsetHeight === 0) continue;
                  var t = ((el.innerText || el.textContent) || '').trim();
                  if (!t || t.length > 20) continue;
                  var isBtn = el.tagName === 'BUTTON' || el.getAttribute('role') === 'button' ||
                              el.tagName === 'A';
                  var hit = t.indexOf('立即签到') >= 0 || t.indexOf('去签到') >= 0 ||
                            t.indexOf('签到领') >= 0 || t === '签到' || t.indexOf('每日签到') >= 0;
                  if (!hit) continue;
                  if (el.disabled) continue;
                  var score = (isBtn ? 0 : 100) + t.length;
                  if (!best || score < best.score) best = { score: score, text: t };
                }
                if (!best) return { found: false, text: '' };
                return { found: true, text: best.text };
              } catch(e) { return { found: false, text: '' }; }
            })()
        """.trimIndent()

        private val CLICK_JS = """
            (function(){
              try {
                var nodes = document.querySelectorAll('button,[role="button"],a,span,div');
                var best = null;
                for (var i=0;i<nodes.length;i++){
                  var el = nodes[i];
                  if (!el.offsetParent && el.offsetHeight === 0) continue;
                  var t = ((el.innerText || el.textContent) || '').trim();
                  if (!t || t.length > 20) continue;
                  var isBtn = el.tagName === 'BUTTON' || el.getAttribute('role') === 'button' ||
                              el.tagName === 'A';
                  var hit = t.indexOf('立即签到') >= 0 || t.indexOf('去签到') >= 0 ||
                            t.indexOf('签到领') >= 0 || t === '签到' || t.indexOf('每日签到') >= 0;
                  if (!hit) continue;
                  if (el.disabled) continue;
                  var score = (isBtn ? 0 : 100) + t.length;
                  if (!best || score < best.score) best = { score: score, text: t, el: el };
                }
                if (!best) return { ok: false, reason: '未找到签到按钮' };
                try { best.el.scrollIntoView({ block: 'center' }); } catch(e) {}
                best.el.click();
                return { ok: true, text: best.text };
              } catch(e) { return { ok: false, reason: String(e) }; }
            })()
        """.trimIndent()
    }
}
