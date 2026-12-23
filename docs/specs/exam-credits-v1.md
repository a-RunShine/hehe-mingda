# 成绩与学分汇总 + 期末考试查询 规格 (v1)

- Status: PR1 已实现；PR2 待实现
- Scope: `android/core-signer`, `android/core-campus`, `android/app`
- 相关守门: `tests/test_android_retro_guardrails.py`, `tests/test_android_color_module.py`, `tests/test_android_source_contract.py`

## 1. 入学前学期过滤（PR1，全站统一）

- 身份解析：`StudentProfileParser` 从 `/jwmobile/biz/user/info` 读 `xznjdm`（优先，4 位年份）与 `xznj`（兜底，提取 4 位年份）。
- 持久化：`StudentProfile.admissionYear: Int? = null`；客户端沿用 `UiPreferences`（`student_name` / `student_class` 同文件）保存 `admission_year`，旧版本缺键读出 `null`。退出 / 换号时随 `clearIdentity()` 清掉。
- 纯函数：`filterTermsByAdmissionYear(terms, admissionYear, fallbackUsername)`（`core-signer/StudentProfile.kt`）。
  - 年级优先取 `admissionYear`（合法范围 `2015..2035`）；为空或非法时，降级取 8 位以上纯数字学号的前 4 位；
  - 只保留起始学年 `>= 入学年份` 的 `YYYY-YYYY-N` 学期（`2024` 级保留 `2024-2025-1` 及之后）；非标准 id 原样保留；
  - 解析不出合法年份，或过滤后为空时回退原列表，绝不误藏真实学期。
- 应用范围：成绩页学期列表（`MainActivity` 的 `scoreTermsLoader`）与课表学期切换（`ScheduleTermCatalog.choices` / `ScheduleTermBrowser`）。

## 2. 正方完整成绩与最低毕业学分（PR1，只读）

- 站点：复用 `CampusSite.JWXT`（无瑞数、已有 SSO 会话）。
- 个人成绩查询：`POST /jwglxt/cjcx/cjcx_cxXsgrcj.html?doType=query&gnmkdm=N305005`
  - 表单：`xnm`、`xqm`、`queryModel.showCount=500`、`queryModel.currentPage=1`；全学期查询 `xnm=""`、`xqm=""`。
  - 解析字段：`kch`、`kcmc`、`kcxzmc`、`xf`、`cj`、`jd`、`ksxz`、`sfzf`、`cjzf`、`xnmmc`、`xqmmc`（`ZhengfangScoreParser`）。
  - 取整规则：`sfzf`/`cjzf` 为真或成绩含「作废」标记 `invalidated`；缺成绩 / `-` / 空串为 `null`，不是 0。
- 最低毕业学分：`POST /jwglxt/jxzxjhgl/jxzxjhck_cxJxzxjhckIndex.html?doType=query&gnmkdm=N153540`
  - 按 `njdm_id`（当前入学年级）尝试读取 `zdbyxf` 与可选分类最低要求（`zdxf` / `minCredit`）。
  - 读取失败、字段缺失或 `<= 0` 一律返回 `null` / 空映射，绝不造假数，也绝不把 `0` 当成要求。
- 四态：`CreditFetch` / `Readout<CreditSummary>` 区分 `SESSION`（重新验证）、`TRANSPORT`（重试）、`NO_DATA`（空数据）。
- 单学期兼容：`ZhengfangScoreSource` 实现 `ScoreSource`；`FallbackScoreSource` 优先正方，正方不可用（失败或空数据）时回退既有 `GatewayScoreSource`，单学期表继续走 `ScoresReadout` + `FileScoreCache`。

## 3. 学分汇总纯领域模型（PR1）

文件：`android/core-campus/.../campus/scores/CreditSummary.kt`（零 Android 依赖）。

- 通过判定：排除作废；数值成绩 `>= 60.0` 算通过；等级制文字成绩排除「不及格 / 不合格 / 未通过 / 不通过 / F / 缺考 / 缓考 / 取消」后算通过；未出分不算通过。
- 去重口径：同一门课优先按非空 `kch`，否则按规范化课程名（去空白、忽略大小写）；补考 / 重修多条通过记录只计一次学分，展示取最高成绩（等级制按优良中及格排序），同分取最新学期。
- 顶层三类：按 `kcxzmc` 关键词归组，含「实践 / 实验 / 实习 / 设计」优先归**实践**，含「选」归**选修**，含「必 / 基础 / 学位」归**必修**，其余归**其他**。
- 细分分类：保留学校返回的 `kcxzmc` 原文分组，每组包含已修学分、学校要求（`> 0` 才有效）、用户自设目标（`UiPreferences.credit_targets`，JSON 编解码 `CreditTargetsCodec`）与已通过去重课程明细（课程名、学期、学分、成绩、绩点）。
- 总览：`totalEarnedCredits`、`minGraduationCredits`、完成比例 `graduationFraction` / `graduationPercent`；生效目标为自设目标优先、否则学校要求；无目标时 `targetMet = null`。

## 4. 成绩与学分页 UI（PR1）

文件：`android/app/.../ui/campus/scores/ScoresScreen.kt`。

- 顶栏复用 `Common.kt` 的 `SecondaryTopBar`（标题「成绩与学分」），保留眼睛隐藏分数按钮；配色全部来自 `AppColors`，零颜色字面量。
- 顶部双段切换：「全部学期」/「单学期」。
- 全部学期：
  - 总览卡：大号「已修」，有最低毕业学分时紧跟 `/ 要求` 与百分比 + 品牌红进度条 + 必修 / 选修 / 实践三栏小计；
  - 分类分节列表：按必修 / 选修 / 实践（/ 其他）分节，节标题只放节名与小计；
  - 分类行：分类名 + 右侧数字（有目标显示 `已修 / 目标`，否则显示已修 + 「设目标」），底部细进度条（达标 `AppColors.Ok`、未达标品牌红、无目标轻灰占比条）；
  - 点击分类行平滑展开 / 收起课程明细（课程名、学期 · 学分、成绩）；
  - 「设目标」打开轻量弹窗，支持输入数字保存本机或清空恢复默认，弹窗内提示「各分类毕业学分要求请对照所在学院的培养方案填写」。
- 单学期：沿用现有学期 chip、概览与逐门成绩表，学期列表已按入学年份过滤。

## 5. 期末考试查询（PR2，待实现）

- 接口：复用 `CampusSite.JWXT` 只读会话，查询正方考试安排接口（`/jwglxt/kwgl/kscx_cxXsksxxIndex.html?doType=query&gnmkdm=N358105`，按 `xnm`、`xqm` 查询）。
- 解析字段：`kch`、`kcmc`、`ksmc`（考试名称）、`kssj`（考试时间）、`cdmc`（考场）、`zwh`（座位号）、`ksxz`（考试性质）。
- 状态：与成绩相同区分未登录 / 会话过期 / 网络失败 / 空数据，空数据不伪装成「没有考试」错误。
- UI：成绩与学分页新增「考试」入口或分段视图，按时间排序展示课程、时间、考场、座位号；不写入任何课表或签到判定。
- 验证：JVM 单测覆盖解析、排序与空态；不引入任何写接口。
