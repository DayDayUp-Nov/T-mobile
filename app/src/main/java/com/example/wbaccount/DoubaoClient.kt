package com.example.wbaccount

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Calendar
import java.util.Locale
import java.util.UUID

/**
 * 豆包（doubao.com）签到状态客户端。
 *
 * ## 接口口径（出处与验证）
 *
 * 主数据源 —— 活动赠送额度（签到奖励的实际落点）：
 *   POST https://www.doubao.com/alice/commerce/sale/subscription/quota/summary/
 *   body {"product_line":"membership"}
 *   → data.incentive_quota_section.window_limit_groups[].window_limits[]
 *     .{window_type:3, used_amount, total_amount, end_time}
 *   出处：本机 dsh-connect-doubao 插件源码 lib/doubao-quota-DLh2lZvL.js:4332
 *   （fetchQuota，2026-11-07 实测：cookie 鉴权即可，**不需要 a_bogus/msToken 签名**）
 *
 * 今日消耗 —— 官方用量时间线：
 *   POST https://www.doubao.com/alice/commerce/usage/timeline/
 *   body {"page_size":20[,"category":N,"cursor":"..."]}
 *   → data.entries[].usage.{occurred_at_ms, quota_source.display_text}
 *   出处：www.doubao.com/member/quota-balance-detail 页 JS
 *   `member/static/js/async/3491.62d93628.js` 的 AGWGetUsageTimeline()（接口定义），
 *   `member/static/js/async/member_quota-usage-detail/page.c6a825a3.js` 的 em()
 *   （consumption = quota_source.display_text）。
 *   2026-12-02 本机真实登录态实测：category=7 的 display_text 为「2.54」这类额度数值，
 *   category=3（免费）为「免费」，不是数值，不计入；按 occurred_at_ms 自然日汇总。
 *
 * 辅助数据源 —— 签到活动详情：
 *   POST https://www.doubao.com/alice/ug/campaign/v3/detail/
 *   body {"campaign_group_code":"pc_incentive_task_mvp_v3", "AgwCommonParam":{...}}
 *   → data.tasks[] 内 daily_checkin / daily_signin 节点
 *   出处：官网 desktop_online_web bundle（GetCampaignV3Detail，2026-12-01 抓取）
 *   注意：此接口官方实现带 AgwCommonParam（风控公共参数），缺失时服务端会拒；
 *         故仅作补充，取不到不影响主数据源。
 *
 * 领取（签到动作）—— 直连官方接口：
 *   POST https://www.doubao.com/alice/ug/campaign/landing/checkin
 *   body {}（scene / biz_params 均可省略，服务端不校验）
 *   → data.{checked_in, continuous_days, reward_amount, reward_status, idempotent, checkin_date}
 *
 *   **重要更正（2026-12-02 本机实测）**：此前判断「此接口需官方 SDK 的
 *   biz_params/AgwCommonParam、被风控拦（710010702）」是**错的**。
 *   真实情况是 710010702 的唯一触发条件是 **URL 上没挂客户端安装标识 query**
 *   ——同一个 body、同一个 Cookie，带 query 必返 code=0，不带 query 必返
 *   710010702。最小可用 query = aid + web_platform + use-olympus-account
 *   + device_id + web_id（App 侧 ClientIdentity 的参数集已完全覆盖）。
 *   对照实验（本机真实凭据，2026-12-02）：
 *     A) App 参数集 + msToken → 200 code=0 checked_in=true reward_amount=200
 *     B) App 参数集无 msToken → 200 code=0（msToken 非必需）
 *     C) 最小五参数集        → 200 code=0
 *     D) 完全不带 query       → 200 code=710010702 data=null
 *   因此不再需要 WebView 驱动官网页面，也不伪造任何 SDK 字段。
 *
 * 风控边界：业务码 710010702（缺客户端安装标识）/ 710012001（登录过期）/
 * 710022004（人机验证）一律如实上报，不伪装成已签或 0 天。
 */
object DoubaoClient {

    private const val BASE = "https://www.doubao.com"
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/147.0.0.0 Safari/537.36 SamanthaDoubao/2.31.4"

