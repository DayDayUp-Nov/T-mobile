package com.example.wbaccount

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 天翼 AI TeleAgent（星辰超级智能体）签到客户端。
 *
 * 接口与鉴权口径（出处：本机 dsh-connect-teleagent 插件源码 lib/service.js，
 * 2026-11-04 wire-verified；非官方文档，非公开接口随时可能改版）：
 *   - 签到状态（v2，插件口径）：GET {API}/user/portal/companyStore/v2/checkDayTask
 *     data.daily_task.{daily_claimable_points, total_claim_days,
 *                      total_claimed_points, claimed_today, button_text}
 *   - 签到状态（v3，**官网现行口径**）：GET {API}/user/portal/companyStore/v3/checkDayTask?theme=light
 *     data.activity_data[] 活动列表，每项含
 *       {activity_title, activity_subtitle, action_status, action_text,
 *        action_type, jump_url, is_main_activity, visible}
 *     action_status 取值：completed（已完成）/ incomplete、not_joined、fixed（可领取）
 *     出处：官网 taweb.js 的 gn.NEW_ACTIVE_DAYTASK_V3 与福利社渲染逻辑
 *   - 领取：    GET {API}/user/portal/companyStore/checkTask?type=daily_login
 *     （官方客户端就是 GET，不是 POST；领取后回查状态拿权威结论）
 *   - 积分余额：GET {API}/user/portal/companyStore/userCenter
 *     data.current_points_balance（字符串，两位小数）
 *   - 今日消耗：GET {API}/user/portal/usage/stats/overview?startDate=YYYY-MM-DD&endDate=YYYY-MM-DD
 *     data.summary.pointsUsed（官网 taweb.js 的 USAGE_QUOTA_OVERVIEW + summary 字段）
 *   - 账号验证：GET {API}/cowork/user_info → accountId / nickname
 *   - 鉴权：X-Token 头。凭据真身是官网 Cookie `operationToken`（值形如 `<tenant>:<JWT>`）；
 *     2026-12-01 本机实测：传「租户:JWT」或裸 JWT 均返回 200，租户前缀不敏感。
 *     业务接口不需要推理接口那套 HMAC 签名；网关路由头建议齐（sign.js:171-184）：
 *     X-App-Version=2.5.0 / X-Superagent-Timestamp(秒) / X-Superagent-Nonce(UUID) /
 *     X-Route-Target=ops-gateway。实测官网口径的 X-Timestamp/X-Nonce 亦可。
 *     注意：X-Superagent-Nonce 不可复用（复用会被网关判为重放，返回 401）。
 *
 * 失败一律抛异常或返回未取到状态，界面显示「—」，不伪装成已签或 0。
 */
object TeleagentClient {

    private const val API = "https://agent.teleai.com.cn/superCowork/sapi"
    private const val UA = "super-agent/1.0"
    // 业务接口完整请求头（出处：本机 dsh-connect-teleagent 插件 sign.js:171-184，
    // wire-verified 2026-11-04）：网关按 X-Route-Target 路由，缺头会被拒。
    private const val APP_VERSION = "2.5.0"
    private const val ROUTE_TARGET = "ops-gateway"

    data class TeleagentState(
        val loaded: Boolean,
        val claimedToday: Boolean?,
        val dailyClaimable: Long,   // -1 = 未取到
        val totalClaimDays: Int,    // -1 = 未取到
        val totalClaimedPoints: Long, // -1 = 未取到
        val pointsBalance: Double, // -1 = 未取到
        val todayUsedPoints: Double = -1.0, // 今日消耗，-1 = 未取到
        val todayClaimedPoints: Long = -1L,  // 今日已领积分，-1 = 未取到
        val claimUrl: String = "",            // v3 活动下发的领取路径（权威）
        val nickname: String = "",
        val error: String = "",
        val updatedAt: Long = 0L   // UI 层刷新时间戳（节流用）
    ) {
        companion object {
            val UNKNOWN = TeleagentState(
                loaded = false, claimedToday = null, dailyClaimable = -1,
                totalClaimDays = -1, totalClaimedPoints = -1, pointsBalance = -1.0
            )
        }
    }

    sealed class ClaimResult {
        data class Success(val claimed: Boolean, val days: Int, val points: Long) : ClaimResult()
        data class Failed(val reason: String) : ClaimResult()
    }

