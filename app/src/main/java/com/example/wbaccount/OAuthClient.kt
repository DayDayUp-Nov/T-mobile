package com.example.wbaccount

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.UUID

/** 授权已发出但服务端还没落库，稍后重试同一个 state 即可。 */
class LoginPending(val code: Int) : Exception("等待授权：$code")

/** 许可类/席位类终态拒绝，重试无效。 */
class LoginFatal(val code: Int, val reason: String) : Exception("$code $reason")

data class AuthChallenge(val state: String, val authUrl: String)
data class LoginResult(val uid: String, val nickname: String, val domain: String, val token: TokenBundle)

/**
 * 扫码登录客户端。
 *
 * 端点与请求头参照用户提供的 WorkBuddy 自动签到 v1.3.4 模块（bin/wbsign.sh）：
 *   1. POST /v2/plugin/auth/state?platform=workbuddy  取 state + authUrl
 *   2. 二维码内容是 authUrl，用 WorkBuddy App 扫码并在 App 内确认
 *   3. GET  /v2/plugin/auth/token?state=...          取 accessToken
 *   4. GET  /v2/plugin/login/account?state=...       取 uid / nickname / domain
 * 这些是第三方模块使用的非公开端点，不是开放平台 OAuth 2.1 文档接口，稳定性不保证。
 */
object OAuthClient {
    private const val API_BASE = "https://copilot.tencent.com"
    private const val TRAVEL_BASE = "https://www.workbuddy.cn"
    private const val DEFAULT_DOMAIN = "www.codebuddy.cn"
    private const val UA = "WorkBuddy/5.11.3 WorkBuddy/5.11.3 CLI/2.176.0"

    private val noAuthHeaders = mapOf(
        "X-No-User-Id" to "true",
        "X-No-Enterprise-Id" to "true",
        "X-No-Department-Info" to "true",
        "X-No-Authorization" to "true"
    )
    private val accountHeaders = mapOf(
        "X-Domain" to "www.workbuddy.cn",
        "X-No-User-Id" to "true",
        "X-No-Enterprise-Id" to "true",
        "X-No-Department-Info" to "true"
    )

    // ---------- 扫码登录 ----------

    fun requestAuthState(): AuthChallenge {
        val headers = mutableMapOf<String, String>()
        headers["X-Domain"] = "www.workbuddy.cn"
        headers["X-Custom-Channel-Id"] = "unknown"
        headers.putAll(noAuthHeaders)
        val raw = http(
            "POST",
            "$API_BASE/v2/plugin/auth/state?platform=workbuddy",
            body = "{}",
            headers = headers
        )
        val obj = JSONObject(raw)
        val state = firstString(obj, "state")
        val authUrl = firstString(obj, "authUrl")
        if (state.isBlank() || authUrl.isBlank()) {
            throw IllegalStateException(
                "授权端点未返回 state/authUrl：code=${firstLong(obj, "code")} ${firstString(obj, "msg")}".trim()
            )
        }
        return AuthChallenge(state, decorateAuthUrl(authUrl))
    }

    /** 按参考模块做法补齐 version 与 loginSessionId；不伪造设备指纹。 */
    private fun decorateAuthUrl(url: String): String {
        var result = url
        if (!result.contains("version=")) {
            result += (if (result.contains("?")) "&" else "?") + "version=5.11.3"
        }
        if (!result.contains("loginSessionId=")) {
            result += (if (result.contains("?")) "&" else "?") + "loginSessionId=${UUID.randomUUID()}"
        }
        return result
    }

    fun pollLogin(state: String): LoginResult {
        val tokenRaw = http(
            "GET",
            "$API_BASE/v2/plugin/auth/token?state=$state",
            headers = noAuthHeaders
        )
        val tokenObj = JSONObject(tokenRaw)
        val tokenCode = firstLong(tokenObj, "code").toInt()
        val accessToken = firstString(tokenObj, "accessToken").ifBlank {
            firstString(tokenObj, "access_token")
        }
        if (accessToken.isBlank()) {
            if (tokenCode == 11217 || tokenCode == 12151) throw LoginPending(tokenCode)
            if (tokenCode == 12005 || tokenCode == 11212 || tokenCode == 11216) {
                throw LoginFatal(tokenCode, firstString(tokenObj, "msg"))
            }
            throw IllegalStateException("取令牌失败 code=$tokenCode ${firstString(tokenObj, "msg")}".trim())
        }

        val accountRaw = http(
            "GET",
            "$API_BASE/v2/plugin/login/account?state=$state",
            token = accessToken,
            headers = accountHeaders
        )
        val accountObj = JSONObject(accountRaw)
        val accountCode = firstLong(accountObj, "code").toInt()
        if (accountCode == 12151 || accountCode == 11217) throw LoginPending(accountCode)
        if (accountCode == 12005 || accountCode == 11212 || accountCode == 11216) {
            throw LoginFatal(accountCode, firstString(accountObj, "msg"))
        }
        val uid = firstString(accountObj, "uid").ifBlank { firstString(tokenObj, "uid") }
        val nickname = firstString(accountObj, "nickname")
            .ifBlank { firstString(accountObj, "nickName") }
            .ifBlank { "WorkBuddy用户" }
        val domain = firstString(tokenObj, "domain").ifBlank { DEFAULT_DOMAIN }
        if (uid.isBlank()) throw IllegalStateException("账号信息未返回 uid")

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
        return LoginResult(uid, nickname, domain, token)
    }

