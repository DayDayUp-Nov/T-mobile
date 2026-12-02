# 更新日志

## v2.8.3（2026-12-02，versionCode 32，本地未发布）

- **WorkBuddy 新增「页面内登录」——解决「桌面端/另一端未登录时无法登录并获取账户信息」**：原流程只有扫码，二维码内容是官方授权链接，必须由**已登录的另一端**（WorkBuddy 桌面客户端或手机 App）扫码确认，另一端没登录就卡死。取证确认官方 `authUrl` 本身就是**完整登录页**：`POST https://copilot.tencent.com/v2/plugin/auth/state?platform=workbuddy` 返回 `https://www.workbuddy.cn/login?platform=workbuddy&state=...`，未登录态 GET 实测 HTTP 200、22,262 字节 SPA；登录页 bundle（`assets.workbuddy.cn/web/login/b91af8948d9a5b882963878bba377e83c241e0f4/assets/index-BKz7lg63.js`）里 `platform=workbuddy` 被判定为 `externalOwner` / `originClient="desktop"`，i18n 含 `loginSuccess.returnToWorkBuddy`「请返回 WorkBuddy 继续」，证明该页就是给外部客户端授权用的：用户在页面内登录后，服务端把 `state` 与账号绑定。因此新增 `WorkbuddyLoginActivity`：App 内 WebView 打开该 authUrl（桌面 Chrome UA、开启 Cookie/JS/DOM storage、外链跳系统浏览器），用户自行用手机号/邮箱/微信/QQ 登录；凭据仍由 `GET /v2/plugin/auth/token?state=...` + `/v2/plugin/login/account?state=...` 轮询取得，**只认 state、不从 WebView 提取 Cookie**，与豆包/电信的 Cookie 方案本质不同。扫码弹窗新增绿色按钮「另一端未登录？点此在页面内登录」，原扫码流程完全保留。
- **凭据落地统一口径**：新增 `MainActivity.applyLoginResult()`，扫码与页面内登录共用同一套「重复凭据拦截（同 token 不同 uid 直接拦住）+ 保存 + 立即刷新 + 失败写 crash.log」。页面内登录成功同样关闭扫码弹窗、刷新卡片，不产生两条并存流程。
- **轮询与终态处理**：未授权 state 实测返回 `code=11217 "login ing..."`，走 `LoginPending` 每 3 秒重试，页面内自动轮询最多 60 轮（约 3 分钟），也可点「立即获取账号」手动触发；终态拒绝 `12005/11212/11216` 走 `LoginFatal` 直接停止并提示，重试无效。取不到账号信息一律如实报错，不伪造 uid/nickname。
- **限制（推断，未真机验证）**：本机无 Android 真机，WebView 内官方登录页的渲染、验证码登录与微信/QQ 唤起表现需装机确认；若官方登录页对 Android WebView 有环境限制，可在页内点「用浏览器打开」走系统浏览器。

## v2.8.2（2026-12-02，versionCode 31，本地未发布）

- **豆包卡片统计项调整**：去掉「今日额度」，改为**「今日获得」+「今日消耗」**。今日获得取签到接口 `reward_amount`（`landing/checkin` 的当日奖励，未取到显示「—」）；今日消耗新增官方接口 `POST /alice/commerce/usage/timeline/`，从 `data.entries[].usage.quota_source.display_text` 读取本次消耗额度，按 `occurred_at_ms` 自然日汇总，免费记录（如「免费」）不计入。接口出处为 `www.doubao.com/member/quota-balance-detail` 页面 JS：`member/static/js/async/3491.62d93628.js` 的 `AGWGetUsageTimeline()` 与 `member/static/js/async/member_quota-usage-detail/page.c6a825a3.js` 的 `em()`。2026-12-02 用本机真实登录态实测：接口 `code=0`，`category=7` 返回「2.54」等数值型消耗；任一分类失败则今日消耗显示「—」，不返回不完整的合计、不伪装成 0。
- 签到说明同步改为「领取今日奖励」，并写明今日消耗来源与失败显示口径。

## v2.8.1（2026-12-02，versionCode 30，本地未发布）

