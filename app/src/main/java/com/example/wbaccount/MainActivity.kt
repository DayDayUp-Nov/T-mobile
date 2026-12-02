package com.example.wbaccount

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatWriter
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class MainActivity : Activity() {
    private val cBlue = Color.rgb(59, 130, 246)
    private val cGreen = Color.rgb(34, 160, 107)
    private val cGreenBg = Color.rgb(232, 247, 239)
    private val cGold = Color.rgb(200, 129, 26)
    private val cWarnBg = Color.rgb(251, 243, 221)
    private val cText = Color.rgb(29, 36, 51)
    private val cSub = Color.rgb(138, 147, 166)
    private val cLine = Color.rgb(232, 236, 243)
    private val cOff = Color.rgb(176, 74, 74)
    private val cChip = Color.rgb(238, 241, 247)
    private val cDark = Color.rgb(29, 36, 51)

    private lateinit var store: SecureStore
    private var accounts: MutableList<AccountProfile> = mutableListOf()
    private var selectedId: String? = null
    private var pendingState: String = ""
    /** 扫码弹窗引用：页面内登录成功后需要把它一起关掉，避免两个登录流程并存。 */
    private var scanLoginDialog: Dialog? = null
    private val states = java.util.concurrent.ConcurrentHashMap<String, LiveState>()
    private val doubaoStates = java.util.concurrent.ConcurrentHashMap<String, DoubaoClient.DoubaoState>()
    private var doubaoAccounts: MutableList<DoubaoAccount> = mutableListOf()
    private lateinit var doubaoContainer: LinearLayout
    private val teleagentStates = java.util.concurrent.ConcurrentHashMap<String, TeleagentClient.TeleagentState>()
    private var teleagentAccounts: MutableList<TeleagentAccount> = mutableListOf()
    private lateinit var teleagentContainer: LinearLayout
    /** 正在打开福利社签到页的 TeleAgent 账号 id：返回时用它把结果写回对应卡片。 */
    private var teleagentWelfareTargetId: String? = null
    private val logs = mutableListOf<String>()
    private val logLock = Any()

    private lateinit var tvHeaderMeta: TextView
    private lateinit var tvBadge: TextView
    private lateinit var accountContainer: LinearLayout
    private lateinit var accountPage: ScrollView
    private lateinit var logPage: ScrollView
    private lateinit var settingsPage: ScrollView
    private lateinit var logBox: TextView
    private lateinit var tabViews: MutableList<TextView>
    private lateinit var settingsHint: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashHandler()
        store = SecureStore(this)
        accounts = store.load()
        doubaoAccounts = store.loadDoubao()
        teleagentAccounts = store.loadTeleagent()
        val active = store.getActiveAccount()
        selectedId = active?.takeIf { id -> accounts.any { it.id == id } } ?: accounts.firstOrNull()?.id
        setContentView(buildUi())
        addLog("应用启动，账号数 ${accounts.size}")
        refreshAll()
        refreshStatesAsync()
    }

    // ---------- 主界面 ----------

    private fun buildUi(): View {
        val shell = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
            background = AuroraDrawable()
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        }
        applyEdgeToEdge(root)
        shell.addView(root)

        root.addView(headerView())
        root.addView(tipRow())

        val pages = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)
        }
        accountPage = buildAccountPage()
        logPage = buildLogPage()
        settingsPage = buildSettingsPage()
        pages.addView(accountPage)
        pages.addView(logPage)
        pages.addView(settingsPage)
        root.addView(pages)
        root.addView(navBar())

        showPage(0)
        return shell
    }

    /** 让状态栏与极光背景连成一体：状态栏透明、内容延伸，顶部留出安全高度避免遮挡标题。 */
    private fun applyEdgeToEdge(root: View) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS)
            window.statusBarColor = Color.TRANSPARENT
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            root.setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            val id = resources.getIdentifier("status_bar_height", "dimen", "android")
            val height = if (id > 0) resources.getDimensionPixelSize(id) else 0
            root.setPadding(0, height, 0, 0)
        }
    }

    private fun headerView(): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GlassDrawable(true)
            setPadding(dp(16), dp(14), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(8) }
        }
        val line = flatRow().apply { gravity = Gravity.CENTER_VERTICAL }
        line.addView(TextView(this).apply {
            text = "T-Mobile"
            textSize = 19f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(cText)
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        })
        // 刷新按钮放在最上面，紧跟主标题之后：强制刷新全部已登录账号
        line.addView(TextView(this).apply {
            text = "刷新"
            textSize = 11f
            setTextColor(cBlue)
            background = rounded(cChip, 10)
            setPadding(dp(11), dp(5), dp(11), dp(5))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { rightMargin = dp(8) }
            setOnClickListener { manualRefresh() }
        })
        tvBadge = TextView(this).apply {
            text = "检查中…"
            textSize = 11f
            setTextColor(cGreen)
            background = rounded(cGreenBg, 12)
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
        line.addView(tvBadge)
        box.addView(line)
        tvHeaderMeta = TextView(this).apply {
            textSize = 12f
            setTextColor(cSub)
            layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(4) }
        }
        box.addView(tvHeaderMeta)
        return box
    }

    /** 顶部刷新：强制并发刷新所有已登录账号（WorkBuddy + 豆包 + TeleAgent），不受节流影响。 */
    private fun manualRefresh() {
        refreshAll()
        toast("正在刷新全部账号数据…")
        refreshStatesAsync(force = true)
        refreshDoubaoAsync(force = true)
        refreshTeleagentAsync(force = true)
    }

    private fun tipRow(): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GlassDrawable(false)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(8) }
        }
        box.addView(TextView(this).apply {
            text = "账号数据实时拉取，凭据仅存本机 · 点标题右侧「刷新」更新"
            textSize = 12f
            setTextColor(cSub)
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        })
        return box
    }

    private fun buildAccountPage(): ScrollView = ScrollView(this).apply {
        layoutParams = ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        val inner = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(4), dp(14), dp(80))
        }
        addView(inner)
        accountContainer = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        }
        inner.addView(accountContainer)
        // 豆包签到分区：与 WorkBuddy 账号完全独立（豆包 Cookie 登录，非扫码 OAuth）
        doubaoContainer = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(20) }
        }
        inner.addView(doubaoContainer)
        // 电信 TeleAgent 签到分区：独立 X-Token 登录，与 WorkBuddy、豆包都独立
        teleagentContainer = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(20) }
        }
        inner.addView(teleagentContainer)
    }

    private fun buildLogPage(): ScrollView = ScrollView(this).apply {
        layoutParams = ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        visibility = View.GONE
        val inner = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(4), dp(14), dp(80))
        }
        addView(inner)
        val card = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            background = GlassDrawable(false)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        }
        val head = flatRow().apply {
            addView(TextView(this@MainActivity).apply {
                text = "运行日志"
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(cText)
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            })
            addView(smallButton("清空") { synchronized(logLock) { logs.clear() }; refreshLogs() })
        }
        card.addView(head)
        logBox = TextView(this@MainActivity).apply {
            textSize = 11f
            setTextColor(Color.rgb(215, 222, 233))
            background = rounded(cDark, 10)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) }
        }
        card.addView(logBox)
        inner.addView(card)
    }

    private fun buildSettingsPage(): ScrollView = ScrollView(this).apply {
        layoutParams = ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        visibility = View.GONE
        val inner = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(4), dp(14), dp(80))
        }
        addView(inner)

        val card1 = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            background = GlassDrawable(false)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) }
        }
        settingsHint = TextView(this@MainActivity).apply {
            textSize = 12f
            setTextColor(cSub)
            maxLines = 10
            ellipsize = null
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(4) }
        }
        card1.addView(settingsHint)
        card1.addView(primaryButton("添加账号") { showScanLoginDialog() })
        card1.addView(bodyText("添加 WorkBuddy 账号：默认扫码授权；若桌面端或另一台设备未登录，可在弹窗里点「点此在页面内登录」，直接在 App 内完成官方登录，凭据仅存本机。"))
        card1.addView(bodyText("操作模式：纯手动。签到、领奖、猫猫旅行派遣都在每个账号卡片上单独点击完成；本应用不执行自动签到、自动旅行或批量任务。"))
        card1.addView(bodyText("数据刷新为点击操作时即时拉取；每个账号使用自己的授权独立读取，互不干扰。"))
        inner.addView(card1)

        val card2 = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            background = GlassDrawable(false)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        }
        card2.addView(TextView(this@MainActivity).apply {
            text = "数据与备份"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(cText)
        })
        card2.addView(bodyText("账号档案、令牌和扫码 state 均由本机 Keystore 密钥加密，只存本机。"))
        val backupRow = row().apply {
            addView(smallButton("复制备份") { exportBackup() })
            addView(smallButton("导入备份") { importBackup() })
        }
        card2.addView(backupRow)
        val diagRow = row().apply {
            addView(smallButton("查看崩溃日志") { showCrashLog() })
            addView(smallButton("清空日志") { clearCrashLog() })
        }
        card2.addView(diagRow)
        inner.addView(card2)
    }

    private fun navBar(): View {
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.rgb(255, 255, 255))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        }
        tabViews = mutableListOf()
        val labels = listOf("👤\n账号", "📋\n运行日志", "⚙️\n设置")
        labels.forEachIndexed { index, label ->
            val tab = TextView(this).apply {
                text = label
                gravity = Gravity.CENTER
                textSize = 11f
                setTextColor(cSub)
                setPadding(dp(4), dp(8), dp(4), dp(8))
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                setOnClickListener { showPage(index) }
            }
            tabViews.add(tab)
            nav.addView(tab)
        }
        return nav
    }

    private fun showPage(index: Int) {
        accountPage.visibility = if (index == 0) View.VISIBLE else View.GONE
        logPage.visibility = if (index == 1) View.VISIBLE else View.GONE
        settingsPage.visibility = if (index == 2) View.VISIBLE else View.GONE
        tabViews.forEachIndexed { i, tab ->
            tab.setTextColor(if (i == index) cBlue else cSub)
            tab.typeface = if (i == index) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        if (index == 2) refreshSettings()
    }

    // ---------- 刷新 ----------

    private fun refreshAll() {
        safeUi("顶部状态") { refreshHeader() }
        safeUi("账号列表") { refreshAccounts() }
        safeUi("运行日志") { refreshLogs() }
        safeUi("设置页") { refreshSettings() }
    }

    // 单段刷新失败不让整块界面崩掉，同时把堆栈落盘供诊断
    private fun safeUi(step: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Throwable) {
            appendCrash("刷新-$step", e)
            addLog("$step 刷新失败：${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun refreshHeader() {
        val logged = accounts.count { store.loadToken(it.id) != null }
        tvHeaderMeta.text = "${accounts.size} 个 WorkBuddy · $logged 已登录 · ${doubaoAccounts.size} 豆包 · ${teleagentAccounts.size} TeleAgent · v${BuildConfig.VERSION_NAME}"
        tvBadge.text = if (logged > 0 || doubaoAccounts.isNotEmpty() || teleagentAccounts.isNotEmpty()) "服务正常" else "尚未登录"
        tvBadge.setTextColor(if (logged > 0 || doubaoAccounts.isNotEmpty() || teleagentAccounts.isNotEmpty()) cGreen else cOff)
        tvBadge.background = rounded(if (logged > 0 || doubaoAccounts.isNotEmpty() || teleagentAccounts.isNotEmpty()) cGreenBg else cWarnBg, 12)
    }

    private fun refreshAccounts() {
        accountContainer.removeAllViews()
        if (accounts.isEmpty()) {
            val empty = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GlassDrawable(false)
                setPadding(dp(16), dp(24), dp(16), dp(24))
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            }
            empty.addView(TextView(this).apply {
                text = "还没有账号，到「设置」页点「添加账号」\n扫码或在页面内登录后即可看到实时状态"
                textSize = 13f
                setTextColor(cSub)
                gravity = Gravity.CENTER
            })
            accountContainer.addView(empty)
            return
        }
        accountContainer.addView(duplicateWarning())
        accounts.forEach { accountContainer.addView(accountModule(it)) }
        refreshDoubaoSection()
        refreshTeleagentSection()
    }

    private fun duplicateWarning(): View {
        val seen = mutableMapOf<String, String>()
        val pairs = mutableListOf<String>()
        accounts.forEach { account ->
            val token = store.loadToken(account.id) ?: return@forEach
            val fp = token.accessToken
            if (fp.isBlank()) return@forEach
            val earlier = seen[fp]
            if (earlier != null) pairs.add("$earlier / ${account.alias}") else seen[fp] = account.alias
        }
        if (pairs.isEmpty()) return View(this).apply { visibility = View.GONE }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(0)
            background = rounded(Color.rgb(255, 244, 229), 10)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(10) }
            addView(TextView(this@MainActivity).apply {
                text = "⚠️ 检测到重复登录凭据：${pairs.joinToString("、")} 使用的是同一份授权，账户信息会显示成同一个人。请删除其中一个后重新扫码。"
                textSize = 12f
                setTextColor(Color.rgb(138, 90, 0))
            })
        }
    }

    private fun refreshSettings() {
        val account = accounts.firstOrNull { it.id == selectedId }
        settingsHint.text = if (account == null) {
            "当前没有选中账号"
        } else {
            val logged = store.loadToken(account.id) != null
            "当前账号：${account.alias}\n" +
                "UID：${maskUid(account.openId.ifBlank { account.id })}\n" +
                "登录状态：${if (logged) "已登录" else "未登录"}\n" +
                "账号总数：${accounts.size} 个"
        }
    }

    private fun refreshLogs() {
        logBox.text = synchronized(logLock) {
            if (logs.isEmpty()) "暂无日志" else logs.joinToString("\n")
        }
    }

    private fun addLog(message: String) {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        synchronized(logLock) {
            logs.add(0, "[$ts] $message")
            if (logs.size > 200) logs.removeAt(logs.size - 1)
        }
    }

    // ---------- 账号模块卡 ----------

    private fun accountModule(account: AccountProfile): View {
        val selected = account.id == selectedId
        val token = store.loadToken(account.id)
        val live = states[account.id] ?: LiveState()
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GlassDrawable(selected)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) }
            setOnClickListener {
                if (!selected) {
                    selectedId = account.id
                    store.setActiveAccount(selectedId)
                    refreshAll()
                }
            }
        }

        val head = flatRow()
        val nickLine = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        }
        nickLine.addView(TextView(this).apply {
            text = token?.nickname?.takeIf { it.isNotBlank() } ?: account.alias
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(cText)
        })
        val checkedIn = live.todayCheckedIn || (live.updatedAt == 0L && account.checkinDate == todayStr())
        nickLine.addView(tag(if (checkedIn) "今日已签到" else "今日未签到", if (checkedIn) cGreenBg else cWarnBg, if (checkedIn) cGreen else cGold))
        head.addView(nickLine)
        head.addView(TextView(this).apply {
            text = "删除"
            textSize = 11f
            setTextColor(cOff)
            setPadding(dp(8), dp(3), dp(8), dp(3))
            background = rounded(Color.rgb(249, 234, 234), 6)
            var armed = false
            setOnClickListener {
                if (!armed) {
                    armed = true
                    text = "再点确认"
                    postDelayed({ if (armed) { armed = false; text = "删除" } }, 6000)
                } else {
                    deleteAccount(account)
                }
            }
        })
        card.addView(head)

        val uidRow = flatRow().apply {
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) }
            addView(TextView(this@MainActivity).apply {
                text = "ID: ${maskUid(account.id)}"
                textSize = 11f
                setTextColor(cSub)
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            })
            addView(TextView(this@MainActivity).apply {
                text = "⧉"
                textSize = 12f
                setTextColor(cSub)
                setPadding(dp(6), dp(0), dp(6), dp(0))
                setOnClickListener { copyToClipboard(account.id); toast("ID 已复制") }
            })
        }
        card.addView(uidRow)

        val stats = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) }
        }
        stats.addView(statBox("积分余额", balanceText(live), true))
        stats.addView(statBox("今日获得", live.todayEarned.toString(), false))
        stats.addView(statBox("今日消耗", usedText(live), false))
        stats.addView(statBox("连续签到", "${live.streakDays}天", false))
        stats.addView(statBox("本月签到", monthText(live), false, live.monthEstimated))
        card.addView(stats)
        // 服务端不返回逐日签到明细，本月签到是按连续签到天数推算的，必须显式标注口径
        if (live.monthEstimated) {
            card.addView(TextView(this).apply {
                text = "本月签到为推算值：服务端未提供逐日明细，按连续签到天数换算"
                textSize = 10f
                setTextColor(cSub)
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) }
            })
        }

        if (token == null) {
            card.addView(bodyText("未登录：到「设置」页点「添加账号」，扫码或在页面内登录后显示实时积分与旅行状态。"))
        } else if (live.error.isNotBlank()) {
            card.addView(bodyText("状态同步失败：${live.error}"))
        }

        val travel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.rgb(247, 249, 252), 12)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) }
        }
        travel.addView(TextView(this).apply {
            text = "🐱 猫猫旅行"
            textSize = 12f
            setTextColor(cSub)
            layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { bottomMargin = dp(8) }
        })
        val grid = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        grid.addView(statBox("猫咪", live.buddy.ifBlank { "—" }, false))
        grid.addView(statBox("地点", live.travelLocation.ifBlank { "—" }, false))
        grid.addView(statBox("时间", travelStateText(live), false))
        grid.addView(statBox("今日积分", live.earnedTravel.toString(), false))
        travel.addView(grid)
        travel.addView(flatRow().apply {
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) }
            addView(TextView(this@MainActivity).apply {
                text = travelLine(live, account)
                textSize = 11f
                setTextColor(cSub)
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            })
        })
        card.addView(travel)

        val actions = row()
        (actions.layoutParams as LinearLayout.LayoutParams).topMargin = dp(10)
        val checkinBtn = Button(this).apply {
            text = if (checkedIn) "已签到" else "手动签到"
            isAllCaps = false
            isEnabled = token != null && !checkedIn
            textSize = 12f
            setTextColor(if (isEnabled) Color.WHITE else cSub)
            background = rounded(if (isEnabled) cBlue else cLine, 8)
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            setOnClickListener { selectThen(account) { runCheckin(account) } }
        }
        actions.addView(checkinBtn)
        actions.addView(smallButton("今日获得") { selectThen(account) { showEarnDialog(account) } })
        actions.addView(smallButton("领奖") { selectThen(account) { showClaimDialog(account) } })
        // 今日已派遣：/travel/records 按 travel_date==今天 计数，>0 即灰化，避免重复派遣触发服务端 403
        val dispatchedToday = live.travelRecordsToday > 0
        val departEnabled = token != null && !dispatchedToday
        actions.addView(Button(this).apply {
            text = if (dispatchedToday) "已派遣" else "派遣"
            isAllCaps = false
            isEnabled = departEnabled
            textSize = 11f
            setTextColor(if (departEnabled) cText else cSub)
            background = rounded(if (departEnabled) cChip else cLine, 8)
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = dp(3) }
            setOnClickListener { selectThen(account) { runDepart(account) } }
        })
        card.addView(actions)

        return card
    }

    private fun statBox(label: String, value: String, gold: Boolean, estimated: Boolean = false): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        addView(TextView(this@MainActivity).apply {
            text = label
            textSize = 10f
            setTextColor(cSub)
            gravity = Gravity.CENTER
        })
        addView(TextView(this@MainActivity).apply {
            text = value
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (gold) cGold else cText)
            gravity = Gravity.CENTER
            maxLines = 1
        })
        if (estimated) {
            addView(TextView(this@MainActivity).apply {
                text = "推算"
                textSize = 9f
                setTextColor(cSub)
                gravity = Gravity.CENTER
            })
        }
    }

    /**
     * 本月签到天数：-1（无可用数据源）显示「—」；其余显示天数。
     * 数据源优先级与口径见 OAuthClient.countMonthCheckins / estimateMonthCheckins，
     * 推算值由 statBox 的「推算」角标与卡片下方说明显式标注，不与实测值混淆。
     */
    private fun monthText(live: LiveState): String =
        if (live.monthCheckinDays < 0) "—" else "${live.monthCheckinDays}天"

    /** 积分余额来自余额接口，可能是小数；拉取失败显示「—」，不伪装成 0。 */
    private fun balanceText(live: LiveState): String {
        val value = live.creditBalance
        if (value < 0.0) return "—"
        return if (value % 1.0 == 0.0) value.toLong().toString()
        else java.lang.String.format(Locale.getDefault(), "%.2f", value)
    }

    /** 今日消耗来自逐条明细求和；-1 表示接口未通，显示「—」不伪装成 0。 */
    private fun usedText(live: LiveState): String {
        val value = live.todayUsed
        if (value < 0.0) return "—"
        return if (value % 1.0 == 0.0) value.toLong().toString()
        else java.lang.String.format(Locale.getDefault(), "%.2f", value)
    }

    private fun travelStateText(live: LiveState): String = when (live.travelState) {
        "idle" -> "待派遣"
        "traveling" -> "旅行中"
        "arrived" -> "待领取"
        "" -> "—"
        else -> live.travelState
    }

    private fun travelLine(live: LiveState, account: AccountProfile): String {
        if (live.travelState.isNotBlank()) {
            return when (live.travelState) {
                "traveling" -> "${live.travelLocation.ifBlank { "—" }} · ${live.travelRemaining / 60} 分钟后到达"
                "arrived" -> "${live.travelLocation.ifBlank { "—" }} · 待领取 ${live.travelReward} 积分"
                "idle" -> {
                    val base = if (live.travelLimit) "今日旅行已完成" else "可派遣"
                    if (live.travelLocation.isBlank()) base
                    else "$base · 最近出行 ${live.travelLocation}"
                }
                else -> live.travelState
            }
        }
        if (account.catTravelStart <= 0L) return "可派遣"
        val total = account.catTravelHours.toLong() * 3600000L
        val elapsed = System.currentTimeMillis() - account.catTravelStart
        return if (elapsed >= total) "待领取（本地记录）" else "进行中，约剩 ${(total - elapsed) / 60000L + 1} 分钟（本地记录）"
    }

    private fun tag(text: String, bg: Int, fg: Int): TextView = TextView(this).apply {
        this.text = text
        textSize = 10f
        setTextColor(fg)
        background = rounded(bg, 10)
        setPadding(dp(7), dp(2), dp(7), dp(2))
        layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = dp(6) }
    }

    private fun selectThen(account: AccountProfile, action: () -> Unit) {
        selectedId = account.id
        store.setActiveAccount(selectedId)
        action()
    }

    // ---------- 扫码登录 ----------

    private fun showScanLoginDialog() {
        val dialog = Dialog(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(16))
            layoutParams = LinearLayout.LayoutParams(
                (resources.displayMetrics.widthPixels * 0.92f).toInt(), WRAP_CONTENT
            )
        }
        root.addView(TextView(this).apply {
            text = "添加 WorkBuddy 账号"
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(cText)
        })
        val tvStep = TextView(this).apply {
            text = "正在获取授权二维码…"
            textSize = 13f
            setTextColor(cSub)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) }
        }
        root.addView(tvStep)
        val qr = ImageView(this).apply {
            visibility = View.GONE
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.WHITE)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(dp(230), dp(230)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(12)
            }
        }
        root.addView(qr)
        val link = TextView(this).apply {
            visibility = View.GONE
            textSize = 12f
            setTextColor(cBlue)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) }
        }
        root.addView(link)
        root.addView(TextView(this).apply {
            text = "请用 WorkBuddy App 扫码，在 App 内确认登录，再点下方按钮。"
            textSize = 12f
            setTextColor(cSub)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) }
        })
        val btnDone = Button(this).apply {
            text = "我已登录"
            isAllCaps = false
            isEnabled = false
            visibility = View.GONE
            textSize = 13f
            setTextColor(Color.WHITE)
            background = rounded(cBlue, 8)
            layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                gravity = Gravity.END
                topMargin = dp(12)
            }
        }
        // 桌面端 / 手机 App 未登录时，二维码无法被「另一端」确认。
        // 官方 authUrl 本身就是完整登录页，这里提供 App 内 WebView 自行登录的入口。
        val btnWebLogin = Button(this).apply {
            text = "另一端未登录？点此在页面内登录"
            isAllCaps = false
            isEnabled = false
            visibility = View.GONE
            textSize = 12f
            setTextColor(Color.WHITE)
            background = rounded(cGreen, 8)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
        }
        root.addView(btnWebLogin)
        root.addView(btnDone)

        dialog.setContentView(root)
        dialog.setCanceledOnTouchOutside(false)
        dialog.show()
        scanLoginDialog = dialog

        Thread {
            try {
                val challenge = OAuthClient.requestAuthState()
                pendingState = challenge.state
                val bitmap = encodeQr(challenge.authUrl)
                runOnUiThread {
                    qr.setImageBitmap(bitmap)
                    qr.visibility = View.VISIBLE
                    link.visibility = View.VISIBLE
                    link.text = "扫不出来？点此打开授权页 →"
                    link.setOnClickListener {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(challenge.authUrl)))
                    }
                    tvStep.text = "请用 WorkBuddy App 扫描二维码完成授权；若另一端未登录，点下方绿色按钮在本页内登录"
                    btnDone.visibility = View.VISIBLE
                    btnDone.isEnabled = true
                    btnWebLogin.visibility = View.VISIBLE
                    btnWebLogin.isEnabled = true
                    btnWebLogin.setOnClickListener {
                        startActivityForResult(
                            Intent(this@MainActivity, WorkbuddyLoginActivity::class.java).apply {
                                putExtra(WorkbuddyLoginActivity.EXTRA_STATE, challenge.state)
                                putExtra(WorkbuddyLoginActivity.EXTRA_AUTH_URL, challenge.authUrl)
                            },
                            REQUEST_WB_LOGIN
                        )
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { tvStep.text = "获取授权二维码失败：${e.message ?: "未知错误"}" }
            }
        }.start()

        btnDone.setOnClickListener {
            btnDone.isEnabled = false
            tvStep.text = "正在获取账号…"
            val state = pendingState
            Thread {
                var finished = false
                var attempt = 0
                while (!finished && state.isNotBlank() && attempt < 12) {
                    attempt++
                    try {
                        val result = OAuthClient.pollLogin(state)
                        val duplicate = accounts.firstOrNull { other ->
                            other.id != result.uid &&
                                store.loadToken(other.id)?.accessToken == result.token.accessToken
                        }
                        if (duplicate != null) {
                            runOnUiThread {
                                tvStep.text = "这次拿到的凭据与已有账号「${duplicate.alias}」相同。请在 WorkBuddy App 退出旧账号后重新扫码。"
                                btnDone.isEnabled = true
                            }
                            finished = true
                            continue
                        }
                        runOnUiThread {
                            // 保存与界面刷新分步保护：任何一步失败都不再吞掉整个成功流程，
                            // 且把完整堆栈写入 crash.log，便于在设置页直接看到根因。
                            val saved = try {
                                addLoginResult(result)
                                true
                            } catch (e: Throwable) {
                                appendCrash("保存登录结果", e)
                                addLog("保存登录结果失败：${e.javaClass.simpleName}: ${e.message}")
                                tvStep.text = "账号保存失败：${e.javaClass.simpleName}: ${e.message}；请重新扫码"
                                btnDone.isEnabled = true
                                false
                            }
                            if (saved) {
                                try { dialog.dismiss() } catch (_: Throwable) {}
                                scanLoginDialog = null
                                refreshAll()
                                refreshStatesAsync()
                                toast("已添加：${result.nickname}")
                            }
                        }
                        finished = true
                    } catch (e: LoginPending) {
                        runOnUiThread { tvStep.text = "授权确认中（${e.code}），请稍候…" }
                        Thread.sleep(3000)
                    } catch (e: LoginFatal) {
                        runOnUiThread { tvStep.text = "授权被拒绝（${e.code}）：${e.reason}，重试无效" }
                        finished = true
                    } catch (e: Exception) {
                        runOnUiThread { tvStep.text = "获取失败：${e.message ?: "未知错误"}" }
                        Thread.sleep(2000)
                    }
                }
                if (!finished) runOnUiThread {
                    tvStep.text = "仍未完成，请在 App 内确认后重试"
                    btnDone.isEnabled = true
                }
            }.start()
        }
    }

    private fun addLoginResult(result: LoginResult) {
        val existing = accounts.firstOrNull { it.id == result.uid }
        if (existing == null) {
            accounts.add(
                AccountProfile(
                    id = result.uid,
                    alias = result.nickname,
                    platform = "WorkBuddy",
                    note = "扫码授权添加",
                    plan = "",
                    credits = "",
                    renewalDate = "",
                    orderNote = "",
                    openId = result.uid
                )
            )
        } else {
            val index = accounts.indexOf(existing)
            accounts[index] = existing.copy(alias = result.nickname, platform = "WorkBuddy", openId = result.uid)
        }
        selectedId = result.uid
        store.saveToken(result.uid, result.token)
        addLog("扫码登录：${result.nickname} (${maskUid(result.uid)})")
        persist()
    }

    /**
     * 落地「页面内登录」结果：重复凭据拦截 + 保存 + 立即刷新。
     * 与扫码流程共用同一套口径；返回 null 表示成功，否则是可直接展示的错误文案。
     * 保存失败时写 crash.log 与运行日志，不吞异常、不伪造账号。
     */
    private fun applyLoginResult(result: LoginResult): String? {
        val duplicate = accounts.firstOrNull { other ->
            other.id != result.uid &&
                store.loadToken(other.id)?.accessToken == result.token.accessToken
        }
        if (duplicate != null) {
            return "这次拿到的凭据与已有账号「${duplicate.alias}」相同。请在 WorkBuddy App 退出旧账号后重新添加。"
        }
        return try {
            addLoginResult(result)
            addLog("页面内登录：${result.nickname} (${maskUid(result.uid)})")
            try { scanLoginDialog?.dismiss() } catch (_: Throwable) {}
            scanLoginDialog = null
            refreshAll()
            refreshStatesAsync()
            toast("已添加：${result.nickname}")
            null
        } catch (e: Throwable) {
            appendCrash("保存页面内登录结果", e)
            addLog("保存页面内登录结果失败：${e.javaClass.simpleName}: ${e.message}")
            "账号保存失败：${e.javaClass.simpleName}: ${e.message}；请重新添加"
        }
    }

    // ---------- 实时状态与操作 ----------

    /**
     * 拉取所有已登录账号的实时状态。默认 30 秒节流避免重复请求；
     * 顶部「刷新」按钮传 force=true，强制每个账号重新拉取，不受节流影响。
     */
    private fun refreshStatesAsync(force: Boolean = false) {
        // 每个账号用各自 token 独立拉取：快照遍历 + 每账号单独线程，
        // 一个账号慢或失败都不阻塞、不污染其它账号；状态按 account.id 分 key 存。
        val snapshot = accounts.toList()
        val targets = snapshot.filter { account ->
            store.loadToken(account.id) != null &&
                (force || System.currentTimeMillis() - (states[account.id]?.updatedAt ?: 0L) >= 30000L)
        }
        if (targets.isEmpty()) {
            if (force) {
                addLog("手动刷新：没有已登录账号")
                toast("没有已登录账号可刷新")
            }
            return
        }
        val mode = if (force) "手动刷新" else "自动刷新"
        addLog("$mode ${targets.size} 个账号")
        val doneLock = Any()
        var remaining = targets.size
        val done = {
            synchronized(doneLock) {
                remaining -= 1
                if (remaining <= 0) runOnUiThread {
                    safeUi("刷新状态结果") { refreshAll() }
                    if (force) toast("已刷新 ${targets.size} 个账号")
                }
            }
        }
        targets.forEach { account ->
            Thread {
                try {
                    val token = store.loadToken(account.id)
                    if (token == null) {
                        done()
                        return@Thread
                    }
                    val live = OAuthClient.fetchState(token)
                    states[account.id] = live
                    addLog("状态刷新 ${account.alias}（${account.id.take(6)}）完成")
                    if (live.monthDebug.isNotBlank()) {
                        addLog("本月签到数据源 ${account.alias}：${live.monthDebug}")
                    }
                } catch (e: Exception) {
                    appendCrash("状态刷新-${account.alias}", e)
                    states[account.id] = LiveState(
                        error = e.message ?: "未知错误",
                        updatedAt = System.currentTimeMillis()
                    )
                    addLog("状态刷新 ${account.alias} 失败：${e.message}")
                } finally {
                    done()
                }
            }.start()
        }
    }

    private fun runCheckin(account: AccountProfile) {
        val token = store.loadToken(account.id) ?: return
        toast("签到中…")
        Thread {
            try {
                val result = OAuthClient.doCheckin(token)
                addLog("签到 ${account.alias}: $result")
                val today = result == "checked_in" || result == "skipped"
                val live = OAuthClient.fetchState(token)
                states[account.id] = live
                runOnUiThread {
                    if (today) {
                        val streak = live.streakDays.toInt().takeIf { it > 0 } ?: account.streak
                        updateSelected(account.copy(checkinDate = todayStr(), streak = streak))
                    }
                    toast("签到：$result")
                    refreshAll()
                }
            } catch (e: Exception) {
                addLog("签到失败 ${account.alias}: ${e.message}")
                runOnUiThread { toast("签到失败：${e.message ?: "未知错误"}") }
            }
        }.start()
    }

    /**
     * 领奖清单：分「猫猫旅行奖励」和「连续奖励分档」两组。
     * 按钮三态：领取（可点，蓝）/ 已领、未领、—（灰，不可点）。
     * 连续奖励按用户选择只展示状态，领取按钮点击仅提示，不调用兑换接口。
     */
    private fun showClaimDialog(account: AccountProfile) {
        val token = store.loadToken(account.id)
        if (token == null) { toast("该账号未登录"); return }
        val holder = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(6))
            addView(TextView(this@MainActivity).apply {
                text = "正在拉取「${account.alias}」的奖励状态…"
                textSize = 13f
                setTextColor(cSub)
            })
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("${account.alias} · 奖励领取")
            .setView(holder)
            .setPositiveButton("关闭", null)
            .show()
        Thread {
            val live: LiveState
            try {
                live = OAuthClient.fetchState(token)
                states[account.id] = live
            } catch (e: Exception) {
                appendCrash("奖励清单-${account.alias}", e)
                runOnUiThread {
                    holder.removeAllViews()
                    holder.addView(TextView(this).apply {
                        text = "拉取失败：${e.message ?: "未知错误"}"
                        textSize = 13f
                        setTextColor(cOff)
                    })
                }
                return@Thread
            }
            runOnUiThread {
                holder.removeAllViews()

                // 组一：猫猫旅行奖励
                holder.addView(TextView(this@MainActivity).apply {
                    text = "猫猫旅行奖励"
                    textSize = 13f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(cBlue)
                    layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) }
                })
                val travelStateKnown = live.travelState.isNotBlank()
                val travelLabel = if (!travelStateKnown) "—"
                else when (live.travelState) {
                    "arrived" -> "领取"
                    "idle" -> if (live.travelRecordsToday > 0) "已领" else "未领"
                    "traveling" -> "未领"
                    else -> "—"
                }
                val travelDesc = if (!travelStateKnown) "旅行状态未取到"
                else "${live.travelLocation.ifBlank { "旅行" }} · 单次 ${live.travelReward} / 今日 ${live.earnedTravel} 积分" +
                    (if (live.travelState == "arrived") "（已到达）" else "")
                holder.addView(rewardRow("猫猫旅行", travelDesc, travelLabel) {
                    if (travelLabel == "领取") {
                        dialog.dismiss()
                        runClaim(account)
                    }
                })

                // 组二：连续奖励分档（连续签到按自然月计算，每月 1 日重置；
                // 实测 2026-12-01：streak.days=1 / next_tier="7d" / remaining=6，
                // 与主卡片「连续签到」的跨月滚动口径是两个数，不能混用）
                val monthStreak = live.redeem.monthStreakDays
                val streakLabel = if (monthStreak >= 0) "本月连续签到 $monthStreak 天" else "本月连续签到 —"
                val nextHint = when {
                    live.redeem.nextTier.isEmpty() || live.redeem.nextTierRemaining < 0 -> ""
                    else -> "，距 ${live.redeem.nextTier.replace("d", " 天")}档还差 ${live.redeem.nextTierRemaining} 天"
                }
                holder.addView(TextView(this@MainActivity).apply {
                    text = "连续奖励分档（按自然月计算，$streakLabel$nextHint）"
                    textSize = 13f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(cBlue)
                    layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(14) }
                })
                val tierMap = live.redeem.tiers.associateBy { it.days }
                listOf(7, 14, 28).forEach { days ->
                    val tierStatus = if (!live.redeem.loaded) "—" else when (tierMap[days]?.status) {
                        "claimed" -> "已领"
                        "available" -> "领取"
                        "locked" -> "未领"
                        else -> "—"
                    }
                    val reward = when (days) {
                        7 -> "能量 + 补登卡 + 抽奖"
                        14 -> "50 积分 + 能量 + 补登卡 + 抽奖"
                        else -> "150 积分 + 能量 + 补登卡 + 抽奖"
                    }
                    holder.addView(rewardRow("连续 $days 天", reward, tierStatus) {
                        toast("连续奖励需真实兑换，本版本仅展示状态，请在 WorkBuddy 客户端操作")
                    })
                }

                holder.addView(bodyText("说明：「领取」可点；「已领」「未领」「—」为灰色不可点。「—」表示接口未返回，不等于未领。连续奖励仅展示状态，不执行兑换。连续签到奖励按一个自然月计算（每月 1 日重新起算），与主卡片「连续签到」的跨月滚动天数是两个口径。"))
                if (live.error.isNotBlank()) holder.addView(bodyText("部分接口失败：${live.error}"))
                refreshAll()
            }
        }.start()
    }

    /** 奖励清单的一行：左侧标题+说明，右侧三态按钮。 */
    private fun rewardRow(title: String, desc: String, status: String, onClick: () -> Unit): View {
        val row = flatRow().apply {
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) }
        }
        val left = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        }
        left.addView(TextView(this).apply { text = title; textSize = 12f; setTextColor(cText) })
        left.addView(TextView(this).apply { text = desc; textSize = 10f; setTextColor(cSub) })
        row.addView(left)
        val canClaim = status == "领取"
        row.addView(Button(this).apply {
            text = status
            isAllCaps = false
            textSize = 11f
            isEnabled = canClaim
            setTextColor(if (canClaim) Color.WHITE else cSub)
            background = rounded(if (canClaim) cBlue else cLine, 8)
            layoutParams = LinearLayout.LayoutParams(dp(72), WRAP_CONTENT)
            setOnClickListener { onClick() }
        })
        return row
    }

    private fun runClaim(account: AccountProfile) {
        val token = store.loadToken(account.id) ?: return
        toast("领取中…")
        Thread {
            try {
                val result = OAuthClient.claimTravel(token)
                addLog("领取旅行 ${account.alias}: $result")
                states[account.id] = OAuthClient.fetchState(token)
                runOnUiThread { toast("领取：$result"); refreshAll() }
            } catch (e: Exception) {
                runOnUiThread { toast("领取失败：${e.message ?: "未知错误"}") }
            }
        }.start()
    }

    private fun runDepart(account: AccountProfile) {
        val token = store.loadToken(account.id) ?: return
        toast("派遣中…")
        Thread {
            try {
                val result = OAuthClient.departTravel(token, Random.nextInt(1, 5))
                addLog("派遣旅行 ${account.alias}: $result")
                states[account.id] = OAuthClient.fetchState(token)
                runOnUiThread {
                    if (result == "departed") {
                        updateSelected(account.copy(catTravelStart = System.currentTimeMillis()))
                    }
                    toast("派遣：$result")
                    refreshAll()
                }
            } catch (e: Exception) {
                runOnUiThread { toast("派遣失败：${e.message ?: "未知错误"}") }
            }
        }.start()
    }

    private fun showEarnDialog(account: AccountProfile) {
        // 强制用该账号自己的 token 实时拉取，不复用全局缓存，避免多账号串数据
        val token = store.loadToken(account.id)
        if (token == null) {
            toast("该账号未登录")
            return
        }
        val holder = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(6))
            addView(TextView(this@MainActivity).apply {
                text = "正在拉取「${account.alias}」的今日数据…"
                textSize = 13f
                setTextColor(cSub)
            })
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("${account.alias} · 今日获得")
            .setView(holder)
            .setPositiveButton("关闭", null)
            .show()
        Thread {
            val live: LiveState
            try {
                live = OAuthClient.fetchState(token)
                // 拉到的实时状态回写到该账号自己的 key
                states[account.id] = live
            } catch (e: Exception) {
                appendCrash("今日获得-${account.alias}", e)
                runOnUiThread {
                    holder.removeAllViews()
                    holder.addView(TextView(this).apply {
                        text = "拉取失败：${e.message ?: "未知错误"}"
                        textSize = 13f
                        setTextColor(cOff)
                    })
                }
                return@Thread
            }
            runOnUiThread {
                holder.removeAllViews()
                holder.addView(TextView(this).apply {
                    text = "${live.todayEarned} 积分"
                    textSize = 34f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(cBlue)
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                })
                holder.addView(TextView(this).apply {
                    text = "今日获得 · ${SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())}"
                    textSize = 12f
                    setTextColor(cSub)
                    gravity = Gravity.CENTER
                })
                listOf(
                    "签到获得" to "${live.earnedCheckin}（${if (live.todayCheckedIn) "今日已签" else "今日未签"}）",
                    "旅行奖励" to "${live.earnedTravel} 积分（${live.travelRecordsToday} 次出行）",
                    "今日消耗" to "${usedText(live)} 积分（${live.usedRequests} 条明细）",
                    "积分余额" to balanceText(live),
                    "签到累计积分" to live.totalCredits.toString(),
                    "连续签到" to "${live.streakDays} 天"
                ).forEach { (key, value) ->
                    holder.addView(flatRow().apply {
                        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) }
                        addView(TextView(this@MainActivity).apply {
                            text = key
                            textSize = 12f
                            setTextColor(cSub)
                            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                        })
                        addView(TextView(this@MainActivity).apply {
                            text = value
                            textSize = 12f
                            setTextColor(cText)
                            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                        })
                    })
                }
                if (live.error.isNotBlank()) {
                    holder.addView(bodyText("部分接口失败：${live.error}"))
                }
                holder.addView(bodyText("口径：今日获得 = 签到积分（今日已签才计入）+ 今日旅行奖励（按 travel_date 汇总）。今日消耗 = 用量明细 credit 逐条求和、按 requestId 去重；接口不通显示「—」。"))
                refreshAll()
            }
        }.start()
    }

    // ---------- 账号档案 ----------

    private fun deleteAccount(account: AccountProfile) {
        store.deleteToken(account.id)
        if (selectedId == account.id) store.setActiveAccount(null)
        accounts.removeAll { it.id == account.id }
        selectedId = accounts.firstOrNull()?.id
        store.setActiveAccount(selectedId)
        persist()
        addLog("删除账号：${account.alias}")
        refreshAll()
        toast("已删除")
    }

    private fun exportBackup() {
        val backup = store.exportBackup()
        if (backup.isBlank()) {
            toast("还没有数据")
            return
        }
        copyToClipboard(backup)
        toast("加密备份已复制")
    }

    private fun importBackup() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = clipboard.primaryClip?.getItemAt(0)?.text?.toString()?.trim()
        if (text.isNullOrBlank()) {
            toast("剪贴板没有备份")
            return
        }
        try {
            store.importBackup(text)
            accounts = store.load()
            doubaoAccounts = store.loadDoubao()
            teleagentAccounts = store.loadTeleagent()
            states.clear()
            doubaoStates.clear()
            teleagentStates.clear()
            selectedId = store.getActiveAccount()?.takeIf { id -> accounts.any { it.id == id } }
                ?: accounts.firstOrNull()?.id
            refreshAll()
            refreshStatesAsync()
            toast("导入成功")
        } catch (e: Exception) {
            toast("备份无效或密钥不匹配")
        }
    }

    private fun selected(): AccountProfile? = accounts.firstOrNull { it.id == selectedId }

    private fun updateSelected(updated: AccountProfile) {
        val index = accounts.indexOfFirst { it.id == updated.id }
        if (index >= 0) accounts[index] = updated
        persist()
        refreshAll()
    }

    private fun persist() {
        store.save(accounts)
        store.setActiveAccount(selectedId)
    }

    // ---------- 豆包签到（独立登录：WebView Cookie，非 WorkBuddy OAuth） ----------

    private fun refreshDoubaoSection() {
        doubaoContainer.removeAllViews()
        if (doubaoAccounts.isEmpty()) {
            val empty = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GlassDrawable(false)
                setPadding(dp(16), dp(20), dp(16), dp(20))
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            }
            empty.addView(TextView(this).apply {
                text = "还没有豆包账号\n点「添加豆包账号」在豆包登录页登录即可"
                textSize = 13f
                setTextColor(cSub)
                gravity = Gravity.CENTER
            })
            empty.addView(primaryButton("添加豆包账号") { showDoubaoLogin() })
            doubaoContainer.addView(empty)
            return
        }
        doubaoContainer.addView(doubaoSectionHeader())
        doubaoAccounts.forEach { doubaoContainer.addView(doubaoModule(it)) }
    }

    private fun doubaoSectionHeader(): View {
        val head = flatRow().apply {
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(8) }
        }
        head.addView(TextView(this).apply {
            text = "🫘 豆包签到（独立登录）"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(cText)
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        })
        head.addView(primaryButton("添加豆包账号") { showDoubaoLogin() })
        return head
    }

    /** 豆包「今日消耗」：来自官方用量时间线；-1（接口未通）显示「—」，不伪装成 0。 */
    private fun doubaoUsedText(value: Double): String {
        if (value < 0) return "—"
        return if (value % 1.0 == 0.0) value.toLong().toString()
        else String.format(Locale.getDefault(), "%.2f", value)
    }

    private fun doubaoModule(account: DoubaoAccount): View {
        val live = doubaoStates[account.id] ?: DoubaoClient.DoubaoState.UNKNOWN
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GlassDrawable(false)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) }
        }

        val headRow = flatRow().apply { gravity = Gravity.CENTER_VERTICAL }
        headRow.addView(TextView(this).apply {
            text = account.alias
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(cText)
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        })
        val checked = live.checkedInToday == true
        headRow.addView(tag(if (checked) "今日已领" else if (live.checkedInToday == null) "状态未取到" else "今日未领",
            if (checked) cGreenBg else cWarnBg, if (checked) cGreen else cGold))
        headRow.addView(TextView(this).apply {
            text = "删除"
            textSize = 11f
            setTextColor(cOff)
            setPadding(dp(8), dp(3), dp(8), dp(3))
            background = rounded(Color.rgb(249, 234, 234), 6)
            var armed = false
            setOnClickListener {
                if (!armed) {
                    armed = true
                    text = "再点确认"
                    postDelayed({ if (armed) { armed = false; text = "删除" } }, 6000)
                } else {
                    store.deleteDoubao(account.id)
                    doubaoAccounts.removeAll { it.id == account.id }
                    doubaoStates.remove(account.id)
                    addLog("删除豆包账号：${account.alias}")
                    persistDoubao()
                    refreshAll()
                    toast("已删除")
                }
            }
        })
        card.addView(headRow)

        card.addView(TextView(this).apply {
            text = "登录时间：${account.loggedAt.ifBlank { "—" }}\n" +
                "凭据为豆包官网会话 Cookie，与 WorkBuddy 账号完全独立"
            textSize = 11f
            setTextColor(cSub)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) }
        })

        val stats = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) }
        }
        stats.addView(statBox("连续签到", if (live.continuousDays >= 0) "${live.continuousDays}天" else "—", false))
        stats.addView(statBox("今日获得", if (live.todayReward >= 0) "${live.todayReward}" else "—", true))
        stats.addView(statBox("今日消耗", doubaoUsedText(live.todayUsed), false))
        stats.addView(statBox("登录状态", if (live.loaded) "已连接" else "—", false))
        card.addView(stats)

        // 活动赠送额度：签到奖励的实际额度池（权威数据源，插件实测 cookie 鉴权即可）
        if (live.incentiveTotal >= 0 || live.incentiveUsed >= 0) {
            val totalTxt = if (live.incentiveTotal >= 0) "${live.incentiveTotal}" else "—"
            val usedTxt = if (live.incentiveUsed >= 0) "${live.incentiveUsed}" else "—"
            card.addView(TextView(this).apply {
                text = "活动赠送额度：已用 $usedTxt / 共 $totalTxt（签到奖励的实际落点）"
                textSize = 11f
                setTextColor(cSub)
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) }
            })
        }

        if (live.error.isNotBlank()) {
            card.addView(TextView(this).apply {
                text = "状态异常：${live.error}"
                textSize = 10f
                setTextColor(cOff)
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) }
            })
        }

        // 豆包签到：直连官方 landing/checkin 接口（服务端按天幂等）。
        // 「刷新状态」走同一接口，因此刷新即补签；「去签到」为显式触发。
        card.addView(TextView(this).apply {
            text = "签到说明：直连豆包官方 landing/checkin 接口领取今日奖励（官方规则 200/天，周一翻倍）；" +
                "今日消耗来自官方用量时间线，按自然日汇总。签到接口按自然天幂等，" +
                "当天已签则不再重复发放；「刷新状态」会同时补签。接口不通一律显示「—」。"
            textSize = 10f
            setTextColor(cSub)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) }
        })
        val actions = row()
        (actions.layoutParams as LinearLayout.LayoutParams).topMargin = dp(10)
        actions.addView(smallButton("刷新状态") { refreshDoubaoAsync(force = true, single = account) })
        actions.addView(smallButton(if (checked) "已领今日" else "签到领额度") {
            runDoubaoCheckin(account)
        })
        card.addView(actions)
        return card
    }

    /**
     * 豆包签到：直连官方 landing/checkin。
     * 成功后回查状态，把「今日已领 / 连续天数 / 今日获得 / 今日消耗」写回卡片。
     */
    private fun runDoubaoCheckin(account: DoubaoAccount) {
        toast("签到中…")
        Thread {
            try {
                when (val result = DoubaoClient.checkin(this@MainActivity, account.cookie)) {
                    is DoubaoClient.CheckinResult.Success -> {
                        val days = if (result.continuousDays >= 0) "连续 ${result.continuousDays} 天" else "连续天数未取到"
                        val reward = if (result.reward >= 0) "，额度 ${result.reward}" else ""
                        val prefix = if (result.alreadySigned) "今日已签到" else "签到成功"
                        runOnUiThread {
                            toast("$prefix（$days$reward）")
                            addLog("豆包签到 ${account.alias}: $prefix $days$reward")
                        }
                        refreshDoubaoAsync(force = true, single = account)
                    }
                    is DoubaoClient.CheckinResult.Failed -> {
                        runOnUiThread {
                            toast("签到失败：${result.reason}")
                            addLog("豆包签到 ${account.alias} 失败：${result.reason}")
                        }
                        refreshDoubaoAsync(force = true, single = account)
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { toast("签到异常：${e.message ?: "未知错误"}") }
            }
        }.start()
    }

    /** 豆包登录：WebView 独立登录页，成功后 Cookie 回传并加密保存。 */
    private fun showDoubaoLogin() {
        startActivityForResult(
            Intent(this, DoubaoLoginActivity::class.java),
            REQUEST_DOUBAO_LOGIN
        )
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_WB_LOGIN) {
            if (resultCode != RESULT_OK || data == null) return
            val uid = data.getStringExtra(WorkbuddyLoginActivity.EXTRA_UID).orEmpty()
            val accessToken = data.getStringExtra(WorkbuddyLoginActivity.EXTRA_ACCESS_TOKEN).orEmpty()
            if (uid.isBlank() || accessToken.isBlank()) {
                toast("未取到 WorkBuddy 账号凭据，请重试")
                return
            }
            val nickname = data.getStringExtra(WorkbuddyLoginActivity.EXTRA_NICKNAME)
                .orEmpty().ifBlank { "WorkBuddy用户" }
            val domain = data.getStringExtra(WorkbuddyLoginActivity.EXTRA_DOMAIN)
                .orEmpty().ifBlank { "www.codebuddy.cn" }
            // 与扫码流程一致：expiresAt 取 Long.MAX_VALUE（该端点不下发有效期）。
            val token = TokenBundle(
                accessToken = accessToken,
                refreshToken = "",
                tokenType = "Bearer",
                expiresIn = 0L,
                expiresAt = Long.MAX_VALUE,
                scope = "",
                openId = uid,
                nickname = nickname,
                avatar = "",
                domain = domain
            )
            val error = applyLoginResult(LoginResult(uid, nickname, domain, token))
            if (error != null) toast(error)
            return
        }
        if (requestCode == REQUEST_DOUBAO_LOGIN) {
            if (resultCode != RESULT_OK) return
            val cookie = data?.getStringExtra("cookie").orEmpty()
            val loggedAt = data?.getStringExtra("loggedAt").orEmpty()
            if (cookie.isBlank() || !cookie.contains("sessionid=")) {
                toast("未取到豆包登录态，请重试")
                return
            }
            val alias = DoubaoAccount.newAlias(doubaoAccounts)
            val account = DoubaoAccount(
                id = UUID.randomUUID().toString(),
                alias = alias,
                cookie = cookie,
                loggedAt = loggedAt
            )
            doubaoAccounts.add(account)
            store.saveDoubao(doubaoAccounts)
            addLog("豆包登录：$alias（WebView Cookie）")
            toast("已添加：$alias")
            refreshAll()
            refreshDoubaoAsync(force = true)
            return
        }
        if (requestCode == REQUEST_TELEAGENT_WELFARE) {
            val message = data?.getStringExtra("message").orEmpty()
            val ok = data?.getBooleanExtra("ok", false) ?: false
            if (message.isNotBlank()) {
                addLog("TeleAgent 福利社签到：$message")
                toast(message)
            }
            if (ok) {
                val id = teleagentWelfareTargetId
                if (id != null) {
                    val current = teleagentStates[id] ?: TeleagentClient.TeleagentState.UNKNOWN
                    teleagentStates[id] = current.copy(loaded = true, claimedToday = true)
                    refreshAll()
                }
                refreshTeleagentAsync(force = true)
            }
            return
        }
        if (requestCode != REQUEST_TELEAGENT_LOGIN || resultCode != RESULT_OK) return
        val token = data?.getStringExtra("token").orEmpty()
        val loggedAt = data?.getStringExtra("loggedAt").orEmpty()
        val debug = data?.getStringExtra("debug").orEmpty()
        // 全部候选值（WebView 扫到的所有含 JWT 的值），逐一验证避免只试第一个就放弃
        val scanned = runCatching {
            org.json.JSONArray(data?.getStringExtra("candidates").orEmpty()).let { arr ->
                (0 until arr.length()).map { arr.opt(it)?.toString().orEmpty() }.filter { it.isNotBlank() }
            }
        }.getOrDefault(emptyList()).ifEmpty { listOf(token) }
        if (token.isBlank() && scanned.isEmpty()) {
            toast("未取到 TeleAgent 登录态，请重试")
            return
        }
        Thread {
            try {
                // 2026-12-01 实测（本机真实凭据）：X-Token 传裸 JWT 或「租户:JWT」都能 200 通过，
                // 官方 token 真身是 Cookie operationToken（值形如 <tenant>:<JWT>）。
                // 因此按顺序试：原样 → 去掉租户前缀的裸 JWT → 常见租户前缀补全。
                val tenants = listOf("web", "teleagent", "teleai", "chinatelecom", "h5", "app", "pc", "desktop")
                val candidates = buildList {
                    scanned.forEach { raw ->
                        add(raw)
                        val jwt = raw.substringAfter(":", missingDelimiterValue = raw)
                        if (jwt != raw) add(jwt)          // 去掉租户前缀的裸 JWT
                        if (!raw.contains(":")) {
                            tenants.forEach { add("$it:$jwt") }
                        }
                    }
                }.distinct()
                var nickname = ""
                var usedToken = token
                var tenantNote = "原样"
                var lastError = ""
                for (candidate in candidates) {
                    try {
                        nickname = TeleagentClient.fetchUserInfo(candidate)
                        usedToken = candidate
                        tenantNote = when {
                            candidate.contains(":") && candidate.startsWith("Em") -> "原样（租户前缀）"
                            candidate.contains(":") -> "租户前缀「${candidate.substringBefore(':')}」验证通过"
                            else -> "裸 JWT 直接通过"
                        }
                        break
                    } catch (e: Exception) {
                        lastError = e.message ?: "未知错误"
                        // 换下一个候选
                    }
                }
                if (nickname.isBlank()) {
                    runOnUiThread {
                        AlertDialog.Builder(this)
                            .setTitle("TeleAgent 登录态验证失败")
                            .setMessage("扫描到 ${scanned.size} 个候选凭据，共 ${candidates.size} 种组合（原样 / 去租户前缀 / 常见租户前缀补全）均未通过验证。\n\n最后一次服务端返回：$lastError\n\n诊断信息（反馈给我即可定位）：\n$debug")
                            .setPositiveButton("知道了", null)
                            .show()
                    }
                    addLog("TeleAgent 登录态全部候选验证失败：$lastError；$debug")
                    return@Thread
                }
                runOnUiThread {
                    val alias = nickname.ifBlank { TeleagentAccount.newAlias(teleagentAccounts) }
                    val account = TeleagentAccount(
                        id = UUID.randomUUID().toString(),
                        alias = alias,
                        token = usedToken,
                        loggedAt = loggedAt
                    )
                    teleagentAccounts.add(account)
                    store.saveTeleagent(teleagentAccounts)
                    addLog("TeleAgent 登录：$alias（X-Token，$tenantNote，来源 $debug）")
                    toast("已添加：$alias")
                    refreshAll()
                    refreshTeleagentAsync(force = true)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    toast("登录态验证失败：${e.message ?: "token 可能已失效"}（${debug.take(50)}）")
                }
            }
        }.start()
    }

    /** 拉取豆包账号签到状态。force=true 跳过节流；single 只刷单个账号。 */
    private fun refreshDoubaoAsync(force: Boolean = false, single: DoubaoAccount? = null) {
        val targets = if (single != null) {
            listOfNotNull(doubaoAccounts.firstOrNull { it.id == single.id })
        } else {
            doubaoAccounts.filter {
                force || System.currentTimeMillis() - (doubaoStates[it.id]?.updatedAt ?: 0L) >= 30000L
            }
        }
        if (targets.isEmpty()) return
        addLog("${if (force) "手动" else "自动"}刷新豆包 ${targets.size} 个账号")
        val doneLock = Any()
        var remaining = targets.size
        val results = mutableListOf<String>()
        val done = {
            synchronized(doneLock) {
                remaining -= 1
                if (remaining <= 0) {
                    runOnUiThread {
                        safeUi("豆包刷新结果") { refreshAll() }
                        toast("豆包状态已同步：" + results.joinToString("；"))
                    }
                }
            }
        }
        targets.forEach { account ->
            Thread {
                try {
                    val state = DoubaoClient.fetchState(this@MainActivity, account.cookie)
                    doubaoStates[account.id] = state.copy(updatedAt = System.currentTimeMillis())
                    val statusText = when (state.checkedInToday) {
                        true -> "今日已领"
                        false -> "今日未领"
                        else -> "未取到"
                    }
                    val quotaText = if (state.incentiveTotal >= 0) "（活动额度 ${state.incentiveUsed}/${state.incentiveTotal}）" else ""
                    synchronized(doneLock) { results.add("${account.alias} $statusText$quotaText") }
                    addLog("豆包状态 ${account.alias}: $statusText$quotaText" +
                        (if (state.error.isNotBlank()) "（${state.error}）" else ""))
                } catch (e: Exception) {
                    appendCrash("豆包状态-${account.alias}", e)
                    addLog("豆包状态 ${account.alias} 失败：${e.message}")
                    doubaoStates[account.id] = DoubaoClient.DoubaoState.UNKNOWN
                    synchronized(doneLock) { results.add("${account.alias} 刷新失败") }
                } finally {
                    done()
                }
            }.start()
        }
    }

    private fun persistDoubao() {
        store.saveDoubao(doubaoAccounts)
    }

    // ---------- 电信 TeleAgent 签到（独立登录：WebView + X-Token，非 OAuth/Cookie） ----------

    private fun refreshTeleagentSection() {
        teleagentContainer.removeAllViews()
        if (teleagentAccounts.isEmpty()) {
            val empty = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GlassDrawable(false)
                setPadding(dp(16), dp(20), dp(16), dp(20))
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            }
            empty.addView(TextView(this).apply {
                text = "还没有 TeleAgent 账号\n点「添加 TeleAgent 账号」在官网登录页登录即可"
                textSize = 13f
                setTextColor(cSub)
                gravity = Gravity.CENTER
            })
            empty.addView(primaryButton("添加 TeleAgent 账号") { showTeleagentLogin() })
            teleagentContainer.addView(empty)
            return
        }
        teleagentContainer.addView(teleagentSectionHeader())
        teleagentAccounts.forEach { teleagentContainer.addView(teleagentModule(it)) }
    }

    private fun teleagentSectionHeader(): View {
        val head = flatRow().apply {
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(8) }
        }
        head.addView(TextView(this).apply {
            text = "📡 电信 TeleAgent 签到（独立登录）"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(cText)
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        })
        head.addView(primaryButton("添加 TeleAgent 账号") { showTeleagentLogin() })
        return head
    }

    private fun teleagentModule(account: TeleagentAccount): View {
        val live = teleagentStates[account.id] ?: TeleagentClient.TeleagentState.UNKNOWN
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GlassDrawable(false)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) }
        }

        val headRow = flatRow().apply { gravity = Gravity.CENTER_VERTICAL }
        headRow.addView(TextView(this).apply {
            text = account.alias
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(cText)
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        })
        val claimed = live.claimedToday == true
        headRow.addView(tag(if (claimed) "今日已领" else if (live.claimedToday == null) "状态未取到" else "今日未领",
            if (claimed) cGreenBg else cWarnBg, if (claimed) cGreen else cGold))
        headRow.addView(TextView(this).apply {
            text = "删除"
            textSize = 11f
            setTextColor(cOff)
            setPadding(dp(8), dp(3), dp(8), dp(3))
            background = rounded(Color.rgb(249, 234, 234), 6)
            var armed = false
            setOnClickListener {
                if (!armed) {
                    armed = true
                    text = "再点确认"
                    postDelayed({ if (armed) { armed = false; text = "删除" } }, 6000)
                } else {
                    store.deleteTeleagent(account.id)
                    teleagentAccounts.removeAll { it.id == account.id }
                    teleagentStates.remove(account.id)
                    addLog("删除 TeleAgent 账号：${account.alias}")
                    persistTeleagent()
                    refreshAll()
                    toast("已删除")
                }
            }
        })
        card.addView(headRow)

        card.addView(TextView(this).apply {
            text = "登录时间：${account.loggedAt.ifBlank { "—" }}\n" +
                "凭据为官网 Web App 的 X-Token（operToken），与 WorkBuddy、豆包完全独立"
            textSize = 11f
            setTextColor(cSub)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) }
        })

        val stats = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) }
        }
        stats.addView(statBox("连续签到", if (live.totalClaimDays >= 0) "${live.totalClaimDays}天" else "—", false))
        stats.addView(statBox("今日已领", teleagentTodayClaimedText(live), true))
        stats.addView(statBox("今日消耗", teleagentUsedText(live.todayUsedPoints), false))
        stats.addView(statBox("积分余额", teleagentBalanceText(live.pointsBalance), false))
        card.addView(stats)

        if (live.error.isNotBlank()) {
            card.addView(TextView(this).apply {
                text = "状态异常：${live.error}"
                textSize = 10f
                setTextColor(cOff)
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) }
            })
        }

        val actions = row()
        (actions.layoutParams as LinearLayout.LayoutParams).topMargin = dp(10)
        val canClaim = live.claimedToday != true
        actions.addView(Button(this).apply {
            text = if (live.claimedToday == true) "已领" else "领取今日积分"
            isAllCaps = false
            textSize = 12f
            isEnabled = canClaim
            setTextColor(if (canClaim) Color.WHITE else cSub)
            background = rounded(if (canClaim) cBlue else cLine, 8)
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            setOnClickListener { runTeleagentClaim(account) }
        })
        actions.addView(smallButton("刷新状态") { refreshTeleagentAsync(force = true, single = account) })
        // 官网福利社页面签到：直调接口失败时的兜底（官网页面自带完整签到流程）
        actions.addView(smallButton("官网签到") { startTeleagentWelfare(account) })
        card.addView(actions)
        return card
    }

    /** 打开电信福利社页完成签到（与 App 内 WebView 共用官网登录会话）。 */
    private fun startTeleagentWelfare(account: TeleagentAccount) {
        teleagentWelfareTargetId = account.id
        startActivityForResult(
            Intent(this, TeleagentWelfareActivity::class.java),
            REQUEST_TELEAGENT_WELFARE
        )
    }

    private fun teleagentBalanceText(value: Double): String {
        if (value < 0) return "—"
        return if (value % 1.0 == 0.0) value.toLong().toString()
        else String.format(Locale.getDefault(), "%.2f", value)
    }

    /**
     * 「今日已领」：今日签到实际拿到的积分。
     *
     * 数据源与口径：
     *   - v2 签到状态接口 daily_task.daily_claimable_points 是**今日可领**额度；
     *     当 claimed_today=true 时，这个值就是今日已到账的积分数。
     *   - 今日已领但取不到数值时显示「已领」（状态确证，只是没有数值）。
     *   - 未取到 → 「—」，不伪装成 0。
     */
    private fun teleagentTodayClaimedText(live: TeleagentClient.TeleagentState): String {
        val claimed = live.claimedToday
        if (claimed == null) return "—"
        if (!claimed) return "未领"
        if (live.dailyClaimable >= 0) return "${live.dailyClaimable}"
        return "已领"
    }

    /** 「今日消耗」：来自 usage/stats/overview 的 summary.pointsUsed；未取到显示「—」。 */
    private fun teleagentUsedText(value: Double): String {
        if (value < 0) return "—"
        return if (value % 1.0 == 0.0) value.toLong().toString()
        else String.format(Locale.getDefault(), "%.2f", value)
    }

    /** TeleAgent 登录：WebView 官网登录页，成功后 X-Token 回传并加密保存。 */
    private fun showTeleagentLogin() {
        startActivityForResult(
            Intent(this, TeleagentLoginActivity::class.java),
            REQUEST_TELEAGENT_LOGIN
        )
    }

    private fun runTeleagentClaim(account: TeleagentAccount) {
        toast("领取中…")
        Thread {
            try {
                // 优先用官网 v3 活动下发的领取路径（官网自己就是这么点的），
                // 没有下发时客户端回落到 checkTask?type=daily_login。
                val claimUrl = teleagentStates[account.id]?.claimUrl.orEmpty()
                when (val result = TeleagentClient.claimDaily(account.token, claimUrl)) {
                    is TeleagentClient.ClaimResult.Success -> {
                        addLog("TeleAgent 签到 ${account.alias}: 成功（${result.days} 天，累计 ${result.points} 积分）")
                        runOnUiThread { toast("领取成功：+今日积分") }
                    }
                    is TeleagentClient.ClaimResult.Failed -> {
                        addLog("TeleAgent 签到 ${account.alias}: 失败 - ${result.reason}")
                        runOnUiThread { toast("领取失败：${result.reason}") }
                    }
                }
                teleagentStates[account.id] = TeleagentClient.fetchState(account.token)
            } catch (e: Exception) {
                addLog("TeleAgent 签到 ${account.alias} 异常：${e.message}")
                runOnUiThread { toast("领取异常：${e.message ?: "未知错误"}") }
            } finally {
                runOnUiThread { refreshAll() }
            }
        }.start()
    }

    /** 拉取 TeleAgent 账号签到状态。force=true 跳过节流；single 只刷单个账号。 */
    private fun refreshTeleagentAsync(force: Boolean = false, single: TeleagentAccount? = null) {
        val targets = if (single != null) {
            listOfNotNull(teleagentAccounts.firstOrNull { it.id == single.id })
        } else {
            teleagentAccounts.filter {
                force || System.currentTimeMillis() - (teleagentStates[it.id]?.updatedAt ?: 0L) >= 30000L
            }
        }
        if (targets.isEmpty()) return
        addLog("${if (force) "手动" else "自动"}刷新 TeleAgent ${targets.size} 个账号")
        val doneLock = Any()
        var remaining = targets.size
        val done = {
            synchronized(doneLock) {
                remaining -= 1
                if (remaining <= 0) runOnUiThread { safeUi("TeleAgent 刷新结果") { refreshAll() } }
            }
        }
        targets.forEach { account ->
            Thread {
                try {
                    val state = TeleagentClient.fetchState(account.token)
                    teleagentStates[account.id] = state.copy(updatedAt = System.currentTimeMillis())
                    val statusText = when (state.claimedToday) {
                        true -> "今日已领"
                        false -> "今日未领"
                        else -> "未取到"
                    }
                    addLog("TeleAgent 状态 ${account.alias}: $statusText" +
                        (if (state.error.isNotBlank()) "（${state.error}）" else ""))
                } catch (e: Exception) {
                    appendCrash("TeleAgent 状态-${account.alias}", e)
                    addLog("TeleAgent 状态 ${account.alias} 失败：${e.message}")
                    teleagentStates[account.id] = TeleagentClient.TeleagentState.UNKNOWN
                } finally {
                    done()
                }
            }.start()
        }
    }

    private fun persistTeleagent() {
        store.saveTeleagent(teleagentAccounts)
    }

    // ---------- 小工具 ----------

    private fun maskUid(u: String): String =
        if (u.length > 10) "${u.take(4)}······${u.takeLast(4)}" else u.ifBlank { "—" }

    private fun encodeQr(content: String): Bitmap {
        val hints = HashMap<EncodeHintType, Any>()
        hints[EncodeHintType.CHARACTER_SET] = "UTF-8"
        hints[EncodeHintType.MARGIN] = 1
        val matrix = MultiFormatWriter().encode(content, BarcodeFormat.QR_CODE, 640, 640, hints)
        val bitmap = Bitmap.createBitmap(matrix.width, matrix.height, Bitmap.Config.RGB_565)
        for (x in 0 until matrix.width) {
            for (y in 0 until matrix.height) {
                bitmap.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
            }
        }
        return bitmap
    }

    private fun copyToClipboard(text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("wb-account", text))
    }

    private fun dateFormat(): SimpleDateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())

    private fun todayStr(): String = dateFormat().format(Date())

    private fun row(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) }
    }

    private fun flatRow(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
    }

    private fun settingRow(title: String, desc: String, control: View, onToggle: (Boolean) -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) }
        }
        val text = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        }
        text.addView(TextView(this).apply { this.text = title; textSize = 13f; setTextColor(cText) })
        text.addView(TextView(this).apply { this.text = desc; textSize = 11f; setTextColor(cSub) })
        row.addView(text)
        row.addView(control)
        if (control is Switch) control.setOnClickListener { onToggle(control.isChecked) }
        return row
    }

    private fun bodyText(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 11f
        setTextColor(cSub)
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) }
    }

    private fun primaryButton(text: String, onClick: () -> Unit): Button = Button(this).apply {
        this.text = text
        isAllCaps = false
        textSize = 12f
        setTextColor(Color.WHITE)
        background = rounded(cBlue, 8)
        layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = dp(4) }
        setOnClickListener { onClick() }
    }

    private fun smallButton(text: String, onClick: () -> Unit): Button = Button(this).apply {
        this.text = text
        isAllCaps = false
        textSize = 11f
        setTextColor(cText)
        background = rounded(cChip, 8)
        layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = dp(3) }
        setOnClickListener { onClick() }
    }

    private fun rounded(color: Int, radius: Int): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
                val entry = "\n===== $ts 未捕获异常（${thread.name}）=====\n${throwable.stackTraceToString()}"
                openFileOutput("crash.log", Context.MODE_APPEND).use { it.write(entry.toByteArray()) }
            } catch (_: Exception) {
            }
            // 交还给系统默认处理器：让崩溃正常终止，避免异常线程静默留下假死界面
            if (previous != null) previous.uncaughtException(thread, throwable)
        }
    }

    private fun appendCrash(tag: String, e: Throwable) {
        try {
            val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
            val entry = "\n===== $ts $tag =====\n${e.javaClass.name}: ${e.message}\n${e.stackTraceToString()}"
            openFileOutput("crash.log", Context.MODE_APPEND).use { it.write(entry.toByteArray()) }
        } catch (_: Exception) {
        }
    }

    private fun crashLog(): String = try {
        openFileInput("crash.log").bufferedReader().use { it.readText() }
    } catch (e: Exception) {
        "暂无崩溃日志"
    }

    private fun showCrashLog() {
        AlertDialog.Builder(this)
            .setTitle("崩溃日志")
            .setMessage(crashLog().take(3000))
            .setPositiveButton("复制") { _, _ -> copyToClipboard(crashLog()); toast("已复制") }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun clearCrashLog() {
        try {
            openFileOutput("crash.log", Context.MODE_PRIVATE).use { it.write(ByteArray(0)) }
            toast("已清空")
        } catch (e: Exception) {
            toast("清空失败：${e.message}")
        }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQUEST_DOUBAO_LOGIN = 1001
        private const val REQUEST_TELEAGENT_LOGIN = 1002
        private const val REQUEST_TELEAGENT_WELFARE = 1004
        private const val REQUEST_WB_LOGIN = 1005
    }
}