    // ---------- 实时状态 ----------

    fun fetchState(token: TokenBundle): LiveState {
        val domain = token.domain.ifBlank { DEFAULT_DOMAIN }
        var state = LiveState()
        val errors = mutableListOf<String>()
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault())
            .format(java.util.Date())

        // 签到侧：官方字段是 today_credit，不存在 today_earned。
        // 「今日获得」的签到部分 = today_credit，且仅今日已签时计入。
        var todayCheckedIn = false
        var todayCredit = 0L
        try {
            val obj = JSONObject(
                http(
                    "POST",
                    "https://$domain/v2/billing/meter/checkin-activity-status",
                    token.accessToken,
                    "{}"
                )
            )
            todayCheckedIn = firstBool(obj, "today_checked_in")
            todayCredit = firstLong(obj, "today_credit")
            state = state.copy(
                totalCredits = firstLong(obj, "total_credits"),
                streakDays = firstLong(obj, "streak_days"),
                todayCheckedIn = todayCheckedIn,
                todayCredit = todayCredit,
                earnedCheckin = if (todayCheckedIn) todayCredit else 0L
            )
        } catch (e: Exception) {
            errors.add("签到状态：${e.message ?: "未知"}")
        }

        // 积分余额：POST /billing/meter/get-user-resource-summary（路径不带 /v2，带 /v2 会 404）
        // data.TotalCredits 与客户端顶部「剩余积分」一致；签到接口的 total_credits 是累计值，不是余额。
        try {
            val balanceHeaders = mutableMapOf<String, String>()
            if (token.openId.isNotBlank()) balanceHeaders["X-Account-Uid"] = token.openId
            val obj = JSONObject(
                http(
                    "POST",
                    "https://www.workbuddy.cn/billing/meter/get-user-resource-summary",
                    token.accessToken,
                    "{}",
                    balanceHeaders
                )
            )
            state = state.copy(creditBalance = firstDouble(obj, "TotalCredits"))
        } catch (e: Exception) {
            errors.add("积分余额：${e.message ?: "未知"}")
        }

        try {
            val obj = JSONObject(
                http("GET", "https://$domain/v2/activity/growth/buddy/info", token.accessToken)
            )
            // 参考模块取 name；location/buddy 作为兼容
            state = state.copy(
                buddy = firstString(obj, "name")
                    .ifBlank { firstString(obj, "buddy") }
            )
        } catch (e: Exception) {
            errors.add("猫咪信息：${e.message ?: "未知"}")
        }

        var serverNow = 0L
        try {
            val obj = JSONObject(
                http("GET", "$TRAVEL_BASE/activity/growth/buddy/travel/status", token.accessToken)
            )
            serverNow = firstLong(obj, "server_now")
            val arriveAt = firstLong(obj, "arrive_at")
            // arrive_at 是绝对时间戳，剩余秒数 = arrive_at - server_now（参考模块口径）
            val remaining = if (arriveAt > 0L && serverNow > 0L) (arriveAt - serverNow).coerceAtLeast(0L) else 0L
            // location 可能是嵌套对象 {"id":5,"name":"..."}，firstString 取不到，需下钻 name
            val locObj = findValue(obj, "location")
            val locName = firstString(locObj, "name")
                .ifBlank { firstString(obj, "travel_location") }
                .ifBlank { firstString(obj, "location") }
            state = state.copy(
                travelState = firstString(obj, "state"),
                travelLocation = locName,
                travelRemaining = remaining,
                travelReward = firstLong(obj, "reward_credit"),
                travelLimit = firstBool(obj, "daily_limit_reached")
            )
        } catch (e: Exception) {
            errors.add("旅行状态：${e.message ?: "未知"}")
        }

