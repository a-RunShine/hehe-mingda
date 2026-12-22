# AGENTS.md

**民大,Hehe**（`com.hehe.mingda`）Android App 公开主开发仓库。

## 架构边界

- `android/core-signer`、`core-campus`、`core-clockin`：纯 JVM 核心，禁引 Android 依赖。
- `android/app`：Compose 界面、平台适配、SSO 会话桥接与后台服务。

## 安全与导航

- 严禁提交真实身份、凭据、未脱敏抓包或正式签名密钥；测试与契约样本须脱敏。
- 所有改动经分支与 PR 合入 `main`。
- 指针：`DESIGN_STANDARDS.md`｜`CODING_STANDARDS.md`｜`GLOSSARY.md`｜`docs/adr/`｜`docs/agents/android-code-map.md`｜`docs/agents/pr-template.md`｜`docs/agents/issue-tracker.md`｜`docs/agents/domain.md`｜`docs/shared-assets/`。