    /**
     * 客户端身份参数（query）。
     *
     * 根因（2026-12-01）：quota/summary 接口**必须**带 query 参数才返回业务数据。
     * 本机插件源码 `doubao-quota-DLh2lZvL.js:2630` 的 buildQueryUrl() 证实：
     *   `{endpoint}?{CLIENT_PARAMS}&web_tab_id={uuid}[&msToken={msToken}]`
     * 其中 CLIENT_PARAMS = aid / version_code / pc_version / device_id / web_id /
     * tea_uuid / device_platform / doubao_device_platform / web_platform / region /
     * samantha_web / use-olympus-account 等。缺这些参数时服务端返回空 data，
     * 于是 App 侧表现为「刷新未取到信息」（本机插件实测能取到 40/3000）。
     *
     * device_id / web_id / tea_uuid 是**客户端安装标识**（每个安装一份、随机生成后持久化），
     * 不是账号凭据——官方客户端也是本地随机生成。这里按同样规则本地生成并持久化，
     * 避免每次请求都变（风控会视为异常）。
     *
     * 实际拼装见 ClientIdentity.queryParams()，在 post() 里按请求组装。
     */

    /** 签到活动组编码（社区实测口径，官网 bundle 未硬编码，由落地页下发）。 */
    private const val SCENE = "pc_incentive_task_mvp_v3"

    /** 签到接口：直连官方 landing/checkin（2026-12-02 实测 code=0，200 额度）。 */
    private const val CHECKIN_URL = "$BASE/alice/ug/campaign/landing/checkin"

    /** 今日消耗：官方额度用量时间线（官网「额度消耗明细」页同源接口）。 */
    private const val USAGE_TIMELINE_URL = "$BASE/alice/commerce/usage/timeline/"

    /** 风控码：请求缺少客户端安装标识 query（不是「页面 SDK 风控」）。 */
    private const val CODE_RISK_BLOCKED = 710010702
    /** 登录态失效。 */
    private const val CODE_LOGIN_INVALID = 710012001
    /** 人机验证 / 频控。 */
    private const val CODE_RISK_CHALLENGE = 710022004

    data class DoubaoState(
        val loaded: Boolean,           // 主数据源是否成功
        val checkedInToday: Boolean?,  // null = 未取到
        val continuousDays: Int,       // -1 = 未取到
        val todayReward: Long,         // -1 = 未取到
        val incentiveTotal: Long = -1L,   // 活动赠送额度累计（总额度）
        val incentiveUsed: Long = -1L,    // 活动赠送额度已用
        val todayUsed: Double = -1.0,     // 今日消耗，-1 = 未取到
        val updatedAt: Long = 0L,
        val error: String = ""
    ) {
        companion object {
            val UNKNOWN = DoubaoState(
                loaded = false, checkedInToday = null, continuousDays = -1,
                todayReward = -1, todayUsed = -1.0
            )
        }
    }

    // ---------- 状态查询 ----------

    /**
     * 主流程：签到接口（权威签到态）+ 额度接口（权威额度池）+ 用量时间线（今日消耗）。
     *
     * 三个来源任意一个成功即可展示；都失败时如实给出原因。
     *
     * 注意：**没有只读的签到状态接口**（2026-12-02 实测 status/detail/records
     * 全部 404），唯一能拿到 checked_in / continuous_days / reward_amount 的
     * 接口就是 landing/checkin 本身。它按天幂等（当天已签时返回
     * idempotent=true 且不再发奖），因此「刷新状态」顺带完成补签是安全的，
     * 且这正是本 App 想要的每日签到行为。
     *
     * @param context 用于读取/生成本安装的客户端标识（见 ClientIdentity）。
     */
    fun fetchState(context: Context, cookie: String): DoubaoState {
        val checkin = try {
            fetchCheckinState(context, cookie)
        } catch (e: Exception) {
            null
        }
        val incentive = try {
            fetchIncentiveQuota(context, cookie)
        } catch (e: Exception) {
            null
        }
        val usage = fetchTodayUsage(context, cookie)

        return when {
            checkin != null -> checkin.copy(
                incentiveTotal = incentive?.total ?: checkin.incentiveTotal,
                incentiveUsed = incentive?.used ?: checkin.incentiveUsed,
                todayUsed = usage.total,
                error = joinErrors(incentive?.error ?: checkin.error, usage.error)
            )
            incentive != null -> DoubaoState(
                loaded = true,
                checkedInToday = null,   // 签到态未取到，不猜
                continuousDays = -1,
                todayReward = -1L,
                incentiveTotal = incentive.total,
                incentiveUsed = incentive.used,
                todayUsed = usage.total,
                error = joinErrors(incentive.error, usage.error)
            )
            else -> DoubaoState(
                loaded = false, checkedInToday = null, continuousDays = -1,
                todayReward = -1, todayUsed = usage.total,
                error = joinErrors("两个签到数据源都未取到：签到接口与额度接口均失败", usage.error)
            )
        }
    }