- **豆包签到直连打通——推翻 v2.7.x 的「风控不可绕」结论**：此前判断「`landing/checkin` 需官方 SDK 的 `biz_params`/`AgwCommonParam`、被风控拦（710010702）」是**错的**。用本机豆包真实登录凭据做对照实验，结论是 **710010702 的唯一触发条件是 URL 上没挂客户端安装标识 query**，与 SDK 字段无关：同一个 body、同一个 Cookie，**带 query 必返 `code=0`，不带 query 必返 `code=710010702`**。实测四组：
  - A) App 参数集 + msToken → HTTP 200 `code=0`，`checked_in=true`、`reward_amount=200`、`continuous_days=1`
  - B) App 参数集、不带 msToken → HTTP 200 `code=0`（msToken 非必需）
  - C) 最小五参数集（`aid` + `web_platform` + `use-olympus-account` + `device_id` + `web_id`）→ HTTP 200 `code=0`
  - D) 完全不带 query → HTTP 200 但 `code=710010702`、`data=null`
  
  另测：随机生成的 `device_id`/`web_id`/`tea_uuid`（即 `ClientIdentity` 的真实行为）两组均通过；`web_tab_id` 在参数序前或后均通过；按 App 端 `post()` **逐字复刻**的 UA/Referer/Origin/`sec-ch-ua`/`agw-js-conv`/`x-flow-trace` 请求头 + 参数集实测 `code=0`。
- **豆包签到接口的准确口径**（实测响应）：`POST https://www.doubao.com/alice/ug/campaign/landing/checkin`，body `{}`（`scene`/`biz_params` 均可省略，服务端不校验），返回 `data.{checked_in, checkin_date, continuous_days, idempotent, reward_amount, reward_code, reward_status, reward_type}`。**该接口按自然天幂等**——当天已签时返回 `idempotent=true` 且不重复发奖，因此它同时是「查询签到态」和「领取签到」两个用途；实测不存在只读的签到状态接口（`status`/`detail`/`records`/`badge_counts` 全部 404）。
- **豆包卡片改为直连签到**：删除 `DoubaoCheckinActivity`（WebView 打开 `doubao.com/pc/agent-explore` 并在页内找签到按钮点击的整套方案——该页是 PC 活动落地页，网页版 campaign 接口只有 `landing/get` 拉卡片与 `landing/report` 埋点，**网页版本身没有 checkin 接口**，所以页面上确实找不到签到按钮）；移除 manifest 注册与回调分支。新增「签到领额度」按钮直连 `landing/checkin`，「刷新状态」走同一接口因此**刷新即补签**；卡片展示「今日已领 / 今日未领 / 状态未取到」、连续签到天数、今日额度。签到成功 toast 明示「签到成功 / 今日已签到 + 连续天数 + 额度」。
- **数据源调整**：弃用 `campaign/v3/detail`（实测返回 `code=2 campaign not found`，该 scene 已下线），改由 `landing/checkin` 直接提供权威签到态（`checked_in`/`continuous_days`/`reward_amount`），额度池仍由 `quota/summary` 的 `incentive_quota_section` 提供。两者任一成功即可展示，取不到的字段一律显示「—」，不推算不伪造。
- **错误码口径修正**：`710010702` 的提示从「风控拦截、需官方 SDK」改为「请求缺少客户端安装标识 query 参数，请刷新重试」——原提示是错误归因。

## v2.8.0（2026-12-01，versionCode 29，本地未发布）

