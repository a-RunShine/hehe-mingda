# 取件码与身份码调查（2026-12-09）

> 只做公开信息核实，未登录任何账号、未抓取需要登录的数据。文中「确认」指公开页面源码或官方文档直接可见；「推断」指基于公开信息的判断。

## 现场事实

- 西南民族大学新校区南区体育馆快递驿站同时使用两套系统：黄色告示牌为驿收发（顺丰系），柜台设备为菜鸟校园版「组合取件码」。
- 驿收发告示牌流程：微信扫码 → 手机号 + 短信验证码登录 → 首页右上角或「我的」里打开身份码。
- 柜台二维码标注「淘宝扫一扫」，页面属于菜鸟校园渠道（`from=XY`）。

## 驿收发

- **确认**：身份码页面用一维条形码 + 数字码展示，绑定登录手机号；页面按约 180 秒刷新一次。
- **确认**：公开 H5 身份码页面依赖微信小程序登录态，普通浏览器无法完成流程。
- **实测**：告示牌二维码解析出的 `ant.yshoufa.com/g?stationId=...` 链接在普通浏览器与微信 UA 下均返回 404。它可能只能在微信小程序环境打开，具体以现场重新扫码为准。
- **未查到**：面向第三方开发者的驿收发取件码/身份码开放接口。

## 菜鸟

- **确认**：柜台二维码指向菜鸟「组合取件码」H5。普通浏览器/WebView 打开只显示「请用淘宝/菜鸟/支付宝/闲鱼扫一扫」，不显示取件码。
- **确认**：页面识别到淘宝容器后会跳转到官方身份码页；取码接口依赖淘宝登录态。
- **确认**：`from=XY` 走校园渠道分支（对应校园版页面与 appId），不是闲鱼分支。
- **确认**：菜鸟开放平台的开发者协议要求法人或其他组织，个人开发者无法入驻；平台上的驿站接口面向驿站设备/服务商，不是「查我的身份码」的消费者接口。

## WebView 路径核实（同日补充）

基于同类开源项目（HandyCode、QuickJump 等）的公开源码与 issue：

- **菜鸟身份码页**：`https://page.cainiao.com/cn-app-web/identity-code/index.html#/`。系统默认 WebView UA 即可加载，不需要伪装 Referer；未登录会跳到 `cnlogin.cainiao.com`，由用户在官方页面完成淘宝登录。
- **淘宝身份码 H5**：`https://pages-fast.m.taobao.com/wow/z/uniapp/1011717/last-mile-fe/end-collect-platform/identity-code`，可作为登录入口。
- **驿收发身份码页**：`https://ant.yshoufa.com/yshoufa-h5/#/idCode?accessToken=...` 必须携带官方小程序下发的 `accessToken`；普通 WebView 没有 token，无法出码。同类项目也在 issue 中说明微信小程序内容无法提取。因此驿收发只做「拉起官方 App/小程序」的降级入口，不做 WebView。
- **显示方式**：第一版直接全屏渲染官方页面，不提取、不重画条码，不做 OCR。HandyCode 会读取官方页面里的条码图片地址复制到自己的卡片，但公开渠道没有驿站出库仪识别成功的实测反馈，先按官方原页验证。
- **刷新与前后台**：条码可见时保持屏幕常亮；切后台暂停，回前台若超过 60 秒则重载页面，避免展示过期码。
- **导航边界**：只允许 HTTPS 白名单域名；拦截 `intent://`、`taobao://` 等外部 scheme（降级按钮除外）；新窗口必须由用户手势触发并继续做域名校验。
- **降级深链**：淘宝 `taobao://m.taobao.com/tbopen/index.html?h5Url=<编码后的地址>`（备用 `tbopen://`）；菜鸟深链改过版，有项目改用 `cainiao://router/station_code`，仅单一来源，需真机验证；驿收发包名 `com.yshoufa.ant`，未查到公开 scheme。Android 11+ 需在 Manifest 声明 `<queries>`。
- **许可证**：HandyCode、QuickJump 为 MIT，可借鉴；HuTaoParcelBox 为 AGPL-3.0，ParcelHelper 为 GPL-3.0，不复制代码；MaShangQu 声明冲突且走逆向接口，不参考实现。

## 开放接口结论

- 菜鸟：无个人开发者可用的取件码/身份码接口。
- 驿收发：未查到公开开放平台。
- 商业聚合 API（快递100、快递鸟等）面向企业客户，主要按运单号 + 收件人手机号查取件码；是否覆盖驿收发未确认，且需要把手机号与运单号传给第三方。

## 对实现的含义

- 「在 App 里直接显示身份码」没有官方接口可用；WebView 承载只在菜鸟/淘宝可行，驿收发只能拉起官方 App/小程序。
- 两套系统并存，且都可能更换。站点标识必须来自现场扫码，不能写死。更要先确认这个驿站的取件出库到底扫哪套码：如果只认驿收发身份码，WebView 方案在本站基本不成立。
- 身份码是短时效凭证，等同取件凭据：不落库、不截图、不写日志、不进通知与上报。
- 上游页面与风控随时可能变化，功能必须有降级到官方 App 的路径。

相关决定见 [ADR 0017：取件码功能只承载官方身份码页面](../adr/0017-pickup-code-identity-display.md)。