    private fun joinErrors(vararg parts: String?): String =
        parts.map { it.orEmpty().trim() }.filter { it.isNotBlank() }.distinct().joinToString("；")

    /**
     * 今日消耗：按自然日汇总官方用量时间线里的额度数值。
     *
     * 官方口径（2026-12-02 本机真实登录态实测）：
     * - `data.entries[].entry_type=1` 是消耗记录，`2` 是重置记录，不计入；
     * - `usage.occurred_at_ms` 是发生时间；
     * - `usage.quota_source.display_text` 是本次消耗的额度数值（如「2.54」），
     *   免费记录显示「免费」，不是数值，不计入；
     * - 条目按时间倒序，出现早于今日 00:00 的记录即可停止翻页。
     *
     * 任一分类拉取失败就把 total 置为 -1（UI 显示「—」），不返回不完整的合计。
     */
    data class UsageResult(val total: Double, val error: String = "")

    private fun fetchTodayUsage(context: Context, cookie: String): UsageResult {
        return try {
            val firstRaw = post(
                USAGE_TIMELINE_URL, context, cookie, """{"page_size":20}""",
                referer = "$BASE/member/quota-usage-detail"
            )
            val firstRoot = JSONObject(firstRaw)
            val code = firstRoot.optInt("code", -1)
            if (code != 0) {
                val msg = firstRoot.optString("msg").ifBlank { firstRoot.optString("message") }
                return UsageResult(-1.0, riskText(code, msg) + "（今日消耗）")
            }
            val firstData = findValue(firstRoot, "data") as? JSONObject
                ?: return UsageResult(-1.0, "今日消耗：用量时间线未返回 data")

            val categories = mutableListOf<Int>()
            when (val cats = findValue(firstData, "categories")) {
                is JSONArray -> for (i in 0 until cats.length()) {
                    cats.opt(i)?.let { parseCategory(it) }?.let { categories.add(it) }
                }
                is Number -> parseCategory(cats)?.let { categories.add(it) }
                is JSONObject -> parseCategory(cats.opt("category"))?.let { categories.add(it) }
            }
            // 服务端没下发分类时，用不带 category 的请求读全量。
            if (categories.isEmpty()) categories.add(0)

            val (start, end) = todayRangeMillis()
            var total = 0.0
            for (category in categories) {
                var cursor: String? = null
                var page = 0
                while (page < 50) {
                    val body = JSONObject().apply {
                        put("page_size", 20)
                        if (category != 0) put("category", category)
                        if (!cursor.isNullOrBlank()) put("cursor", cursor)
                    }.toString()
                    val raw = post(
                        USAGE_TIMELINE_URL, context, cookie, body,
                        referer = "$BASE/member/quota-usage-detail"
                    )
                    val root = JSONObject(raw)
                    val pageCode = root.optInt("code", -1)
                    if (pageCode != 0) {
                        val msg = root.optString("msg").ifBlank { root.optString("message") }
                        return UsageResult(-1.0, riskText(pageCode, msg) + "（今日消耗分类 $category）")
                    }
                    val data = findValue(root, "data") as? JSONObject
                        ?: return UsageResult(-1.0, "今日消耗：分类 $category 未返回 data")
                    val entries = when (val arr = findValue(data, "entries")) {
                        is JSONArray -> arr
                        is JSONObject -> JSONArray().apply { put(arr) }
                        else -> JSONArray()
                    }
                    var reachedOlderDay = false
                    for (i in 0 until entries.length()) {
                        val entry = entries.optJSONObject(i) ?: continue
                        // 1 = USAGE，2 = RESET；重置不是消耗。
                        if (entry.optInt("entry_type", -1) != 1) continue
                        val usage = findValue(entry, "usage") as? JSONObject ?: continue
                        val occurred = usage.optLong("occurred_at_ms", -1L)
                        if (occurred < 0) return UsageResult(-1.0, "今日消耗：明细缺少 occurred_at_ms")
                        if (occurred < start) {
                            reachedOlderDay = true
                            break
                        }
                        if (occurred >= end) continue
                        val source = findValue(usage, "quota_source") as? JSONObject ?: continue
                        val amount = parseAmount(firstString(source, "display_text")) ?: continue
                        if (amount > 0) total += amount
                    }
                    if (reachedOlderDay) break
                    cursor = firstString(data, "next_cursor")
                    if (cursor.isBlank() || !data.optBoolean("has_more", false)) break
                    page++
                }
            }
            UsageResult(total)
        } catch (e: Exception) {
            UsageResult(-1.0, "今日消耗：${e.message ?: "未知错误"}")
        }
    }

