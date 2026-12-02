package com.example.wbaccount

import android.annotation.SuppressLint
import android.app.Activity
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
 * 天翼 AI TeleAgent 独立登录页：WebView 打开官网登录入口
 * （agent.teleai.com.cn/meter/teleagent-login/login），用户自行登录后点「我已登录」，
 * 用 evaluateJavascript 读取登录凭据（X-Token），回传主界面加密保存。
 *
 * ## 凭据在哪（2026-12-01 抓取官网 bundle 取证）
 * 官网源码：`const mE="operationToken"; l1=mB(Uat,{path:"/"})`（l1 是 cookie jar），
 * 取值顺序 `gB() => l1.get("operationToken") || localStorage.sso_token || localStorage.console_token`。
 * 即 **token 的真身是 Cookie `operationToken`**（值形如 `<tenant>:<JWT>`），
 * localStorage 里只有 sso_token / console_token 两个兜底键。
 * → 扫描必须遍历 document.cookie，早期版本只扫 localStorage/sessionStorage 导致永远漏检。
 *
 * 与 WorkBuddy 扫码 OAuth、也与豆包 Cookie 登录完全独立——TeleAgent 是电信账号体系，
 * 凭据是 JWT token，不是 Cookie 也不是 Bearer。
 */
class TeleagentLoginActivity : Activity() {