        // 今日旅行奖励：GET /travel/records，按 travel_date == 今天汇总 reward_credit。
        // 官方无聚合字段、无积分流水接口，这是参考模块验证过的精确口径。
        try {
            val obj = JSONObject(
                http("GET", "$TRAVEL_BASE/activity/growth/buddy/travel/records?page_size=100", token.accessToken)
            )
            val records = travelRecords(obj)
            var sum = 0L
            var count = 0
            records.forEach { rec ->
                val date = firstString(rec, "travel_date")
                if (date == today) {
                    sum += firstLong(rec, "reward_credit")
                    count++
                }
            }
            state = state.copy(earnedTravel = sum, travelRecordsToday = count)
        } catch (e: Exception) {
            errors.add("旅行记录：${e.message ?: "未知"}")
        }

        // 今日获得合计 = 签到积分（今日已签才计入）+ 今日旅行奖励
        val total = state.earnedCheckin + state.earnedTravel
        return state.copy(
            todayEarned = total,
            error = errors.joinToString("；"),
            updatedAt = System.currentTimeMillis()
        )
    }

    /** 旅行记录负载形态：{records:[...]} 或 {data:{records:[...]}} 或直接数组。 */
    private fun travelRecords(node: Any?): List<JSONObject> {
        when (node) {
            is JSONArray -> return (0 until node.length()).mapNotNull { node.optJSONObject(it) }
            is JSONObject -> {
                val data = findValue(node, "data")
                val records = findValue(node, "records")
                when (records) {
                    is JSONArray -> return (0 until records.length()).mapNotNull { records.optJSONObject(it) }
                    is JSONObject -> return travelRecords(records)
                }
                if (data != null && data !== node) return travelRecords(data)
            }
        }
        return emptyList()
    }

    // ---------- 写操作 ----------

    fun doCheckin(token: TokenBundle): String {
        val domain = token.domain.ifBlank { DEFAULT_DOMAIN }
        val obj = JSONObject(
            http(
                "POST",
                "https://$domain/v2/billing/meter/daily-checkin",
                token.accessToken,
                "{}"
            )
        )
        return when (firstLong(obj, "code").toInt()) {
            0 -> "checked_in"
            10001 -> "skipped"
            else -> "failed:${firstLong(obj, "code")}"
        }
    }

    fun claimTravel(token: TokenBundle): String {
        val obj = JSONObject(
            http("POST", "$TRAVEL_BASE/activity/growth/buddy/travel/claim", token.accessToken, "{}")
        )
        val code = firstLong(obj, "code").toInt()
        return if (code == 0) "claimed" else "failed:$code"
    }

    fun departTravel(token: TokenBundle, locationId: Int): String {
        val obj = JSONObject(
            http(
                "POST",
                "$TRAVEL_BASE/activity/growth/buddy/travel/depart",
                token.accessToken,
                "{\"location_id\":$locationId}"
            )
        )
        val code = firstLong(obj, "code").toInt()
        return if (code == 0) "departed" else "failed:$code"
    }

    // ---------- HTTP ----------

    private fun http(
        method: String,
        url: String,
        token: String = "",
        body: String = "",
        headers: Map<String, String> = emptyMap()
    ): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = 20000
        connection.readTimeout = 20000
        connection.setRequestProperty("Accept", "application/json, text/plain, */*")
        connection.setRequestProperty("User-Agent", UA)
        connection.setRequestProperty("X-Product", "SaaS")
        connection.setRequestProperty("X-Request-ID", UUID.randomUUID().toString().replace("-", ""))
        headers.forEach { (key, value) -> connection.setRequestProperty(key, value) }
        if (token.isNotBlank()) connection.setRequestProperty("Authorization", "Bearer $token")
        if (body.isNotBlank()) {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.toByteArray(StandardCharsets.UTF_8)) }
        }
        val code = connection.responseCode
        val stream = if (code in 200..299) connection.inputStream else connection.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
        if (code !in 200..299) throw IllegalStateException("HTTP $code: ${text.take(200)}")
        return text
    }

    // ---------- JSON 取值：顶层优先，兼容 data 包裹 ----------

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
        is Number -> value.toString()
        else -> ""
    }

    private fun firstLong(node: Any?, key: String): Long = when (val value = findValue(node, key)) {
        is Number -> value.toLong()
        is String -> value.toLongOrNull() ?: 0L
        else -> 0L
    }

    private fun firstDouble(node: Any?, key: String): Double = when (val value = findValue(node, key)) {
        is Number -> value.toDouble()
        is String -> value.toDoubleOrNull() ?: -1.0
        else -> -1.0
    }

    private fun firstBool(node: Any?, key: String): Boolean = when (val value = findValue(node, key)) {
        is Boolean -> value
        is Number -> value.toInt() == 1
        is String -> value.equals("true", ignoreCase = true) || value == "1"
        else -> false
    }
}