    private fun parseCategory(value: Any?): Int? = when (value) {
        is Number -> value.toInt()
        is String -> value.toIntOrNull()
        else -> null
    }

    /** 本地自然日区间（左闭右开），用于口径一致的「今日」。 */
    private fun todayRangeMillis(): Pair<Long, Long> {
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        val start = cal.timeInMillis
        cal.add(Calendar.DAY_OF_MONTH, 1)
        return start to cal.timeInMillis
    }

    /** 活动赠送额度（签到奖励的实际额度池）。 */
    data class IncentiveQuota(val total: Long, val used: Long, val error: String = "")

    private fun fetchIncentiveQuota(context: Context, cookie: String): IncentiveQuota? {
        val raw = post(
            "$BASE/alice/commerce/sale/subscription/quota/summary/",
            context,
            cookie,
            """{"product_line":"membership"}""",
            referer = "chrome://doubao-chat/"
        )
        val root = JSONObject(raw)
        val code = root.optInt("code", -1)
        if (code != 0 && code != -1) {
            val msg = root.optString("msg").ifBlank { root.optString("message") }
            throw IllegalStateException(riskText(code, msg))
        }
        val data = findValue(root, "data") as? JSONObject ?: return IncentiveQuota(-1L, -1L, "额度接口未返回 data")
        val section = findValue(data, "incentive_quota_section") as? JSONObject
            ?: return IncentiveQuota(-1L, -1L, "额度接口未返回 incentive_quota_section（该账号可能无活动赠送额度）")
        val groups = findValue(section, "window_limit_groups")
        val limits = when (groups) {
            is JSONArray -> groups
            is JSONObject -> JSONArray().apply { put(groups) }
            else -> JSONArray()
        }
        var total = -1L
        var used = -1L
        for (i in 0 until limits.length()) {
            val group = limits.optJSONObject(i) ?: continue
            val ws = findValue(group, "window_limits")
            val arr = when (ws) {
                is JSONArray -> ws
                is JSONObject -> JSONArray().apply { put(ws) }
                else -> JSONArray()
            }
            for (j in 0 until arr.length()) {
                val w = arr.optJSONObject(j) ?: continue
                // window_type 3 = 活动赠送额度（签到奖励落点）；4 = 套餐额度（不是签到）
                if (w.optInt("window_type", -1) != 3) continue
                val t = parseAmount(w.opt("total_amount"))
                val u = parseAmount(w.opt("used_amount"))
                if (t != null) total = t.toLong()
                if (u != null) used = u.toLong()
            }
        }
        if (total < 0 && used < 0) {
            return IncentiveQuota(-1L, -1L, "额度接口未返回 window_type=3 的活动额度")
        }
        return IncentiveQuota(total, used)
    }