    /** 官网登录入口（bundle 常量 APP_PAGE / LOGIN_PAGE 的取值）。 */
    private val loginUrl = "https://agent.teleai.com.cn/meter/teleagent-login/login"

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
        webView.loadUrl(loginUrl)
        pollOperToken()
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
            text = "电信 TeleAgent 登录"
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
            text = "正在打开 TeleAgent 登录页…登录后点下方「我已登录」"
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
            // 不等自动检测：登录完成后直接点按钮手动确认（键名可能与预期不同，
            // 按钮始终可用，检测到时仅更新提示文字）
            isEnabled = true
            setOnClickListener { confirmLogin() }
        }
        bar.addView(btnDone)
        bar.addView(TextView(this).apply {
            text = "打不开？用浏览器打开"
            textSize = 12f
            setTextColor(Color.rgb(59, 130, 246))
            setPadding(dp(12), 0, 0, 0)
            setOnClickListener {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(loginUrl)))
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
                pollOperToken()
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

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
                if (request.isForMainFrame) {
                    tvStatus.text = "页面加载失败：${error.description}（可点底部「用浏览器打开」）"
                }
            }
        }
    }

    /** 轮询全量扫描 localStorage / sessionStorage / cookie：命中 token 即更新提示，不自动跳转。 */
    private fun pollOperToken() {
        Thread {
            var attempts = 0
            while (!finished && attempts < 150) {
                attempts++
                try {
                    val found = readLoginStateBlocking()
                    if (found.first != null) {
                        runOnUiThread {
                            tvStatus.text = "检测到登录态（${found.second}），点「我已登录」完成"
                        }
                        return@Thread
                    }
                } catch (_: Exception) {
                }
                Thread.sleep(2000)
            }
        }.start()
    }

    /**
     * evaluateJavascript 必须在 UI 线程执行；这里同步等待结果再返回。
     * 用 CountDownLatch 桥接后台线程与 UI 线程的回调。
     * 返回 Pair(候选 token 或 null, 来源说明)。
     *
     * 键名不写死：官网改版可能把 token 存成 operToken / token / accessToken 等，
     * 或存进 sessionStorage。这里全量扫描所有键，优先匹配：
     *   ① 值以 eyJ 开头（JWT 形态，X-Token = <tenant>:<JWT>，取含冒号的整串）
     *   ② 键名含 token/oper 的非空值
     */
    private fun readLoginStateBlocking(): Triple<String?, String, List<String>> {
        val latch = java.util.concurrent.CountDownLatch(1)
        val holder = arrayOf<String?>(null)
        runOnUiThread {
            try {
                val js = """
                    (function(){
                      try {
                        var out = {token:null, src:'', all:[], keys:[], samples:{}, url:location.href, origin:location.origin};
                        // 官网 token 的真身：Cookie operationToken（cookie jar，非 localStorage）。
                        // localStorage 只有 sso_token / console_token 两个兜底键。
                        // 站点源码：const mE="operationToken"; l1=mB(Uat,{path:"/"});
                        //   gB() => l1.get(mE) || localStorage.sso_token || localStorage.console_token
                        var PRIORITY = ['operationToken','operToken','accessToken','x-token','sso_token','console_token'];
                        var push = function(v, src){
                          if (!v) return;
                          out.keys.push(src);
                          out.samples[src] = v.length>120 ? v.slice(0,120)+'…('+v.length+')' : v;
                          if (v.indexOf('eyJ')>=0 && v.length>40) {
                            out.all.push({v:v, src:src});
                          }
                        };
                        // ① Cookie：逐对解析，官网优先键排前面
                        var cookiePairs = [];
                        try {
                          var raw = document.cookie || '';
                          raw.split(';').forEach(function(part){
                            var i = part.indexOf('=');
                            if (i<=0) return;
                            var k = part.slice(0,i).trim();
                            var v = part.slice(i+1).trim();
                            if (!k || !v) return;
                            try { v = decodeURIComponent(v); } catch(e) {}
                            cookiePairs.push({k:k, v:v});
                          });
                        } catch(e) {}
                        cookiePairs.sort(function(a,b){
                          var ia = PRIORITY.indexOf(a.k), ib = PRIORITY.indexOf(b.k);
                          if (ia<0) ia=99; if (ib<0) ib=99;
                          return ia-ib;
                        });
                        cookiePairs.forEach(function(p){ push(p.v, 'ck:'+p.k); });
                        // ② localStorage / sessionStorage（官网兜底键也在此）
                        var grab = function(store, name){
                          for (var i=0;i<store.length;i++){
                            var k = store.key(i); var v = store.getItem(k) || '';
                            push(v, name+':'+k);
                          }
                        };
                        grab(localStorage,'ls'); grab(sessionStorage,'ss');
                        // ③ 选取：官网优先键命中 → 带租户前缀 → 首个候选
                        for (var pi=0; pi<PRIORITY.length; pi++) {
                          for (var ai=0; ai<out.all.length; ai++) {
                            if (out.all[ai].src === 'ck:'+PRIORITY[pi]) { out.token = out.all[ai].v; out.src = out.all[ai].src; break; }
                          }
                          if (out.token) break;
                        }
                        if (!out.token) {
                          for (var bi=0; bi<out.all.length; bi++) {
                            var bv = out.all[bi].v;
                            if (bv.indexOf(':')>0 && bv.indexOf('eyJ')>0) { out.token = bv; out.src = out.all[bi].src; break; }
                          }
                        }
                        if (!out.token && out.all.length>0) { out.token = out.all[0].v; out.src = out.all[0].src; }
                        return JSON.stringify(out);
                      } catch(e) { return JSON.stringify({err:String(e)}); }
                    })()
                """.trimIndent()
                webView.evaluateJavascript(js) { result ->
                    holder[0] = result
                    latch.countDown()
                }
            } catch (e: Exception) {
                holder[0] = null
                latch.countDown()
            }
        }
        try {
            latch.await(6, java.util.concurrent.TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            return Triple(null, "", emptyList())
        }
        return parseLoginState(holder[0])
    }

    private fun parseLoginState(result: String?): Triple<String?, String, List<String>> {
        if (result.isNullOrBlank()) return Triple(null, "", emptyList())
        val cleaned = result.trim().removeSurrounding("\"").replace("\\\"", "\"")
            .replace("\\\\", "\\")
        return try {
            val obj = org.json.JSONObject(cleaned)
            if (obj.has("err")) return Triple(null, "err:" + obj.optString("err"), emptyList())
            val raw = obj.optString("token")
            val src = obj.optString("src")
            // 收集全部候选值（去重），MainActivity 会逐一验证，避免只试第一个就放弃
            val allObj = obj.optJSONArray("all")
            val all = if (allObj == null) emptyList()
                else (0 until allObj.length()).map { node ->
                    val v = (node as? org.json.JSONObject)?.optString("v").orEmpty()
                    unwrapTokenValue(v) ?: v
                }.distinct()
            if (raw.isBlank()) {
                // Android org.json 的 JSONArray 不实现 List，需先转 List 再 joinToString
                val keys = obj.optJSONArray("keys")?.let { arr ->
                    (0 until arr.length()).map { arr.opt(it) }.joinToString(",")
                } ?: ""
                // samples 是 JSONObject：遍历键值拼摘要，未命中时便于反馈定位
                val samplesObj = obj.optJSONObject("samples")
                val samples = samplesObj?.let { s ->
                    val it = s.keys()
                    buildList {
                        while (it.hasNext()) {
                            val k = it.next()
                            add("$k=${s.optString(k).take(80)}")
                        }
                    }.joinToString(" | ")
                } ?: ""
                return Triple(null, "未命中 token；keys=$keys；samples=$samples", all)
            }
            // X-Token 形如 <tenant>:<JWT>；裸 JWT 也接受（插件源码口径：至少 3 段 JWT 即可）。
            // 值可能是 JSON 包裹（{"token":"..."}）或带引号，先解包再交给 MainActivity 验证
            Triple(unwrapTokenValue(raw) ?: raw, src, all)
        } catch (_: Exception) {
            Triple(null, "解析失败", emptyList())
        }
    }

    /** 值若是 JSON 对象/数组包裹或带引号，取其中的 token 字段；否则原样返回。 */
    private fun unwrapTokenValue(v: String): String? {
        val trimmed = v.trim()
        if (trimmed.length < 40) return null
        // 值本身可能就是「租户:JWT」或裸 JWT，直接返回
        if (trimmed.contains("eyJ")) return trimmed
        return null
    }

    private fun confirmLogin() {
        if (finished) return
        btnDone.isEnabled = false
        tvStatus.text = "正在提取登录态…"
        Thread {
            try {
                val found = readLoginStateBlocking()
                val token = found.first
                if (token.isNullOrBlank()) {
                    runOnUiThread {
                        btnDone.isEnabled = true
                        tvStatus.text = "未检测到登录态（${found.second}）。请确认页面已完成登录后重试；若反复失败请把这段提示反馈给我"
                    }
                    return@Thread
                }
                finished = true
                val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
                runOnUiThread {
                    val intent = Intent().apply {
                        putExtra("token", token)
                        putExtra("loggedAt", ts)
                        putExtra("debug", found.second)
                        putExtra("candidates", org.json.JSONArray(found.third).toString())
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
        if (webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && webView.canGoBack()) {
            webView.goBack()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radius: Int) =
        android.graphics.drawable.GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
        }
}