- **豆包「刷新未取到信息」的真正根因修复——quota 接口缺 query 参数**：本机插件源码取证（`dsh-connect-doubao/lib/doubao-quota-DLh2lZvL.js:2630` 的 `buildQueryUrl()`）证实，豆包 `quota/summary` **不接受裸 Cookie 调用**，URL 上必须挂客户端安装标识（`aid`/`version_code`/`pc_version`/`device_id`/`web_id`/`tea_uuid`/`device_platform`/`doubao_device_platform`/`web_platform`/`region`/`samantha_web`/`use-olympus-account`）+ `web_tab_id`（+ cookie 里的 `msToken`），否则服务端返回空 `data`——这正是此前「刷新后信息未取到」的原因（本机插件实测能取到「活动赠送额度 40/3000」，App 取不到）。新增 `ClientIdentity.kt` 按官方客户端同样规则**本地随机生成并持久化** `device_id`/`web_id`/`tea_uuid`（安装标识，非账号凭据；每次请求都变反而更像伪造），`DoubaoClient.post()` 统一拼装 query。query 参数集与插件 `buildQueryUrl` 逐项比对一致（20 项，无缺失无多余）。
- **豆包签到改为在官方电脑版活动页内完成（新增「去签到」）**：豆包「天天领额度」活动**仅在电脑版开展**（官方口径：豆包电脑版 / 豆包工作电脑版），活动页是网页版 `https://www.doubao.com/pc/agent-explore`。签到请求 `POST /alice/ug/campaign/landing/checkin` 需要官方 SDK 在页面内生成的 `biz_params`/`AgwCommonParam`（风控公共参数），缺失即被拒（710010702）——**这些参数 App 侧不伪造**（伪造会加剧风控且不可靠）。新增 `DoubaoCheckinActivity`：WebView 加载官方 PC 版活动页（桌面 UA + 注入已保存的登录 Cookie + navigator 指纹伪装），页面就绪后定位官方「立即签到」按钮并触发真实 DOM 点击，由**页面自己的官方 SDK** 生成参数并发起请求；随后读取页面回显（今日已领/连续签到天数/今日额度）回传主界面写回卡片。原先那个「看起来能领、实际必被风控拒」的 HTTP 直调入口已移除。
- **TeleAgent 签到状态改用官网现行的 v3 接口（解决「连续签到取不到」）**：官网 `taweb.js` 显示福利社/签到面板已切到 `GET /user/portal/companyStore/v3/checkDayTask?theme=light`，返回 `data.activity_data[]`（字段 `activity_title`/`action_status`/`action_text`/`action_type`/`jump_url`/`is_main_activity`/`visible`）；App 此前只打 v2 的 `daily_task`，官网改版后取不到天数与已领状态。改为 **v3 优先、v2 兜底**（两者字段互补），并按 `action_status`（`completed`=已完成 / `incomplete`·`not_joined`·`fixed`=可领取）映射今日已领状态；取不到的一律显示「—」，不推算不伪造。
- **TeleAgent 领取改用官网下发的权威路径**：官网点击签到用的是活动自带的 `jump_url`（去掉 `/superCowork/sapi` 前缀后直接 GET），比硬编码 `checkTask?type=daily_login` 更可靠（官网改版时由服务端下发新路径）。已改为优先用 `jump_url`，没有下发时回落原路径。
- **TeleAgent 卡片新增「官网签到」入口**：新增 `TeleagentWelfareActivity`，打开官网福利社页 `https://agent.teleai.com.cn/meter/teleagent/user/portal/star-welfare`（路径取自官网 bundle 的 `star-welfare` 入口），与 `TeleagentLoginActivity` 共用同一 CookieManager，因此复用已登录会话；页面内同样自动识别并点击签到按钮，作为直调接口失败时的兜底。
- **TeleAgent 卡片统计项调整**：「今日可领」改为**「今日已领」**（`claimed_today=true` 时取当日已到账积分数，未领显示「未领」，未取到显示「—」），其后**新增「今日消耗」**——数据源 `GET /user/portal/usage/stats/overview?startDate=YYYY-MM-DD&endDate=YYYY-MM-DD` 的 `summary.pointsUsed`（官网 `taweb.js` 的 `USAGE_QUOTA_OVERVIEW` + summary 字段；日期格式由官网 `Fo()` 生成）。
- **页面文本解析加固**：签到天数/额度的正则排除了营销文案干扰——「签到30天可得8800额度」里的 30 天是活动规则不是已签天数、8800 是累计总额不是今日额度，均已加否定条件；今日额度只认「今日/每日签到 +N 额度」这类当日表述。已用 4 组真实页面文本样本实测通过。

## v2.7.7（2026-12-01，versionCode 28，本地未发布）