    /**
     * 签到接口（唯一权威签到态来源）。
     *
     * 响应（2026-12-02 本机实测）：
     *   {"data":{"checked_in":true,"checkin_date":"2026-12-02","continuous_days":1,
     *            "idempotent":true,"reward_amount":200,"reward_code":"quota_grant",
     *            "reward_status":3,"reward_type":"quota_grant"},"code":0}
     *
     * - checked_in     今日是否已签
     * - continuous_days 连续签到天数
     * - reward_amount  今日获得（签到奖励，官方规则 200，周一翻倍 400）
     * - idempotent     当天已签时为 true（重复调用不会重复发奖）
     *
     * 该接口按天幂等，所以它同时也是「领取」动作。
     */
    private fun fetchCheckinState(context: Context, cookie: String): DoubaoState {
        val raw = post(CHECKIN_URL, context, cookie, "{}")
        val root = JSONObject(raw)
        val code = root.optInt("code", -1)
        if (code != 0) {
            val msg = root.optString("msg").ifBlank { root.optString("message") }
            throw IllegalStateException(riskText(code, msg))
        }
        val data = findValue(root, "data") as? JSONObject
            ?: return DoubaoState(loaded = false, checkedInToday = null, continuousDays = -1, todayReward = -1,
                error = "签到接口未返回 data（响应：${raw.take(160)}）")
        val checked = optNullableBool(data, "checked_in")
        val days = data.optInt("continuous_days", -1)
        val reward = data.optLong("reward_amount", -1L)
        return DoubaoState(
            loaded = true,
            checkedInToday = checked,
            continuousDays = days,
            todayReward = reward,
            error = ""
        )
    }

    /**
     * 领取今日签到。
     *
     * 与 fetchCheckinState 同一接口（服务端按天幂等：今天已签则直接返回既有
     * 状态，idempotent=true，不会重复发奖）。返回给 UI 的结果里：
     *   - already=true 表示今天本来就已签（本次调用未额外发奖）
     *   - already=false 表示本次调用完成了签到并发放了 reward 额度
     */
    fun checkin(context: Context, cookie: String): CheckinResult {
        return try {
            val raw = post(CHECKIN_URL, context, cookie, "{}")
            val root = JSONObject(raw)
            val code = root.optInt("code", -1)
            if (code != 0) {
                val msg = root.optString("msg").ifBlank { root.optString("message") }
                return CheckinResult.Failed(riskText(code, msg))
            }
            val data = findValue(root, "data") as? JSONObject
                ?: return CheckinResult.Failed("签到接口未返回 data")
            val checked = optNullableBool(data, "checked_in") ?: false
            val days = data.optInt("continuous_days", -1)
            val reward = data.optLong("reward_amount", -1L)
            // idempotent=true 表示服务端认为当天此前已签，本次未再发奖
            val already = data.optBoolean("idempotent", false)
            if (checked) {
                CheckinResult.Success(
                    continuousDays = days,
                    reward = reward,
                    alreadySigned = already,
                    checkinDate = data.optString("checkin_date")
                )
            } else {
                CheckinResult.Failed("签到接口返回 checked_in=false（code=$code）")
            }
        } catch (e: Exception) {
            CheckinResult.Failed(e.message ?: "未知错误")
        }
    }

    /** 签到结果。 */
    sealed class CheckinResult {
        data class Success(
            val continuousDays: Int,
            val reward: Long,
            val alreadySigned: Boolean,
            val checkinDate: String
        ) : CheckinResult()

        data class Failed(val reason: String) : CheckinResult()
    }

    // ---------- 领取 ----------
    //
    // 签到动作就是 landing/checkin 本身（见上方 checkin()），按天幂等。
    // 不再需要 WebView 驱动官网页面，也不伪造任何 SDK 字段。

    // ---------- HTTP ----------