    /** 登录态验证 + 账号信息：X-Token 有效时返回昵称，无效抛异常。 */
    fun fetchUserInfo(token: String): String {
        val data = get("$API/cowork/user_info", token)
        val root = JSONObject(data)
        val payload = findValue(root, "data") as? JSONObject ?: root
        val nickname = firstString(payload, "nickname")
            .ifBlank { firstString(payload, "accountName") }
            .ifBlank { firstString(payload, "userName") }
            .ifBlank { "TeleAgent" }
        val accountId = firstString(payload, "accountId").ifBlank { firstString(payload, "userId") }
        if (accountId.isBlank()) throw IllegalStateException("user_info 未返回账号信息，token 可能已失效")
        return nickname
    }

    /**
     * 签到状态 + 积分余额 + 今日消耗。
     *
     * 数据源策略（2026-12-01 取证修正）：
     *   - 签到状态：**v3 优先**（官网现行口径，返回 activity_data 活动列表），
     *     v2 作为兜底（插件 wire-verified 口径，返回 daily_task）。
     *     只用 v2 的问题：官网已切到 v3，v2 的 daily_task 可能不再下发，
     *     于是连续签到天数/已领状态全取不到 → 界面显示「—」。
     *   - 积分余额 / 今日消耗：各自独立接口，失败不影响其它字段。
     *
     * 任一数据源取到即展示对应的真实值；取不到的一律保持 -1（界面显示「—」）。
     */
    fun fetchState(token: String): TeleagentState {
        var balance = -1.0
        var balanceError = ""
        try {
            val center = get("$API/user/portal/companyStore/userCenter", token)
            val centerData = findValue(JSONObject(center), "data")
            balance = when (centerData) {
                is String -> centerData.trim().toDoubleOrNull() ?: -1.0
                else -> firstNumber(centerData, "current_points_balance")
                    ?: firstNumber(centerData, "currentPointsBalance")
                    ?: firstNumber(centerData, "points_balance")
                    ?: -1.0
            }
            if (balance < 0) balanceError = "余额未取到"
        } catch (e: Exception) {
            balanceError = "余额接口失败：${e.message ?: "未知"}"
        }

        var todayUsed = -1.0
        var usedError = ""
        try {
            todayUsed = fetchTodayUsed(token)
        } catch (e: Exception) {
            usedError = "消耗接口失败：${e.message ?: "未知"}"
        }

        // 签到状态：v3 优先，失败回落 v2
        var claimed: Boolean? = null
        var dailyClaimable = -1L
        var totalDays = -1
        var totalPoints = -1L
        var claimUrl = ""
        var statusError = ""
        var loaded = false

        try {
            val v3 = parseActivityState(get("$API/user/portal/companyStore/v3/checkDayTask?theme=light", token))
            if (v3 != null) {
                loaded = true
                claimed = v3.claimedToday
                dailyClaimable = v3.dailyClaimable
                totalDays = v3.totalClaimDays
                totalPoints = v3.totalClaimedPoints
                claimUrl = v3.claimUrl
            }
        } catch (e: Exception) {
            statusError = "v3 状态接口失败：${e.message ?: "未知"}"
        }

        // v3 没给出关键字段时用 v2 补齐（两者字段互补）
        if (!loaded || claimed == null || totalDays < 0) {
            try {
                val raw = get("$API/user/portal/companyStore/v2/checkDayTask", token)
                val root = JSONObject(raw)
                val data = findValue(root, "data")
                val task = (findValue(data, "daily_task") as? JSONObject) ?: JSONObject()
                val v2Claimed = optNullableBool(task, "claimed_today")
                val v2Days = task.optInt("total_claim_days", -1)
                if (!loaded || claimed == null) {
                    claimed = v2Claimed
                    loaded = true
                }
                if (totalDays < 0) totalDays = v2Days
                if (dailyClaimable < 0) dailyClaimable = task.optLong("daily_claimable_points", -1L)
                if (totalPoints < 0) totalPoints = task.optLong("total_claimed_points", -1L)
                if (statusError.isBlank()) statusError = ""
            } catch (e: Exception) {
                if (statusError.isBlank()) statusError = "签到状态接口失败：${e.message ?: "未知"}"
            }
        }

        // 仍未取到任何签到字段 → 状态未取到
        if (!loaded) {
            return TeleagentState(
                loaded = false, claimedToday = null, dailyClaimable = -1,
                totalClaimDays = -1, totalClaimedPoints = -1, pointsBalance = balance,
                todayUsedPoints = todayUsed,
                error = listOf(statusError, balanceError, usedError).filter { it.isNotBlank() }.joinToString("；")
            )
        }

        val errors = listOf(statusError, balanceError, usedError).filter { it.isNotBlank() }
        return TeleagentState(
            loaded = true,
            claimedToday = claimed,
            dailyClaimable = dailyClaimable,
            totalClaimDays = totalDays,
            totalClaimedPoints = totalPoints,
            pointsBalance = balance,
            todayUsedPoints = todayUsed,
            claimUrl = claimUrl,
            error = errors.joinToString("；")
        )
    }

