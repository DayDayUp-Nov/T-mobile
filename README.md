# T-Mobile

一个非官方的 Android 工具，用于在本机管理多个 WorkBuddy 账号：扫码登录、查看签到 / 积分余额 / 猫猫旅行状态，并手动执行签到、派遣和领奖。应用显示名为 **T-Mobile**，仓库名同步为 `T-mobile`；为兼容覆盖安装，包名仍为 `com.example.wbaccount`。

> **免责声明**：本项目不是 WorkBuddy 官方产品，与官方无任何关联。项目调用的登录与状态接口来自社区公开模块，属于非公开接口，随时可能变更或失效。请自行评估合规风险，本项目仅供个人学习与技术研究使用。

## 功能

- **扫码登录**：二维码 + 链接，登录完成后点「我已登录」确认；同一凭据重复添加会被拦截。
- **页面内登录（另一端未登录时的兜底）**：扫码需要「已登录的另一端」确认；若桌面端或手机 App 未登录，点扫码弹窗里的「另一端未登录？点此在页面内登录」，在 App 内 WebView 打开官方登录页（`www.workbuddy.cn/login?platform=workbuddy&state=...`），用手机号 / 邮箱 / 微信 / QQ 自行登录即可。凭据仍由官方 state 端点轮询取得，不从页面提取 Cookie。
- **豆包签到（独立登录）**：豆包账号走 WebView 官网登录，凭据为 `doubao.com` 会话 Cookie，与 WorkBuddy 扫码 OAuth 完全独立。签到走**直连官方接口** `POST /alice/ug/campaign/landing/checkin`（URL 需挂客户端安装标识 query，缺则服务端回 710010702），按自然天幂等——当天已签不重复发奖，因此「刷新状态」同时完成补签。
- **电信 TeleAgent 签到（独立登录）**：TeleAgent 账号走 WebView 官网登录，凭据为官网 Cookie `operationToken`（X-Token），与 WorkBuddy、豆包都独立；每日领取签到积分（接口只需 X-Token 头、无需签名），另提供「官网签到」打开福利社页兜底。
- **多账号隔离**：每个账号的令牌独立加密存储，状态按账号 ID 分开拉取，单账号失败不影响其它账号。
- **实时状态**：每日签到、积分余额（走余额接口，不用签到累计值）、今日获得（签到 + 猫猫旅行奖励）；豆包卡片显示「今日获得」「今日消耗」，TeleAgent 卡片显示「今日已领」「今日消耗」。接口取不到一律显示「—」。
- **手动操作**：手动签到、手动派遣猫猫旅行、手动领奖。没有自动签到，也没有自动旅行。
- **液态玻璃界面**：极光渐变背景 + 半透明玻璃卡片，一个账号一个模块。
- **运行日志**：记录刷新、签到、旅行等操作结果，便于排查接口问题。
- **加密备份**：账户数据可复制到剪贴板做加密备份，也可从备份导入。

## 版本规则

- 小修：第三位 +1（例 1.2.1 → 1.2.2）
- 中等修改：第二位 +1，第三位归 1（例 1.2.1 → 1.3.1）
- 大版本修改：第一位 +1（例 1.2.1 → 2.3.1）

当前版本：**v2.8.3**（versionCode 32，已发布 Release v2.8.3）

## 安装

1. 下载对应版本 APK（本地构建产物为 `T-Mobile-v2.8.3.apk`）。
2. 在 Android 7.0（API 24）及以上设备安装，需允许「安装未知来源应用」。
3. WorkBuddy 账号：到「设置」页点「添加账号」扫码登录；若桌面端/手机 App 未登录，点弹窗里的「另一端未登录？点此在页面内登录」，在 App 内直接登录。
4. 豆包账号：在「账号」页「豆包签到」分区点「添加豆包账号」，在弹出的豆包登录页内登录后点「我已登录」；豆包凭据为官网会话 Cookie，与 WorkBuddy 完全独立。
5. TeleAgent 账号：在「账号」页「电信 TeleAgent 签到」分区点「添加 TeleAgent 账号」，在弹出的官网登录页内登录后点「我已登录」；TeleAgent 凭据为官网 Web App 的 X-Token（operToken），与 WorkBuddy、豆包都独立。
6. 点顶部标题右侧「刷新」更新全部账号数据（WorkBuddy + 豆包 + TeleAgent）。

APK 为自签名发布版，签名证书 SHA-256 指纹：

```
febb53c19b74e4998c88c7d47ac6a9f6ad6e08773070c67aec731790fca86c1c
```

## 从源码构建

环境要求：

- JDK 17
- Android SDK 34（build-tools 34.0.0）
- Gradle 8.9

步骤：

```bash
# 1. 配置本地签名（不会入库）
cp signing.properties.example signing.properties
# 编辑 signing.properties，填自己的 keystore 路径与口令

# 2. 构建
gradle assembleRelease --no-daemon -x lintVitalRelease
```

产物在 `app/build/outputs/apk/release/app-release.apk`。不配置 `signing.properties` 也能构建，但产物不会签名，无法直接安装。

## 隐私与安全

- 令牌与账号档案用 Android Keystore + AES-GCM 加密后存在本机，不上传。
- 应用只在调用官方登录 / 状态 / 签到 / 旅行接口时携带令牌，不向第三方服务器发送。
- 备份内容是加密后的文本，解密密钥只在本机 Keystore 中；换机或清除应用数据后备份无法恢复。
- 项目不含任何账号、令牌或用户数据。

## 已知限制

- 登录与状态接口是非公开接口，服务端策略变化可能导致功能失效。
- 状态栏沉浸式效果依赖 Android 系统版本，低版本（API < 30）用兼容实现。
- 应用图标为 AI 生成素材，不是官方美术资源。
- 未做真机安装测试，仅在编译、签名、包结构层面验证。

## 许可证

[MIT](LICENSE) © 2026 WB 账号管家 contributors
