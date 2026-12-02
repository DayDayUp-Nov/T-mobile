package com.example.wbaccount

import org.json.JSONObject
import java.util.UUID

data class OAuthConfig(
    val clientId: String,
    val clientSecret: String,
    val redirectUri: String,
    val scope: String,
    val authorizeUrl: String,
    val tokenUrl: String,
    val profileUrl: String,
    val proxyUrl: String
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("clientId", clientId)
        put("clientSecret", clientSecret)
        put("redirectUri", redirectUri)
        put("scope", scope)
        put("authorizeUrl", authorizeUrl)
        put("tokenUrl", tokenUrl)
        put("profileUrl", profileUrl)
        put("proxyUrl", proxyUrl)
    }

    companion object {
        fun defaults(): OAuthConfig = OAuthConfig(
            clientId = "",
            clientSecret = "",
            redirectUri = "wbaccount://oauth/callback",
            scope = "user.profile.readable",
            authorizeUrl = "https://www.workbuddy.cn/openapi/v2/authorize",
            tokenUrl = "https://www.workbuddy.cn/openapi/v2/token",
            profileUrl = "https://www.workbuddy.cn/openapi/v2/user/profile",
            proxyUrl = ""
        )

        fun fromJson(obj: JSONObject): OAuthConfig {
            val d = defaults()
            return OAuthConfig(
                clientId = obj.optString("clientId", d.clientId),
                clientSecret = obj.optString("clientSecret", d.clientSecret),
                redirectUri = obj.optString("redirectUri", d.redirectUri),
                scope = obj.optString("scope", d.scope),
                authorizeUrl = obj.optString("authorizeUrl", d.authorizeUrl),
                tokenUrl = obj.optString("tokenUrl", d.tokenUrl),
                profileUrl = obj.optString("profileUrl", d.profileUrl),
                proxyUrl = obj.optString("proxyUrl", d.proxyUrl)
            )
        }
    }
}

data class TokenBundle(
    val accessToken: String,
    val refreshToken: String,
    val tokenType: String,
    val expiresIn: Long,
    val expiresAt: Long,
    val scope: String,
    val openId: String,
    val nickname: String,
    val avatar: String,
    val domain: String = ""
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("accessToken", accessToken)
        put("refreshToken", refreshToken)
        put("tokenType", tokenType)
        put("expiresIn", expiresIn)
        put("expiresAt", expiresAt)
        put("scope", scope)
        put("openId", openId)
        put("nickname", nickname)
        put("avatar", avatar)
        put("domain", domain)
    }

    companion object {
        fun fromJson(obj: JSONObject): TokenBundle = TokenBundle(
            accessToken = obj.optString("accessToken", ""),
            refreshToken = obj.optString("refreshToken", ""),
            tokenType = obj.optString("tokenType", "Bearer"),
            expiresIn = obj.optLong("expiresIn", 0L),
            expiresAt = obj.optLong("expiresAt", 0L),
            scope = obj.optString("scope", ""),
            openId = obj.optString("openId", ""),
            nickname = obj.optString("nickname", ""),
            avatar = obj.optString("avatar", ""),
            domain = obj.optString("domain", "")
        )
    }
}

/**
 * 账号实时状态。取自官方接口，不落盘；刷新失败时 error 给出原因。
 */
data class LiveState(
    val totalCredits: Long = 0L,      // 签到侧累计积分（checkin-activity-status.total_credits），不是余额
    val creditBalance: Double = -1.0, // 积分余额（get-user-resource-summary.data.TotalCredits），-1 表示拉取失败
    val todayUsed: Double = -1.0,     // 今日消耗（get-user-request-usage.data.data[].credit 求和），-1 表示拉取失败
    val usedRequests: Int = 0,        // 今日消耗明细条数（按 requestId 去重）
    val todayEarned: Long = 0L,
    val todayCredit: Long = 0L,        // 签到侧今日积分（today_credit）
    val earnedCheckin: Long = 0L,      // 今日已签才计入的签到积分
    val earnedTravel: Long = 0L,       // 今日旅行奖励合计（travel/records 按日期汇总）
    val travelRecordsToday: Int = 0,   // 今日出行次数
    val streakDays: Long = 0L,
    val monthCheckinDays: Int = -1,   // 自然月签到天数；-1 表示无可用数据源，界面显示「—」
    val monthEstimated: Boolean = false, // true=按连续签到推算（服务端不返回逐日明细），UI 必须标注「推算」
    val monthDebug: String = "",      // 本月签到采用的数据源说明，仅写运行日志，不伪装成数据
    val todayCheckedIn: Boolean = false,
    val buddy: String = "",
    val travelState: String = "",
    val travelLocation: String = "",
    val travelRemaining: Long = 0L,
    val travelReward: Long = 0L,
    val travelLimit: Boolean = false,
    val redeem: RedeemInfo = RedeemInfo(),  // 连续奖励分档（7/14/28 天），loaded=false 表示接口未读通
    val error: String = "",
    val updatedAt: Long = 0L
)