    /**
     * 发请求。
     *
     * **必须带 query 参数**：豆包这些接口要求 URL 上挂客户端安装标识
     * （aid / device_id / web_id / tea_uuid / device_platform / …）+ web_tab_id，
     * 否则服务端返回空 data。取值与拼装口径见 ClientIdentity 与本机插件
     * `doubao-quota-DLh2lZvL.js:2630` 的 buildQueryUrl()。
     */
    private fun post(
        url: String,
        context: Context,
        cookie: String,
        body: String,
        referer: String = "$BASE/pc/agent-explore"
    ): String {
        val msToken = extractCookieValue(cookie, "msToken")
        val params = LinkedHashMap(ClientIdentity.queryParams(context, msToken))
        params["web_tab_id"] = ClientIdentity.webTabId()
        val fullUrl = url + "?" + params.entries.joinToString("&") { (k, v) ->
            "$k=" + java.net.URLEncoder.encode(v, "UTF-8")
        }

        val connection = URL(fullUrl).openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.connectTimeout = 20000
        connection.readTimeout = 20000
        connection.setRequestProperty("Accept", "application/json, text/plain, */*")
        connection.setRequestProperty("accept-language", "zh-CN,zh;q=0.9")
        connection.setRequestProperty("User-Agent", UA)
        connection.setRequestProperty("Content-Type", "application/json")
        connection.setRequestProperty("Cookie", cookie)
        connection.setRequestProperty("Origin", BASE)
        connection.setRequestProperty("Referer", referer)
        // 与官网 bundle 一致的客户端标识头（部分接口会校验来源形态）
        connection.setRequestProperty("sec-ch-ua", "\"Chromium\";v=\"147\", \"Not.A/Brand\";v=\"8\"")
        connection.setRequestProperty("sec-ch-ua-mobile", "?0")
        connection.setRequestProperty("sec-ch-ua-platform", "\"Windows\"")
        connection.setRequestProperty("sec-fetch-dest", "empty")
        connection.setRequestProperty("sec-fetch-mode", "cors")
        connection.setRequestProperty("sec-fetch-site", "same-origin")
        connection.setRequestProperty("agw-js-conv", "str")
        connection.setRequestProperty("x-flow-trace", "${UUID.randomUUID().toString().replace("-", "")}-${UUID.randomUUID().toString().replace("-", "")}-01")
        connection.doOutput = true
        connection.outputStream.use { it: OutputStream -> it.write(body.toByteArray(StandardCharsets.UTF_8)) }
        val code = connection.responseCode
        val stream = if (code in 200..299) connection.inputStream else connection.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
        if (code !in 200..299) throw IllegalStateException("HTTP $code: ${text.take(200)}")
        return text
    }

    /** 从 Cookie 串里取某个键的值（Cookie 串形如 "a=1; b=2"）。 */
    private fun extractCookieValue(cookie: String, name: String): String? {
        for (part in cookie.split(';')) {
            val trimmed = part.trim()
            if (trimmed.startsWith("$name=")) return trimmed.substring(name.length + 1)
        }
        return null
    }

    // ---------- 文本 ----------

    /** 把服务端业务码翻译成人话；不伪造任何状态。 */
    private fun riskText(code: Int, msg: String): String {
        val suffix = if (msg.isNotBlank()) "：$msg" else ""
        return when (code) {
            CODE_RISK_BLOCKED ->
                "服务端拒绝（710010702）$suffix——请求缺少客户端安装标识 query 参数；" +
                    "请点「刷新状态」重试，若仍失败说明该接口口径已变更"
            CODE_LOGIN_INVALID ->
                "登录态已失效（710012001）$suffix——请重新登录豆包账号"
            CODE_RISK_CHALLENGE ->
                "触发风控/人机验证（710022004）$suffix——请在豆包网页完成验证后再试"
            else -> "服务端返回 code=$code$suffix"
        }
    }

    // ---------- JSON 兜底 ----------

    /** 兼容 optBoolean 对 JSON null 的处理：null 时返回 null 表示「未取到」。 */
    private fun optNullableBool(node: JSONObject, key: String): Boolean? {
        if (!node.has(key)) return null
        val value = node.opt(key)
        return when (value) {
            is Boolean -> value
            is String -> value.toBooleanStrictOrNull() ?: return null
            is Number -> value.toInt() != 0
            else -> null
        }
    }

    /** 额度字段是带千分位的字符串（如 "2,100"），取不到返回 null 而不是 0。 */
    private fun parseAmount(value: Any?): Double? {
        return when (value) {
            is Number -> {
                val d = value.toDouble()
                if (d.isFinite()) d else null
            }
            is String -> {
                val digits = value.replace(Regex("[^0-9.]"), "")
                if (digits.isEmpty()) null else digits.toDoubleOrNull()
            }
            else -> null
        }
    }

    private fun findValue(node: Any?, key: String): Any? {
        when (node) {
            is JSONObject -> {
                if (node.has(key)) {
                    val value = node.opt(key)
                    if (value != null && value != JSONObject.NULL) return value
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    val found = findValue(node.opt(keys.next()), key)
                    if (found != null) return found
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    val found = findValue(node.opt(i), key)
                    if (found != null) return found
                }
            }
        }
        return null
    }

    private fun firstString(node: Any?, key: String): String = when (val value = findValue(node, key)) {
        is String -> value
        else -> ""
    }
}
