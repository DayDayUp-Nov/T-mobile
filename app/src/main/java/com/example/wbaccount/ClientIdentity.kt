package com.example.wbaccount

import android.content.Context
import android.content.SharedPreferences
import java.util.UUID

/**
 * 豆包客户端安装身份（query 参数用）。
 *
 * ## 为什么需要
 *
 * 豆包的 `quota/summary` 等接口不接受「裸 Cookie」调用：必须同时带一组
 * **客户端安装标识** 作为 query 参数，否则服务端返回空 data。本机插件源码
 * `dsh-connect-doubao/lib/doubao-quota-DLh2lZvL.js:2630` 的 buildQueryUrl() 证实：
 *
 *   POST {endpoint}?aid=...&version_code=...&device_id=...&web_id=...
 *               &tea_uuid=...&device_platform=web&doubao_device_platform=web
 *               &web_platform=browser&samantha_web=1&use-olympus-account=1
 *               &web_tab_id={uuid}&pc_version=...&language=zh&region=CN&...
 *
 * 其中 device_id / web_id / tea_uuid 属于**安装标识**（官方客户端本地随机生成、
 * 持久化在本地，重装即变），不是账号凭据。这里采用同样规则：首次运行随机生成，
 * 之后一直复用同一个值——风控层会把它当作「同一台设备的同一安装」，
 * 每次请求都变反而更像伪造流量。
 *
 * ## 取值口径
 *
 * aid / real_aid / version_code / pc_version 等是**公开的客户端版本常量**
 * （官方客户端与网页都硬编码同样的值，服务端据此判断请求来源形态），
 * 与账号无关，取官方现值即可。改动这些值等于谎报客户端版本，不做。
 */
object ClientIdentity {

    private const val PREFS = "doubao_client_identity"

    /** 官方网页端当前使用的 aid（取自本机插件实测的浏览器指纹，非秘密）。 */
    private const val WEB_AID = "497858"

    /** 官方客户端版本常量（服务端据此判断请求来源形态，与账号无关）。 */
    private const val VERSION_CODE = "20800"
    private const val PC_VERSION = "3.47.4"

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 读取本安装的标识；不存在则生成并持久化。 */
    private fun deviceId(context: Context): String =
        prefs(context).getString("device_id", null) ?: newId(context, "device_id")

    private fun webId(context: Context): String =
        prefs(context).getString("web_id", null) ?: newId(context, "web_id")

    private fun teaUuid(context: Context): String =
        prefs(context).getString("tea_uuid", null) ?: newId(context, "tea_uuid")

    private fun newId(context: Context, key: String): String {
        // 官方 device_id 是 19 位十进制数字串（见插件 CLIENT_PARAMS），
        // 这里生成同形态的随机数，避免服务端按格式直接拒。
        val digits = StringBuilder()
        val random = java.security.SecureRandom()
        repeat(18) { digits.append(random.nextInt(10)) }
        val id = digits.toString()
        prefs(context).edit().putString(key, id).apply()
        return id
    }

    /**
     * 构造 query 参数。
     *
     * @param msToken cookie 中的 msToken（官方客户端会带；没有也不影响 cookie 鉴权）。
     */
    fun queryParams(context: Context, msToken: String? = null): Map<String, String> {
        val device = deviceId(context)
        val web = webId(context)
        val map = linkedMapOf(
            "version_code" to VERSION_CODE,
            "language" to "zh",
            "device_platform" to "web",
            "doubao_device_platform" to "web",
            "aid" to WEB_AID,
            "os" to "windows",
            "real_aid" to WEB_AID,
            "pkg_type" to "release_version",
            "device_id" to device,
            "pc_version" to PC_VERSION,
            "doubao_pc_version" to PC_VERSION,
            "web_id" to web,
            "tea_uuid" to web,
            "region" to "CN",
            "sys_region" to "CN",
            "samantha_web" to "1",
            "web_platform" to "browser",
            "use-olympus-account" to "1"
        )
        if (!msToken.isNullOrBlank()) map["msToken"] = msToken
        return map
    }

    /** 新标签页标识，每次请求不同（官方行为，见 buildQueryUrl 的 web_tab_id）。 */
    fun webTabId(): String = UUID.randomUUID().toString()
}
