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
        val ym = today.substring(0, 7)

        // 签到侧：官方字段是 today_credit，不存在 today_earned。
        // 「今日获得」的签到部分 = today_credit，且仅今日已签时计入。
        var todayCheckedIn = false
        var todayCredit = 0L
        try {
            val raw = http(
                "POST",
                "https://$domain/v2/billing/meter/checkin-activity-status",
                token.accessToken,
                "{}"
            )
            val obj = JSONObject(raw)
            todayCheckedIn = firstBool(obj, "today_checked_in")
            todayCredit = firstLong(obj, "today_credit")
            val streak = firstLong(obj, "streak_days")

            // 2026-11-30 本机实测（两个账号、www.workbuddy.cn / www.codebuddy.cn /
            // copilot.tencent.com 三个域名响应一致）：checkin_dates 恒为 null，
            // week_checkin_days=0、week_progress 全 false，服务端不返回逐日签到明细。
            // 因此 checkin_dates 只作为「将来服务端真给数组」时的精确源；
            // 当前唯一可用的是 streak_days（连续签到天数），按连续定义严格推算本月天数。
            var monthDays = countMonthCheckins(obj, ym)
            var estimated = false
            if (monthDays < 0) {
                val v = estimateMonthCheckins(streak, todayCheckedIn, today)
                if (v >= 0) {
                    monthDays = v
                    estimated = true
                }
            }
            state = state.copy(
                totalCredits = firstLong(obj, "total_credits"),
                streakDays = streak,
                todayCheckedIn = todayCheckedIn,
                todayCredit = todayCredit,
                earnedCheckin = if (todayCheckedIn) todayCredit else 0L,
                monthCheckinDays = monthDays,
                monthEstimated = estimated,
                monthDebug = when {
                    estimated -> "服务端未返回 checkin_dates（实测 null），按连续签到 " +
                        "$streak 天推算本月 $monthDays 天，标注「推算」"
                    monthDays >= 0 -> "由 checkin_dates 精确计数 $monthDays 天"
                    else -> describeCheckinPayload(obj, raw)
                }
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

        // 今日消耗：POST /billing/meter/get-user-request-usage，逐条 credit 求和并按 requestId 去重。
        // 口径参照 WorkbuddyCredit（gitee.com/bruceliu998/workbuddy-credit）v1.3.4 源码。
        // 该开源工具用浏览器 Cookie 鉴权；本 APK 用扫码 Bearer token，能否读到需真机验证，
        // 失败时 todayUsed 保持 -1，界面显示「—」，不伪装成 0。
        try {
            val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault())
            val now = java.util.Date()
            val startTime = "$today 00:00:00"
            val endTime = fmt.format(now)
            var sum = 0.0
            var count = 0
            val seen = HashSet<String>()
            for (page in 1..30) {
                val body = "{\"startTime\":\"$startTime\",\"endTime\":\"$endTime\",\"pageNum\":$page,\"pageSize\":500}"
                val obj = JSONObject(
                    http(
                        "POST",
                        "$TRAVEL_BASE/billing/meter/get-user-request-usage",
                        token.accessToken,
                        body
                    )
                )
                if (firstLong(obj, "code").toInt() != 0) break
                val data = findValue(obj, "data")
                val list = findValue(data, "data")
                if (list !is JSONArray || list.length() == 0) break
                for (i in 0 until list.length()) {
                    val item = list.optJSONObject(i) ?: continue
                    val rid = firstString(item, "requestId")
                    val key = if (rid.isNotBlank()) rid else {
                        val at = firstString(item, "requestTime")
                        if (at.isBlank()) "" else "$at|${firstDouble(item, "credit")}"
                    }
                    if (key.isNotBlank() && !seen.add(key)) continue
                    sum += firstDouble(item, "credit")
                    count++
                }
                if (list.length() < 500) break
                val declared = firstLong(data, "total")
                if (declared > 0 && count >= declared) break
            }
            state = state.copy(todayUsed = sum, usedRequests = count)
        } catch (e: Exception) {
            errors.add("今日消耗：${e.message ?: "未知"}")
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
            // 地点来自 status 的 location 字段：嵌套对象 {"id":5,"name":"异人之下"}，
            // 名称可能在 name 或 code；也可能是字符串、travel_location / location_name。
            // 参考 reference-sign/bin/wbsign.sh:324-327 与 webroot/index.html:539
            val locNode = findValue(obj, "location")
            val locName = when (locNode) {
                is JSONObject -> firstString(locNode, "name")
                    .ifBlank { firstString(locNode, "code") }
                    .ifBlank { firstString(locNode, "location_name") }
                is String -> locNode
                else -> ""
            }.ifBlank { firstString(obj, "travel_location") }
                .ifBlank { firstString(obj, "location_name") }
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
            var lastLocation = ""
            records.forEach { rec ->
                val date = firstString(rec, "travel_date")
                if (date == today) {
                    sum += firstLong(rec, "reward_credit")
                    count++
                    // 每条记录也带 location（name 或 code），取最近一条作为回退
                    val rLoc = findValue(rec, "location")
                    val name = when (rLoc) {
                        is JSONObject -> firstString(rLoc, "name").ifBlank { firstString(rLoc, "code") }
                        is String -> rLoc
                        else -> ""
                    }
                    if (name.isNotBlank()) lastLocation = name
                }
            }
            state = state.copy(earnedTravel = sum, travelRecordsToday = count)
            // status 在 idle 时常不返回 location；用今日旅行记录里最近一次地点回退
            if (state.travelLocation.isBlank() && lastLocation.isNotBlank()) {
                state = state.copy(travelLocation = lastLocation)
            }
        } catch (e: Exception) {
            errors.add("旅行记录：${e.message ?: "未知"}")
        }

        // 连续奖励分档：GET /v2/activity/growth/streak，域名用 API_BASE(copilot.tencent.com)。
        // 实测结构（workbuddy-auto-signin）：data.redemption_status.tiers=[{tier:"7d",days:7,...}]，
        // 状态在 rs.tier_7d_status / tier_7d_count 动态键上，不在档位对象里。
        // 请求头按桌面端补 X-User-Id(uid) 与 X-Domain；读不通时 loaded=false，UI 显示「—」。
        try {
            val streakHeaders = mutableMapOf<String, String>()
            if (token.openId.isNotBlank()) streakHeaders["X-User-Id"] = token.openId
            if (token.domain.isNotBlank()) streakHeaders["X-Domain"] = token.domain
            val obj = JSONObject(
                http("GET", "$API_BASE/v2/activity/growth/streak", token.accessToken, "", streakHeaders)
            )
            val rs = findValue(findValue(obj, "data"), "redemption_status")
            val tiers = parseRedeemTiers(rs)
            // 连续签到按自然月计算：data.streak.days = 本月连续签到天数（每月重置），
            // next_tier / next_tier_remaining 给「距下一档还差几天」。2026-12-01 实测：
            // days=1 / month_total_days=1 / next_tier="7d" / next_tier_remaining=6，
            // 与 redemption_status.tier_*_status 全 locked 一致。
            val streakNode = findValue(findValue(obj, "data"), "streak") as? JSONObject
            val monthStreak = streakNode?.optInt("days", -1) ?: -1
            val nextTier = firstString(streakNode, "next_tier")
            val nextRemaining = streakNode?.optInt("next_tier_remaining", -1) ?: -1
            state = state.copy(
                redeem = RedeemInfo(
                    loaded = tiers.isNotEmpty(),
                    tiers = tiers,
                    monthStreakDays = monthStreak,
                    nextTier = nextTier,
                    nextTierRemaining = nextRemaining
                )
            )
            // 二次兜底：若签到状态接口整体失败（monthCheckinDays 仍为 -1），
            // 用成长中心 streak 端点的 data.streak.days 再推算一次。
            // 实测该端点返回 streak.days=30 / month_total_days=30 / month_consumed_days=0 /
            // makeup_dates=[]；month_total_days 是「本月总天数」口径、不是已签到天数，
            // 故只取 days。必须精确定位 data.streak.days，不能用递归找 "days"
            // （redemption_status.tiers[].days 是 7/14/28，会误命中）。
            if (state.monthCheckinDays < 0) {
                val altStreak = firstLong(findValue(obj, "streak"), "days")
                val alt = estimateMonthCheckins(altStreak, true, today)
                if (alt >= 0) {
                    state = state.copy(
                        monthCheckinDays = alt,
                        monthEstimated = true,
                        monthDebug = "签到状态接口不可用，改由成长中心连续天数 " +
                            "$altStreak 天推算本月 $alt 天，标注「推算」"
                    )
                }
            }
        } catch (e: Exception) {
            errors.add("连续奖励：${e.message ?: "未知"}")
        }

        // 今日获得合计 = 签到积分（今日已签才计入）+ 今日旅行奖励
        val total = state.earnedCheckin + state.earnedTravel
        return state.copy(
            todayEarned = total,
            error = errors.joinToString("；"),
            updatedAt = System.currentTimeMillis()
        )
    }

    /**
     * 服务端不返回逐日签到明细时，按 streak_days（连续签到天数）严格推算本月签到天数。
     *
     * 依据与边界（2026-11-30 本机实测，MLA 出处见文件末尾注释）：
     *   checkin-activity-status 的 checkin_dates 恒为 null，week_checkin_days=0，
     *   week_progress 全 false；两个账号、三个官方域名响应一致。
     *   官方桌面端 growth-active.js 亦注明「成长中心日历读 data.streak.days，
     *   不用月度总数或热力墙分数」，即官方本身也只用连续天数。
     *
     * 推算前提（属推断，非服务端直读值，故 UI 必须标注「推算」）：
     *   streak_days 是「当前连续签到天数」，连续的定义就是区间内无断签；
     *   连续段最后一天 = 今天（若 today_checked_in）或昨天（若今日未签）。
     *   于是落在本月内的签到天数 = min(streak_days, 该最后一天在本月的日号)。
     *   实测账号 streak=43、total_credits=4300（每日 100 分），两者吻合，
     *   佐证 streak 为连续签到天数而非历史最大值。
     *
     * streak_days<=0 或日期无法解析时返回 -1（界面显示「—」），不编造数字。
     */
    private fun estimateMonthCheckins(streakDays: Long, todayCheckedIn: Boolean, today: String): Int {
        if (streakDays <= 0) return -1
        val dayOfMonth = today.substring(8, 10).toIntOrNull() ?: return -1
        val lastDayInMonth = if (todayCheckedIn) dayOfMonth else dayOfMonth - 1
        if (lastDayInMonth <= 0) return 0   // 本月尚无签到，连续段全部落在上月
        return minOf(streakDays, lastDayInMonth.toLong()).toInt()
    }

    /**
     * 精确源：若服务端返回 checkin_dates 等逐日明细，按自然月过滤去重得到天数。
     * 当前实测这些字段为 null / 0，通常返回 -1，由 estimateMonthCheckins 接手；
     * 保留多种形态兼容，是为了服务端将来补齐该字段时无需再改代码。
     * 完全取不到日期字段返回 -1；字段存在但本月 0 天返回 0。
     */
    private fun countMonthCheckins(node: Any?, ym: String): Int {
        // 服务端若已直接算出本月天数，优先采用（只认明确带 month 语义的键）
        for (key in listOf(
            "month_checkin_days", "monthCheckinDays", "month_checkin_count",
            "this_month_checkin_days", "month_days", "monthCheckinCount"
        )) {
            val v = findValue(node, key) ?: continue
            val n = when (v) {
                is Number -> v.toInt()
                is String -> v.trim().toIntOrNull()
                else -> null
            }
            if (n != null && n >= 0) return n
        }

        val yearHint = firstString(node, "start_time").trim().take(4)
            .takeIf { it.length == 4 && it.all { c -> c.isDigit() } && it.toInt() in 1990..2100 }
            ?: ym.take(4)

        var sawEmpty = false
        for (key in listOf(
            "checkin_dates", "checkinDates", "checkin_date_list", "checkin_list",
            "checkin_records", "sign_in_dates", "sign_dates", "checkin_days",
            "dates", "calendar", "checkin_date"
        )) {
            val v = findValue(node, key) ?: continue
            // 纯数字且长度 < 6：更像天数或连续天数，跳过，避免误当本月天数
            if (v is Number && v.toString().length < 6) continue
            if (v is String && v.trim().length < 6 && v.trim().all { it.isDigit() }) continue
            val all = HashSet<String>()
            collectCheckinDates(v, yearHint, all)
            if (all.isNotEmpty()) return all.count { it.startsWith(ym) }
            sawEmpty = true
        }
        return if (sawEmpty) 0 else -1
    }

    /** 把任意形态的签到日期容器归一化成 yyyy-MM-dd 集合（不按月份过滤，交给调用方）。 */
    private fun collectCheckinDates(v: Any?, yearHint: String, out: MutableSet<String>) {
        when (v) {
            is JSONArray -> for (i in 0 until v.length()) addCheckinDate(v.opt(i), yearHint, out)
            is JSONObject -> {
                // 形态 A：{"2026-11-01": true, "2026-11-02": 0} —— value 明确为假则不计
                val keys = v.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val value = v.opt(k)
                    val positive = when (value) {
                        is Boolean -> value
                        is Number -> value.toLong() != 0L
                        is String -> value.equals("true", true) || value == "1" ||
                            value.equals("checked", true) || value.equals("signed", true)
                        JSONObject.NULL -> false
                        null -> true
                        else -> true
                    }
                    if (positive) addCheckinDate(k, yearHint, out)
                }
                // 形态 B：{"date":"2026-11-01", ...} 单个记录对象
                for (k in listOf("date", "day", "ds", "time", "checkin_date", "checkinDate")) {
                    firstString(v, k).takeIf { it.isNotBlank() }?.let { addCheckinDate(it, yearHint, out) }
                }
            }
            is String -> {
                val s = v.trim()
                if (s.any { it == ',' || it == ';' || it == '|' || it == ' ' }) {
                    s.split(',', ';', '|', ' ').forEach { addCheckinDate(it, yearHint, out) }
                } else addCheckinDate(s, yearHint, out)
            }
            is Number -> addCheckinDate(v, yearHint, out)
        }
    }

    /** 单条日期归一化：完整年月日 / yyyyMMdd / MM-dd / 时间戳 / 日期对象。 */
    private fun addCheckinDate(raw: Any?, yearHint: String, out: MutableSet<String>) {
        val s = when (raw) {
            is String -> raw.trim()
            is Number -> raw.toString()
            is JSONObject -> listOf("date", "day", "ds", "time", "checkin_date", "checkinDate")
                .map { firstString(raw, it) }.firstOrNull { it.isNotBlank() } ?: ""
            else -> ""
        }
        if (s.isBlank()) return
        val head = s.substringBefore(' ').substringBefore('T').trim()

        fun emit(y: Int, m: Int, d: Int) {
            if (y !in 1990..2100 || m !in 1..12 || d !in 1..31) return
            out.add(String.format(java.util.Locale.getDefault(), "%04d-%02d-%02d", y, m, d))
        }

        // 1) yyyy-MM-dd / yyyy/MM/dd / yyyy.MM.dd（可带时间后缀）
        val full = Regex("^(\\d{4})[-/.](\\d{1,2})[-/.](\\d{1,2})").find(head)
        if (full != null) {
            emit(full.groupValues[1].toInt(), full.groupValues[2].toInt(), full.groupValues[3].toInt())
            return
        }
        // 2) yyyyMMdd（8 位纯数字且前四位是合理年份）——旧版把它误当时间戳，导致整月算 0
        if (head.length == 8 && head.all { it.isDigit() }) {
            val y = head.take(4).toIntOrNull()
            if (y != null && y in 1990..2100) {
                emit(y, head.substring(4, 6).toInt(), head.substring(6, 8).toInt())
                return
            }
        }
        // 3) MM-dd / MM/dd：用当前年 + 活动起始年 + 前后一年多候选补全，只有落在 ym 的才算
        val short = Regex("^(\\d{1,2})[-/.](\\d{1,2})$").find(head)
        if (short != null) {
            val m = short.groupValues[1].toInt()
            val d = short.groupValues[2].toInt()
            java.text.SimpleDateFormat("yyyy", java.util.Locale.getDefault())
                .format(java.util.Date()).toIntOrNull()?.let { cur ->
                    listOf(cur, yearHint.toIntOrNull(), cur - 1, cur + 1).distinct()
                        .filterNotNull().forEach { y -> emit(y, m, d) }
                }
            return
        }
        // 4) 秒 / 毫秒时间戳
        val t = head.toLongOrNull()
        if (t != null && t > 1_000_000_000L) {
            val ms = if (t > 100_000_000_000L) t else t * 1000L
            out.add(
                java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault())
                    .format(java.util.Date(ms))
            )
        }
    }

    /** 本月签到取不到时，输出真实响应的键名与相关字段片段，供运行日志页排查，不猜数据。 */
    private fun describeCheckinPayload(obj: JSONObject, raw: String): String {
        val topKeys = mutableListOf<String>()
        val it = obj.keys()
        while (it.hasNext()) topKeys.add(it.next())
        val related = mutableListOf<String>()
        fun scan(n: Any?, depth: Int) {
            if (depth > 3) return
            when (n) {
                is JSONObject -> {
                    val ks = n.keys()
                    while (ks.hasNext()) {
                        val k = ks.next()
                        if (k.contains("checkin", true) || k.contains("date", true) || k.contains("day", true)) {
                            val rawValue = n.opt(k)?.toString() ?: "null"
                            related.add("$k=${rawValue.take(60)}")
                        }
                        scan(n.opt(k), depth + 1)
                    }
                }
                is JSONArray -> for (i in 0 until minOf(n.length(), 3)) scan(n.opt(i), depth + 1)
            }
        }
        scan(obj, 0)
        return "顶层键[${topKeys.joinToString(",").take(150)}]；相关字段[" +
            "${related.distinct().joinToString("；").take(260)}]；原文[${raw.take(150)}]"
    }

    /** 连续奖励三档解析。实测结构优先，其余形态兼容；拿不准的留给 UI 显示「—」。 */
    private fun parseRedeemTiers(node: Any?): List<RedeemTier> {
        val wanted = listOf(7, 14, 28)
        val found = LinkedHashMap<Int, String>()

        fun normalize(v: Any?): String? {
            val s = when (v) {
                is Boolean -> if (v) "claimed" else "locked"
                is Number -> if (v.toLong() == 1L) "claimed" else if (v.toLong() == 0L) "locked" else null
                is String -> v.trim().lowercase(java.util.Locale.getDefault())
                else -> null
            } ?: return null
            return when (s) {
                "claimed", "redeemed", "received", "1", "已领", "已领取" -> "claimed"
                "available", "unlocked", "ready", "claimable", "可领", "待领取" -> "available"
                "locked", "pending", "unavailable", "0", "未领", "未解锁" -> "locked"
                else -> null
            }
        }

        // 形态 A（实测）：{tiers:[{tier:"7d",days:7,...}], tier_7d_status:"...", tier_7d_count:N}
        // 状态在 rs 的动态键上，不在 tier 对象里；count>0 视为已领。
        if (node is JSONObject) {
            val tiersNode = findValue(node, "tiers")
            if (tiersNode is JSONArray) {
                for (i in 0 until tiersNode.length()) {
                    val item = tiersNode.optJSONObject(i) ?: continue
                    val tierKey = firstString(item, "tier")
                    val days = firstLong(item, "days").takeIf { it > 0 }?.toInt()
                        ?: tierKey.removeSuffix("d").toIntOrNull()
                    if (days == null || days !in wanted || found.containsKey(days)) continue
                    val count = if (tierKey.isNotBlank()) firstLong(node, "tier_${tierKey}_count") else 0L
                    val raw = if (tierKey.isNotBlank()) findValue(node, "tier_${tierKey}_status") else null
                    val n = if (count > 0L) "claimed" else normalize(raw)
                    if (n != null) found[days] = n
                }
            }
        }

        fun statusFrom(obj: JSONObject): String? {
            for (key in listOf("status", "state", "redeem_status", "redemption_status", "claim_status")) {
                val v = findValue(obj, key) ?: continue
                val n = normalize(v)
                if (n != null) return n
            }
            for (key in listOf("claimed", "redeemed", "received")) {
                val v = findValue(obj, key) ?: continue
                val n = normalize(v)
                if (n != null) return n
            }
            return null
        }

        if (found.isEmpty()) {
            when (node) {
                is JSONObject -> {
                    for (day in wanted) {
                        val v = findValue(node, day.toString()) ?: findValue(node, "tier_$day")
                            ?: findValue(node, "day_$day") ?: continue
                        val n = if (v is JSONObject) statusFrom(v) else normalize(v)
                        if (n != null) found[day] = n
                    }
                    if (found.isEmpty()) {
                        val keys = node.keys()
                        while (keys.hasNext()) {
                            val v = node.opt(keys.next()) ?: continue
                            if (v is JSONArray) {
                                parseRedeemTiers(v).forEach { if (!found.containsKey(it.days)) found[it.days] = it.status }
                            }
                        }
                    }
                }
                is JSONArray -> {
                    for (i in 0 until node.length()) {
                        val item = node.opt(i) ?: continue
                        if (item is JSONObject) {
                            val day = listOf("tier", "days", "day", "required_days", "streak_days")
                                .mapNotNull { firstLong(item, it).takeIf { d -> d > 0 } }
                                .firstOrNull()?.toInt()
                            val n = statusFrom(item)
                            if (day != null && n != null && day in wanted && !found.containsKey(day)) found[day] = n
                        }
                    }
                    if (found.isEmpty()) {
                        wanted.forEachIndexed { idx, day ->
                            val n = normalize(node.opt(idx))
                            if (n != null) found[day] = n
                        }
                    }
                }
                is String -> {
                    normalize(node)?.let { found[7] = it }
                }
            }
        }
        return wanted.mapNotNull { day -> found[day]?.let { RedeemTier(day, it) } }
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