- **修复界面版本号显示错误（装 v2.7.6 却显示 v2.7.1）**：顶栏 meta 的版本号是硬编码字符串，历次发版漏改。改为读 `BuildConfig.VERSION_NAME`（`build.gradle` 开启 `buildConfig` 特性），以后改 `versionName` 界面自动跟随，不可能再错。
- **TeleAgent 登录态检测根因修复——漏扫 Cookie**：抓取官网 bundle 取证，官方源码 `const mE="operationToken"; l1=mB(Uat,{path:"/"})`（l1 是 cookie jar），取值顺序 `gB() => l1.get("operationToken") || localStorage.sso_token || localStorage.console_token`——**token 的真身是 Cookie `operationToken`（值形如 `<tenant>:<JWT>`）**，localStorage 里只有两个兜底键。此前扫描只遍历 localStorage/sessionStorage，**从不读 document.cookie**，因此永远拿不到真凭据（装机表现：登录成功但提示"未检测到登录状态"/候选全败，服务端返回 `UserInfo JWT 解析失败`）。修复：扫描 JS 解析 `document.cookie` 逐对取值，按官网优先键（operationToken > operToken > accessToken > x-token > sso_token > console_token）排序命中，URL 解码后原样回传；JS 逻辑已用 node 实测验证（含干扰项场景，命中 `ck:operationToken`）。登录页 URL 也改为官网真实登录入口 `/meter/teleagent-login/login`（bundle 常量 APP_PAGE）。
- **TeleAgent 验证逻辑按实测简化**：本机真实凭据实测（2026-12-01）——X-Token 传「租户:JWT」或裸 JWT **均返回 200**，租户前缀不敏感；此前穷举 8 个租户前缀属过度设计。改为按「原样 → 去租户前缀裸 JWT → 常见租户前缀补全」顺序验证。另实测 `X-Superagent-Nonce` 复用会被网关判为重放（返回 401），客户端每次请求已用独立 UUID。
- **豆包「刷新未取到信息」修复——换用权威数据源**：抓取官网 `desktop_online_web` bundle 取证，`GetCampaignV3Detail`（`/alice/ug/campaign/v3/detail/`）与 `LandingCheckin`（`/alice/ug/campaign/landing/checkin`）**都要求 `AgwCommonParam` / `biz_params`**（官方 SDK 在页面内生成的风控公共参数），缺失时服务端拒；此前 App 未带这些参数，导致刷新长期取不到。新增主数据源 `POST /alice/commerce/sale/subscription/quota/summary/`（body `{"product_line":"membership"}`）→ `data.incentive_quota_section` 中 `window_type=3` 的 `used_amount`/`total_amount`，即**签到奖励的实际额度池**；该接口出处为本机 dsh-connect-doubao 插件源码 `doubao-quota-DLh2lZvL.js:4332`（2026-11-07 实测：cookie 鉴权即可，**不需要 a_bogus/msToken 签名**）。现在两个数据源并行取，额度池为准、活动详情为补充；卡片新增「活动赠送额度：已用 X / 共 Y」显示。请求头补齐官网口径（`agw-js-conv`/`x-flow-trace`/`sec-ch-ua*`/`sec-fetch-*`/`accept-language`）。
- **豆包错误码人话化**：710010702（需官方 SDK 风控字段）、710012001（登录态失效）、710022004（人机验证/频控）分别给出对应处置建议，不再只显示裸 code。
- **「官网签到」指向真实活动落地页**：改指 `https://www.doubao.com/pc/agent-explore`（官网 bundle 的 agent-explore 入口）。
- **限制**：豆包签到动作（领取额度）仍需在官网页面完成（`biz_params`/`AgwCommonParam` 由官方 SDK 生成，App 不伪造）；TeleAgent 与豆包均**未做真机验证**（本机为开发环境），WebView 登录页渲染、移动端风控表现需装机确认。

## v2.7.6（2026-12-01，versionCode 27，本地未发布）

- **豆包卡片去除「领取今日额度」按钮**：签到接口被服务端风控（710010702），HTTP 领取注定失败，按钮只会制造挫败感。卡片现在只保留「刷新状态」+「官网签到」（官网内完成签到）；`runDoubaoCheckin` 死代码移除。刷新完成后弹 toast 明示同步结果（今日已领/今日未领/未取到+原因），不再静默刷新；状态接口结构未命中时错误里附服务端原始响应片段，便于定位是否接口改版。
- **TeleAgent 候选值全量验证**：v2.7.5 补齐网关路由头后仍失败的两种可能——(a) 扫到的第一个 eyJ 值不是登录 token（官网 localStorage 里可能有多个 JWT，如设备指纹）；(b) 租户前缀不在猜测列表。修复：WebView 扫描回传**全部**候选值，MainActivity 对每个候选 × [直验 + 8 租户前缀] 共 N 种组合逐一真实请求验证；弹窗展示「最后一次服务端返回」+ 完整诊断（keys/samples），失败可直接读屏反馈。
- **限制**：若组合全败且诊断显示 token 值形态正常（eyJ 三段），则问题在租户本身——按弹窗诊断反馈，再针对性补租户。

