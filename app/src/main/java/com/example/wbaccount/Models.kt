package com.example.wbaccount

import org.json.JSONObject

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
    val todayEarned: Long = 0L,
    val todayCredit: Long = 0L,        // 签到侧今日积分（today_credit）
    val earnedCheckin: Long = 0L,      // 今日已签才计入的签到积分
    val earnedTravel: Long = 0L,       // 今日旅行奖励合计（travel/records 按日期汇总）
    val travelRecordsToday: Int = 0,   // 今日出行次数
    val streakDays: Long = 0L,
    val todayCheckedIn: Boolean = false,
    val buddy: String = "",
    val travelState: String = "",
    val travelLocation: String = "",
    val travelRemaining: Long = 0L,
    val travelReward: Long = 0L,
    val travelLimit: Boolean = false,
    val error: String = "",
    val updatedAt: Long = 0L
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
