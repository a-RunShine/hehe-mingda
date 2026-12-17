# AGENTS.md

本仓库是 **民大,Hehe**（`com.hehe.mingda`）Android App 的公开主开发仓库。

## 架构概览

- `android/core-signer`：纯 JVM 签到与加密核心（无 Android 依赖）
- `android/core-campus`：纯 JVM 校园服务核心（空教室 / 校车 / 成绩 / 校历）
- `android/core-clockin`：纯 JVM 晚打卡规则与围栏校验
- `android/app`：Jetpack Compose 界面、Android 平台适配、SSO 会话桥接与后台服务
- `prototype/`：当前开发中功能的界面原型单页（仅当 `prototype/README.md` 列有对应功能原型时先改原型，再改 Compose 实现）

## 安全与提交规范

- 严禁提交真实身份、凭据、未脱敏抓包或正式签名密钥；测试与契约样本须脱敏。
- 所有改动通过分支与 Pull Request 合入 `main`，合并前须通过 `android-ci` 与独立的 `PR 正文` 模板校验（`.github/workflows/pr-body.yml`，只执行 base 分支脚本）。
- 参考指针：界面语义 `DESIGN_STANDARDS.md`｜审查标准 `CODING_STANDARDS.md`｜领域术语 `GLOSSARY.md`｜架构决策 `docs/adr/`｜代码导航 `docs/agents/android-code-map.md`｜PR 模板 `docs/agents/pr-template.md`｜Issue 与领域说明 `docs/agents/issue-tracker.md`、`docs/agents/domain.md`｜共享素材 `docs/shared-assets/`。