/**
 * 连续奖励分档状态。来源 POST /v2/activity/growth/streak 的 redemption_status。
 * status 归一为三态：claimed=已领 / available=可领 / locked=未达成；空串=未知。
 * loaded=false 表示接口未读通，UI 必须显示「—」，不能伪装成「未领」。
 */
data class RedeemInfo(
    val loaded: Boolean = false,
    val tiers: List<RedeemTier> = emptyList(),
    // 连续签到按自然月计算：data.streak.days 是「本月连续签到天数」（每月 1 日重置，
    // 2026-12-01 实测 days=1 / month_total_days=1 / next_tier_remaining=6），
    // 与签到状态接口的 streak_days（跨月滚动）是两个口径，不能混用。
    val monthStreakDays: Int = -1,      // -1 = 未取到
    val nextTier: String = "",          // 如 "7d"
    val nextTierRemaining: Int = -1,    // 距下一档还差几天
)

data class RedeemTier(
    val days: Int,
    val status: String
)

data class AccountProfile(
    val id: String,
    val alias: String,
    val platform: String,
    val note: String,
    val plan: String,
    val credits: String,
    val renewalDate: String,
    val orderNote: String,
    val checkinDate: String = "",
    val streak: Int = 0,
    val catTravelStart: Long = 0L,
    val catTravelHours: Int = 4,
    val openId: String = ""
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("alias", alias)
        put("platform", platform)
        put("note", note)
        put("plan", plan)
        put("credits", credits)
        put("renewalDate", renewalDate)
        put("orderNote", orderNote)
        put("checkinDate", checkinDate)
        put("streak", streak)
        put("catTravelStart", catTravelStart)
        put("catTravelHours", catTravelHours)
        put("openId", openId)
    }

    companion object {
        fun fromJson(obj: JSONObject): AccountProfile = AccountProfile(
            id = obj.optString("id", ""),
            alias = obj.optString("alias", ""),
            platform = obj.optString("platform", ""),
            note = obj.optString("note", ""),
            plan = obj.optString("plan", ""),
            credits = obj.optString("credits", ""),
            renewalDate = obj.optString("renewalDate", ""),
            orderNote = obj.optString("orderNote", ""),
            checkinDate = obj.optString("checkinDate", ""),
            streak = obj.optInt("streak", 0),
            catTravelStart = obj.optLong("catTravelStart", 0L),
            catTravelHours = obj.optInt("catTravelHours", 4),
            openId = obj.optString("openId", "")
        )
    }
}

/**
 * 豆包账号：与 WorkBuddy 的 AccountProfile 完全独立。
 * 凭据是 doubao.com 会话 Cookie（sessionid），不是 Bearer token；
 * 与 WorkBuddy 扫码 OAuth 无任何共享，登录走 DoubaoLoginActivity 的 WebView。
 */
data class DoubaoAccount(
    val id: String,
    val alias: String,
    val cookie: String,
    val loggedAt: String
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("alias", alias)
        put("cookie", cookie)
        put("loggedAt", loggedAt)
    }

    companion object {
        fun fromJson(obj: JSONObject): DoubaoAccount = DoubaoAccount(
            id = obj.optString("id", ""),
            alias = obj.optString("alias", ""),
            cookie = obj.optString("cookie", ""),
            loggedAt = obj.optString("loggedAt", "")
        )

        fun newAlias(existing: List<DoubaoAccount>): String {
            val n = existing.size + 1
            return "豆包-$n"
        }
    }
}

/**
 * 天翼 AI TeleAgent 账号：与 WorkBuddy、豆包都完全独立。
 * 凭据是官网 Web App localStorage 的 operToken（`<tenant>:<JWT>`，即 X-Token），
 * 登录走 TeleagentLoginActivity 的 WebView + evaluateJavascript。
 */
data class TeleagentAccount(
    val id: String,
    val alias: String,
    val token: String,
    val loggedAt: String
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("alias", alias)
        put("token", token)
        put("loggedAt", loggedAt)
    }

    companion object {
        fun fromJson(obj: JSONObject): TeleagentAccount = TeleagentAccount(
            id = obj.optString("id", ""),
            alias = obj.optString("alias", ""),
            token = obj.optString("token", ""),
            loggedAt = obj.optString("loggedAt", "")
        )

        fun newAlias(existing: List<TeleagentAccount>): String {
            val n = existing.size + 1
            return "TeleAgent-$n"
        }
    }
}