## 调试原型（2026-12-09）

- 已实现仅 debuggable 包可见的原型页；入口现行为「我的 → 调试（仅调试包） → 快递驿站（仅调试包）」（初版记录为「我的 → 其他 → 取件码（调试）」，分组与行名已随 PR #47 调整）；页面全屏承载菜鸟官方身份码页，另提供「淘宝身份码页」与「打开驿收发 App」两个降级入口。
- 代码位置：`android/app/src/main/kotlin/edu/swun/aci/app/ui/app/pickup/`（页面与纯策略），对应单测在同模块 `src/test` 下。
- 验证状态：JVM 单测、`scripts/check_all.py` 与 `:app:assembleDebug` 通过。release 正式包不出现入口。
- 2026-12-09 真机结果：菜鸟页直接登录不出码；点「淘宝身份码页」后能完成淘宝登录并显示出身份码；切后台超过 60 秒回前台会自动重载。用户当时不在驿站，出库设备是否识别尚未验证。原型据此把默认页改为淘宝身份码页，菜鸟页保留为次要入口。
- 2026-12-10 补充（淘宝校园待取页实验）：在调试原型新增「淘宝待取页」（`https://pages-fast.m.taobao.com/wow/z/uniapp/1100333/last-mile-fe/m-end-school-tab/home`），真机上直接复用了同一 WebView 淘宝登录态并成功加载真实界面与统计（显示「已签收5」「您的 2 个手机号 都未查到包裹」）。日志显示两个次要活动/弹窗请求（`query.user.growth`、`getNextPickUpPopup`）在页内抛出 `mtopjsonp4/5 is not defined` 后触发官方 `TIMEOUT::接口超时` 提示，但核心查包裹请求本身有效。

## 手动同步实现与验证门（2026-12-10，#14）

- 已在「快递驿站」聚合页接入手动「同步」：复用同一淘宝登录态的受控 WebView 加载校园待取页（`m-end-school-tab/home`），把页面**已经渲染出来的文本**交给纯 Kotlin 解析器提取「取件码」，再与本机包裹记录去重合并。
- 同步只新增、不自动改状态：提取为空、或旧待取记录这次没有出现在官方列表里时，原记录保持「待取」，界面只提示缺失数量，由用户自己决定是否标「已取」。
- 次要营销 / 弹窗请求超时（`query.user.growth`、`getNextPickUpPopup`、`mtopjsonp4/5`、`TIMEOUT::接口超时`）只作为非致命提示，不把已经读到的主列表判为失败。
- 未登录、滑块风控或页面改版导致无法提取时，界面明确提示并可一键「打开官方网页」；手动粘贴与系统分享入口继续作为兜底。
- JVM 单测覆盖首次同步写入、重复同步去重、同步缺失不自动标已取、次要噪声容错，以及未登录 / 风控 / 提取失败 / 本地保存失败分支；真实 WebView 提取没有在单测里伪造。

### 发布前必须由真机确认的人工门禁

1. **有真实待取件（待取 > 0）时淘宝校园待取页提取稳定性**：页面结构、取件码文案与列表渲染是否稳定，提取结果是否与官方页面一致。
2. **驿站出库仪对卡片投影及白底高亮度大码页的扫屏识别**：现场设备能否识别手机屏幕上的身份码 / 取件码。

这两项未通过前，快递驿站入口仍只对 debuggable 构建可见（见 [ADR 0017](../adr/0017-pickup-code-identity-display.md)）。

## 主要来源

- 驿收发公开 H5 身份码页面（`/idCode`）与隐私政策：<https://ant.yshoufa.com/yshoufa-h5/appUserAgreement.html>
- 菜鸟开放平台开发者协议：<https://open.cainiao.com/document?namespace=gyuvti&slug=bBk8im3bQLaC5cyx>
- 菜鸟开放平台 `YZ_IDENTITY_PICKUP` 接口说明：<https://open.cainiao.com/api-doc/detail?apiId=YZ_IDENTITY_PICKUP&category=logistics&type=logistic_detail_tech>
- 菜鸟身份码需淘宝授权登录的公开报道（2024-05）：<https://sichuan.scol.com.cn/ggxw/202405/82526276.html>
- Google Play 短信权限政策：<https://support.google.com/googleplay/android-developer/answer/10208820?hl=zh-Hans>
- HandyCode（MIT，WebView 官方页面方案）：<https://github.com/xianhe51920/handycode>
- QuickJump（MIT，深链与降级结构）：<https://github.com/chuhe0719/QuickJump>

## 未验证

- 这个驿站的取件出库实际扫哪套码（驿收发身份码还是菜鸟取件码）。
- 淘宝「有真实待取件」时，`m-end-school-tab/home` 渲染出的取件码与站点结构能否稳定提取到卡片，以及淘宝身份码 H5 的条码元素投影方式。
- 驿站出库仪是否接受手机屏幕上的码；公开渠道没有实测成功的反馈。
- 菜鸟/淘宝身份码的刷新间隔、淘宝登录态在 WebView 里的有效期。
- 身份码在切后台、弱网、长时间步行后的实际表现。
- 驿收发二维码在微信环境中的最终落地页与可直接跳转的小程序路径。