## v2.7.5（2026-12-01，versionCode 26，本地未发布）

- **TeleAgent 登录态验证失败的根因修复——缺网关路由头**：查证本机 wire-verified 插件源码 `sign.js:171-184`，业务接口（user_info/companyStore）实际要带 4 个头：`X-App-Version: 2.5.0`、`X-Superagent-Timestamp`（秒）、`X-Superagent-Nonce`（UUID）、`X-Route-Target: ops-gateway`——之前只发 X-Token 被网关拒绝，导致所有候选（裸 JWT + 租户前缀）都验证失败。`TeleagentClient.get()` 已按插件口径补齐（Accept 收窄为 application/json，移除无效的 X-Client-Platform）。
- **TeleAgent 失败诊断改为完整弹窗**：诊断信息（keys/samples/来源）不再截断成 toast，改为 AlertDialog 全文展示并写入运行日志，装机失败可直接读屏反馈。
- **豆包 710010702 处置改为「官网签到」入口**：社区实测结论该码=服务端要求官方 SDK 风控字段，App 侧 HTTP 请求无法绕过。豆包卡片新增「官网签到」按钮——用已登录的 WebView 会话直接打开豆包官网，在官方页面内完成签到（官方 SDK 流程）；`DoubaoLoginActivity` 支持 `target_url` 外部指定目标页。
- **限制**：TeleAgent 若补齐头后仍验证失败，按弹窗里的诊断信息反馈；豆包官网签到入口的「天天领额度」页面位置以官网实际形态为准。

## v2.7.4（2026-12-01，versionCode 25，本地未发布）

- **TeleAgent 不再拒绝裸 JWT**：装机反馈「取到的凭证缺少前缀」。查证本机插件源码 `credentials.js` 确认口径——token 为 `<tenant>:<JWT>` **或至少 3 段 JWT 均可**（上一版误拒裸 JWT）。修复：扫描改为「值中含 eyJ 即候选」，优先取带租户前缀的整串；MainActivity 先直接验证裸 JWT，失败再按常见租户（web/teleagent/teleai/chinatelecom/h5/app/pc/desktop）逐个真实请求验证，通过即采用；全部失败时如实提示并把 keys/samples 摘要写进运行日志。命中来源（哪个键）随结果回传。
- **豆包登录页补环境指纹伪装**：v2.7.3 只改 UA 仍被拦，追加注入 JS 伪装 `navigator.platform/plugins/languages/webdriver` 与 `window.chrome`（豆包 Web 端环境检测项），页面开始/结束各注入一次。
- **豆包签到 710010702 诊断增强**：失败原因里附服务端原始响应片段（截断 200 字符），写运行日志便于定位；请求保持社区验证口径（纯 Cookie + 桌面 UA，不伪造 device_id 等指纹参数——伪造会加剧风控）。
- **限制**：豆包签到若服务端按 IP/环境判风控（710010702），App 侧无法可靠绕过，只能官方页面完成；TeleAgent 若所有租户候选都验证失败，按运行日志 samples 反馈再修。

## v2.7.3（2026-12-01，versionCode 24，本地未发布）

- **修复豆包登录页风控拦截**：豆包官网对 Android WebView 默认 UA 有环境风控（登录页被拦截）。`DoubaoLoginActivity` 的 WebView 改为伪装桌面 Chrome UA（与 `DoubaoClient` 签到请求的 UA 一致），避免登录页直接出拦截。
- **修复 TeleAgent「登录了但未检测到登录状态」**：原实现只认死键 `localStorage.operToken`，官网改版或键名变化时必然漏检。改为全量扫描 `localStorage` + `sessionStorage` + `document.cookie`：优先匹配值以 `eyJ` 开头的 JWT（X-Token = `<tenant>:<JWT>`），其次键名含 token 的非空值；「我已登录」按钮不再等自动检测、始终可点手动确认；扫描来源（哪个键）随结果回传并写入运行日志。凭据缺 tenant 前缀（纯 JWT）时如实提示放弃，不盲猜租户。
- **限制**：豆包风控若在签到请求侧触发 `710010702`（需官方 SDK 风控字段），仍无法绕过，如实提示去官方页面；TeleAgent 键名若既非 token 形态也非 JWT 形态，需按运行日志里的 keys 清单再修。

