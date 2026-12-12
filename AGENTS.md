# AGENTS.md

本仓库是 **民大,Hehe**（`com.hehe.mingda`）Android App 的公开主开发仓库。

## 架构概览

- `android/core-signer`：纯 JVM 签到与加密核心（无 Android 依赖）
- `android/core-campus`：纯 JVM 校园服务核心（空教室 / 校车 / 成绩 / 校历）
- `android/core-clockin`：纯 JVM 晚打卡规则与围栏校验
- `android/app`：Jetpack Compose 界面、Android 平台适配、SSO 会话桥接与后台服务
- `prototype/`：当前开发中功能的界面原型单页（仅当 `prototype/README.md` 列有对应功能原型时先改原型，再改 Compose 实现）
- `tests/`：源码结构守门、契约测试与脱敏样本（`tests/fixtures/contract/`）
- `scripts/`：公开凭据守门（`check_public_secrets.py`）、尾换行守门与统一检查入口

## 检查命令

```bash
python scripts/check_all.py          # 凭据守门 + 尾换行 + pytest 结构守门
python scripts/check_all.py --fast   # 仅静态守门（提交前使用）
gradle -p android :core-signer:test :core-campus:test :core-clockin:test :app:testDebugUnitTest
python scripts/install_hooks.py      # 一次性安装本地 pre-commit / pre-push 钩子
```

## 安全与提交规范

- **严禁提交任何凭据或真实身份**：不得入库真实姓名、学号、密码、`Authorization` / `Bearer` 令牌、`JSESSIONID`、`CASTGC`、`totpSecret` 原文、原始未脱敏抓包响应或正式签名密钥（`.jks` / `.keystore`）。
- 契约样本与测试数据必须脱敏后方可提交，由 `scripts/check_public_secrets.py` 与 `CODING_STANDARDS.md` 守门。
- 所有改动通过分支与 Pull Request 合入 `main`，合并前须通过 `android-ci` 全部检查。
- 界面颜色与状态语义以 `DESIGN_STANDARDS.md` 为准；守门与代码审查标准以 `CODING_STANDARDS.md` 为准。
- 领域术语以 `GLOSSARY.md` 为准；架构决策见 `docs/adr/`；代码导航见 `docs/agents/android-code-map.md`；PR 正文格式见 `docs/agents/pr-template.md`；楼栋坐标与图标母版见 `docs/shared-assets/`。

## Agent skills

### Issue tracker

Issues and specs for this repo live in GitHub Issues (`a-RunShine/hehe-mingda`). See `docs/agents/issue-tracker.md`.

### Triage labels

Canonical labels (`needs-triage`, `needs-info`, `ready-for-agent`, `ready-for-human`, `wontfix`). See `docs/agents/triage-labels.md`.

### Domain docs

Single-context (`GLOSSARY.md` + `docs/adr/` at repo root). See `docs/agents/domain.md`.