    /**
     * v3 签到状态（官网现行口径）。
     *
     * 返回结构（官网 taweb.js 福利社渲染逻辑取证）：
     *   data.activity_data[] —— 每项活动：
     *     action_status: completed（已完成）/ incomplete、not_joined、fixed（可领取）
     *     action_text:   按钮文案（如「立即签到」「今日已领」）
     *     activity_title / activity_subtitle: 文案
     *     is_main_activity: 是否主活动（主活动在官网上就是「每日签到」那条）
     *
     * 「连续签到天数」「今日已领」在 v3 里**没有独立数值字段**，
     * 只有活动状态与按钮文案——所以这里只如实映射能确证的：
     *   claimedToday：主活动（或唯一活动）status 为 completed → true；
     *                action_text 含「已领」→ true；状态不可判 → null（未取到）。
     *   totalClaimDays / dailyClaimable / totalClaimedPoints：v3 不提供 → 保持 -1，
     *                由 v2 兜底补齐；v2 也没有则界面显示「—」，不推算不伪造。
     */
    private data class ActivityState(
        val claimedToday: Boolean?,
        val dailyClaimable: Long = -1L,
        val totalClaimDays: Int = -1,
        val totalClaimedPoints: Long = -1L,
        val claimUrl: String = ""
    )

    private fun parseActivityState(raw: String): ActivityState? {
        val root = JSONObject(raw)
        val code = root.optInt("code", -1)
        if (code != 0 && code != 200) {
            val msg = root.optString("msg").ifBlank { root.optString("message") }
            throw IllegalStateException("HTTP 业务码 $code${if (msg.isNotBlank()) "：$msg" else ""}")
        }
        val data = findValue(root, "data") ?: return null
        val activities = when (val node = findValue(data, "activity_data")) {
            is JSONArray -> node
            is JSONObject -> JSONArray().apply { put(node) }
            else -> JSONArray()
        }
        if (activities.length() == 0) return null

        // 主活动优先（官网就是主活动那一条代表「每日签到」）；没有主活动则取第一条可见的
        var picked: JSONObject? = null
        for (i in 0 until activities.length()) {
            val activity = activities.optJSONObject(i) ?: continue
            if (activity.optBoolean("visible", true) == false) continue
            if (picked == null) picked = activity
            if (activity.optBoolean("is_main_activity", false)) {
                picked = activity
                break
            }
        }
        val activity = picked ?: return null

        val status = activity.optString("action_status").trim()
        val actionText = activity.optString("action_text").trim()

        val claimed: Boolean? = when {
            status.equals("completed", ignoreCase = true) -> true
            actionText.contains("已领") || actionText.contains("已完成") -> true
            status.equals("incomplete", ignoreCase = true) ||
                status.equals("not_joined", ignoreCase = true) ||
                status.equals("fixed", ignoreCase = true) -> false
            actionText.contains("签到") -> false
            else -> null
        }

        // 领取路径：官网用 activity.jump_url 去掉 /superCowork/sapi 前缀后直接 GET
        // （taweb.js: `const W=T.jump_url.replace("/superCowork/sapi",""); await xr(W)`）。
        // 这是官网自己下发的权威领取入口，比硬编码 checkTask?type=daily_login 更可靠。
        val claimUrl = activity.optString("jump_url").trim()
            .replace("/superCowork/sapi", "")
            .trim()

        return ActivityState(claimedToday = claimed, claimUrl = claimUrl)
    }