## v2.7.2（2026-12-01，versionCode 23，本地未发布）

- **修正「连续签到奖励」口径：按一个自然月计算**。用户指出领奖弹窗里的连续签到奖励是按自然月计算的；用本机真实凭据只读实测 `GET /v2/activity/growth/streak` 证实：2026-12-01 返回 `data.streak.days=1` / `month_total_days=1` / `next_tier="7d"` / `next_tier_remaining=6`（若按 6-17 上线日滚动应为 197 天），三档状态全 `locked`——即连续签到**每月 1 日重新起算**，与签到状态接口的 `streak_days`（跨月滚动，实测 43）是两个口径。
- 领奖弹窗「连续奖励分档」标题从「当前连续 N 天」（滚动口径，与月度档位不匹配）改为「按自然月计算，本月连续签到 X 天」，并附「距 7 天档还差 N 天」进度（取 `next_tier` / `next_tier_remaining`）；说明文字补充「连续签到奖励按一个自然月计算（每月 1 日重新起算），与主卡片「连续签到」的跨月滚动天数是两个口径」。
- `RedeemInfo` 新增 `monthStreakDays` / `nextTier` / `nextTierRemaining` 三个字段（`OAuthClient` 从 `data.streak` 解析；未取到显示「—」不伪造）。主卡片「连续签到」仍用滚动口径（另一个真实指标），未改动。

## v2.7.1（2026-12-01，versionCode 22，本地未发布）

- **新增「电信 TeleAgent 签到」分区，登录与 WorkBuddy、豆包都独立**：TeleAgent（中国电信天翼 AI 星辰超级智能体）是电信账号体系，凭据是官网 Web App `localStorage.operToken`（`<tenant>:<JWT>`，即 X-Token），不是 Cookie 也不是 Bearer。登录走新增的 `TeleagentLoginActivity`——WebView 打开 `agent.teleai.com.cn/teleagent`，用户登录后点「我已登录」，用 `evaluateJavascript` 读 localStorage 的 operToken 回传（由 UI 线程 + CountDownLatch 桥接），`user_info` 验证有效性并取回昵称后由 `SecureStore` 加密保存（独立 key `teleagent_accounts_v1`，备份导出/导入同步覆盖）。
- **签到接口**（口径来自本机 `dsh-connect-teleagent` 插件源码，2026-11-04 wire-verified；非官方文档）：状态 `GET /user/portal/companyStore/v2/checkDayTask`（`data.daily_task.{claimed_today, daily_claimable_points, total_claim_days, total_claimed_points}`）；领取 `GET /user/portal/companyStore/checkTask?type=daily_login`（**GET 不是 POST**，官方客户端同口径；领取后回查 checkDayTask 拿权威状态）；积分余额 `GET /user/portal/companyStore/userCenter`（`data.current_points_balance`，字符串两位小数）。只带 `X-Token` 头，**不需要推理接口那套 HMAC 签名**。
- **三态按钮**：今日已领 → 灰色「已领」；未领 → 蓝色「领取今日积分」；状态未取到 → 灰色不可点。卡片显示连续签到天数、今日可领、积分余额；接口失败显示「—」与原因，不伪装成已签或 0。
- 顶部「刷新」同步强制刷新 TeleAgent 账号；卡片支持单独「刷新状态」与「删除」（二次确认）。
- 顺带修复 v2.6.1 遗留缺陷：导入备份后豆包 / TeleAgent 内存列表不重载的问题。
- **限制**：接口为非公开接口，随时可能改版；WebView 登录页能否正常读取 localStorage 需真机验证；本机无 Android 真机，未做真机安装测试。

## v2.6.1（2026-11-30，versionCode 21，本地未发布）

- **新增「豆包签到」分区，登录方式与 WorkBuddy 完全独立**：豆包是字节系账号体系，凭据是 `doubao.com` 会话 Cookie（`sessionid`），与 WorkBuddy 的扫码 OAuth Bearer token 没有任何共享。登录走新增的 `DoubaoLoginActivity`——内嵌 WebView 打开豆包官网登录页，用户自行登录，点「我已登录」后用 `CookieManager` 提取整串 Cookie 回传，由 `SecureStore` 加密保存（独立 key `doubao_accounts_v1`，备份导出/导入同步覆盖）。
- **签到接口**（口径来自社区实测记录，非官方文档）：领取 `POST /alice/ug/campaign/landing/checkin`，body 仅 `{"scene":"pc_incentive_task_mvp_v3"}`；状态 `POST /alice/ug/campaign/v3/detail/`。纯 Cookie 鉴权，无 `a_bogus`/`msToken` 签名，`device_id` 空可过，服务端幂等（`idempotent` 字段，重复请求不重复发放）。
- **三态按钮**：今日已领 → 灰色「已领」；未领 → 蓝色「领取今日额度」；状态未取到 → 灰色不可点。领取成功后显示连续天数与今日额度；接口失败显示「—」与原因，不伪装成已签或 0。
- **风控边界**：遇业务码 `710010702`（页面要求官方 SDK 风控字段 `biz_params`/`AgwCommonParam`）时明确提示「需要在豆包官方页面完成签到」，不伪造字段、不自动重试。
- 顶部「刷新」同步强制刷新豆包账号；豆包卡片支持单独「刷新状态」与「删除」（二次确认）。
- **限制**：豆包接口为非公开接口，随时可能改版；WebView 登录页若被豆包前端环境检测拦截需真机验证；本机无 Android 真机，未做真机安装测试。

## v2.5.10（2026-11-30，versionCode 20，本地未发布）

- **真正修复「本月签到」始终显示「—」**：v2.5.8 / v2.5.9 两版都假定服务端返回 `checkin_dates` 逐日签到数组，方向从一开始就错了。本版用本机两个账号、`www.workbuddy.cn` / `www.codebuddy.cn` / `copilot.tencent.com` 三个官方域名的真实响应交叉验证，确认：
  - `checkin-activity-status` 的 `checkin_dates` 恒为 `null`，`week_checkin_days=0`、`week_progress` 全 `false` —— 服务端不返回逐日签到明细；
  - 服务端也**没有**"本月签到天数"字段；两个候选签到记录接口均返回 404；
  - `/activity/growth/heatmap` 的逐日 `cells[].score` 是"成长活跃分"，口径是活跃不是签到，不可冒充；
  - 官方桌面端 `growth-active.js` 亦注明成长中心日历读 `data.streak.days`、不用月度总数。
- **改用可验证字段推算**：`checkin_dates` 保留为「将来服务端真给数组」时的精确源；当前以 `streak_days`（连续签到天数）+ `today_checked_in` + 当月已过天数严格推算本月天数（`min(streak, 当月日号)`）。实测 `streak=43`、`total_credits=4300`（每日 100 分）吻合，佐证 streak 为连续签到天数；本例 11 月推算为 30 天。
- **严格区分事实与推断**：推算值在统计格加「推算」角标、卡片下方注明"服务端未提供逐日明细，按连续签到天数换算"；运行日志写明实际采用的数据源（精确计数 / 推算 / 无）。`streak_days<=0` 或日期无法解析时仍显示「—」，不伪造数字。
- 二次兜底：签到状态接口整体失败时，改用 `/activity/growth/streak` 的 `data.streak.days` 再推算一次；精确定位该节点，避免误命中 `redemption_status.tiers[].days`（7/14/28）。该端点的 `month_total_days` 是"本月总天数"口径，已排除不用。

## v2.5.9（2026-11-30，versionCode 19，本地未发布）

> 注：本版对「本月签到」的修复**无效**（装机后仍显示「—」），根因与正确处理见 v2.5.10。保留此记录以免重复踩坑。

- **应用显示名改为 T-Mobile**：`app_name` 与顶部主标题同步；`applicationId` 仍为 `com.example.wbaccount`，覆盖安装不丢账号数据。
- **刷新按钮上移**：从提示行移到顶部标题栏、紧跟主标题之后；点击仍强制并发刷新所有已登录账号，不受 30 秒节流影响。
- 曾尝试重写 `checkin_dates` 解析并加真机诊断日志——因服务端该字段恒为 `null`，这些兼容逻辑无从生效。

## v2.5.4 ~ v2.5.8（2026-11-30，versionCode 14~18，本地未发布）