    /**
     * 今日消耗积分。
     *
     * 出处：官网 taweb.js 的 USAGE_QUOTA_OVERVIEW = "/user/portal/usage/stats/overview"，
     * summary 字段含 {taskCount, callCount, pointsUsed}；
     * 日期格式由官网 Fo() 生成，形如 "2026-12-01"（本地时区的今天）。
     */
    private fun fetchTodayUsed(token: String): Double {
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())
        val raw = get("$API/user/portal/usage/stats/overview?startDate=$today&endDate=$today", token)
        val root = JSONObject(raw)
        val code = root.optInt("code", -1)
        if (code != 0 && code != 200) {
            val msg = root.optString("msg").ifBlank { root.optString("message") }
            throw IllegalStateException("业务码 $code${if (msg.isNotBlank()) "：$msg" else ""}")
        }
        val data = findValue(root, "data")
        val summary = findValue(data, "summary") ?: data
        val used = firstNumber(summary, "pointsUsed")
            ?: firstNumber(summary, "points_used")
            ?: firstNumber(summary, "usedPoints")
            ?: -1.0
        if (used < 0) throw IllegalStateException("响应未返回 summary.pointsUsed")
        return used
    }

    /**
     * 领取每日签到，领取后回查权威状态。
     *
     * 领取入口优先用官网 v3 活动下发的 jump_url（官网自己就是这么点的，
     * taweb.js: `xr(jump_url.replace("/superCowork/sapi",""))`）；
     * 没有下发时回落到插件 wire-verified 的 `checkTask?type=daily_login`（GET，不是 POST）。
     */
    fun claimDaily(token: String, claimUrl: String = ""): ClaimResult {
        return try {
            val path = claimUrl.ifBlank { "$API/user/portal/companyStore/checkTask?type=daily_login" }
            get(path, token)
            val status = fetchState(token)
            if (status.claimedToday == true) {
                ClaimResult.Success(
                    claimed = true,
                    days = status.totalClaimDays,
                    points = status.totalClaimedPoints
                )
            } else {
                ClaimResult.Failed("领取后状态未确认为已领（claimed_today=${status.claimedToday}）")
            }
        } catch (e: Exception) {
            ClaimResult.Failed(e.message ?: "未知错误")
        }
    }
    // ---------- HTTP ----------

    /**
     * 发 GET 请求。
     *
     * url 可以是绝对地址，也可以是相对路径（相对路径按官网口径拼到 API 基址下，
     * 与官网 `xr()` 的 `BASE_URL + path` 行为一致）。
     */
    private fun get(url: String, token: String): String {
        val target = if (url.startsWith("http://") || url.startsWith("https://")) url else API + url
        val connection = URL(target).openConnection() as HttpURLConnection
        connection.requestMethod = "GET"
        connection.connectTimeout = 20000
        connection.readTimeout = 20000
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("User-Agent", UA)
        connection.setRequestProperty("X-Token", token)
        // 网关路由头（与本机验证过的插件一致；缺 X-Route-Target 会被网关拒绝）
        connection.setRequestProperty("X-App-Version", APP_VERSION)
        connection.setRequestProperty("X-Superagent-Timestamp", (System.currentTimeMillis() / 1000).toString())
        connection.setRequestProperty("X-Superagent-Nonce", java.util.UUID.randomUUID().toString())
        connection.setRequestProperty("X-Route-Target", ROUTE_TARGET)
        val code = connection.responseCode
        val stream = if (code in 200..299) connection.inputStream else connection.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
        if (code !in 200..299) throw IOException("HTTP $code: ${text.take(200)}")
        return text
    }

    // ---------- JSON 兜底 ----------

    private fun optNullableBool(node: JSONObject, key: String): Boolean? {
        if (!node.has(key)) return null
        return when (val value = node.opt(key)) {
            is Boolean -> value
            is String -> value.trim().toBooleanStrictOrNull()
            is Number -> value.toInt() != 0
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
            is org.json.JSONArray -> {
                for (i in 0 until node.length()) {
                    val found = findValue(node.opt(i), key)
                    if (found != null) return found
                }
            }
        }
        return null
    }

    private fun firstString(node: Any?, key: String): String =
        (findValue(node, key) as? String).orEmpty()

    private fun firstNumber(node: Any?, key: String): Double? {
        val value = findValue(node, key) ?: return null
        return when (value) {
            is Number -> value.toDouble()
            is String -> value.trim().takeIf { it.isNotEmpty() }?.toDoubleOrNull()
            else -> null
        }
    }
}