- v2.5.4：新增「今日消耗」，走 `get-user-request-usage` 明细按 `requestId` 去重求和。
- v2.5.5：领奖改为「猫猫旅行奖励 + 连续奖励分档」清单，三态按钮（已领 / 未领 / 领取）；连续奖励仅展示状态。
- v2.5.6：连续奖励接口改 GET + `copilot.tencent.com` + 动态键解析；猫猫旅行「今日积分」改用 `travel/records` 汇总值。
- v2.5.7：旅行地点兼容 `name` / `code` / 字符串，并用今日旅行记录地点回退。
- v2.5.8：设置页当前账号显示完整信息；新增「本月签到」统计格；「添加账号」入口移入设置页。

## v2.5.3（2026-11-30，versionCode 13）

- 派遣按钮：今日已派遣时显示「已派遣」并灰化不可点，避免重复派遣触发服务端 403。

## v2.5.2（2026-11-28，versionCode 12）

- 修复桌面图标不更新：换用全新图标资源名 `ic_appicon_new` 强制 launcher 重新加载；自适应前景改为放大的猫脸，小尺寸下更清晰。

## v2.5.1（2026-11-28，versionCode 11）

- 移除「编辑档案」「退出登录」入口：账号卡片底部操作行、设置页「新增档案」按钮及相关逻辑全部删除；保留「删除账号」。
- 状态栏改为沉浸式：状态栏透明、内容延伸到栏下，顶部与底部自动留安全距离，状态栏融入极光背景。
- 补齐 Android 8+ 自适应图标：新增 5 档前景图与 `ic_launcher.xml` / `ic_launcher_round.xml`，Manifest 增加 `roundIcon`。
- 修复「刷新」按钮：原来有 30 秒节流，短时间点击可能一个账号都不拉；现在强制并发刷新所有已登录账号，提示实际刷新数量。
- 签名凭据移出源码：`signing.properties` 与 `*.keystore` 加入 `.gitignore`，构建脚本改为从本地配置读取。

## v2.4.2（2026-11-28，versionCode 10）

- 制作并换入应用图标：「暴富喵」黑金赛博风格，5 档 mipmap 资源。

## v2.4.1（2026-11-28，versionCode 9）

- 「当前积分」改为积分余额，走 `get-user-resource-summary` 接口的 `data.TotalCredits`。
- 取消自动签到 / 自动旅行，改为纯手动操作；删除相关开关与批量执行逻辑。

## v2.3.5（2026-11-28，versionCode 8）

- 修复「今日获得」恒为 0：改为 `today_credit` + 猫猫旅行当日 `reward_credit` 汇总。
- 修复旅行剩余时间算法：由绝对时间戳改为 `arrive_at - server_now`。
- 多账号状态并发拉取，按账号 ID 隔离，单账号失败不影响其它账号。

## v2.3.4（2026-11-28，versionCode 7）

- 修复加密崩溃：Android Keystore 的 AES-GCM 不允许调用方传 IV，改为由 Keystore 自动生成。此前令牌保存静默失败，导致账号列表为空。

## v2.3.3（2026-11-28，versionCode 6）

- 修复「登录成功但界面刷新失败」：加密存储加同步锁，界面分四段刷新，异常写入 `crash.log`。

## v2.3.2（2026-11-28，versionCode 5）

- 修复点击「我已登录」闪退：后台遍历账号列表与主线程新增账号并发导致 `ConcurrentModificationException`，改用快照遍历与并发容器。

## v2.3.1（2026-11-28，versionCode 4）

- 登录改为社区参考模块的扫码流程（`auth/state` + `auth/token` + `login/account`）。
- 界面重构为三页导航（账号 / 运行日志 / 设置），一个账号一个玻璃模块卡。
- 接入签到、积分、猫猫旅行状态与操作接口。

## v1.2（2026-11-28，versionCode 3）

- 液态玻璃视觉：极光渐变背景 + 半透明玻璃卡片。
- 改为一个账号一个模块的布局。

## v1.1（2026-11-28，versionCode 2）

- 接入官方 OAuth 2.1 授权码扫码登录，令牌按账号隔离存储。

## v1.0（2026-11-28，versionCode 1）

- 初始版本：本地加密多账号档案、手动录入套餐额度与续费日期、剪贴板加密备份 / 导入。
