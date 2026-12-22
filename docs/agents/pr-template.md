# PR 正文模板

首行写 `Closes #n` 或 `Refs #n`（无关联票可省略），正文只保留以下三个小节，结构由 `scripts/check_pr_body.py` 校验。

```markdown
Closes #12, #13

## Summary

<图 / diff 草图 / 目录树>

## Evidence

- **Before:** <截图 / 输出 / 失败的测试>
  **After:** <截图 / 输出 / 通过的测试>

## Merge Danger

**Door:** <one-way 或 two-way>

<可选：说明>

**Blast Radius:** <一个词>

<可选：合并后可能的连带影响>
```

## Summary 视图选择

不罗列文件列表，按改动性质选最小视图：逻辑用伪代码，控制流用调用树，UI 结构用组件树，大范围重构用浅层目录树，交互/数据流用 Mermaid，形状增删用 diff。

## Evidence

| 情况 | 要求 |
|---|---|
| 新增/修改测试 | 必须给出**新测试在旧实现上失败**的证据 |
| 修改守门脚本 | 必须给出**注入违规后它变红**的证据（见 `CODING_STANDARDS.md`） |
| 行为类重构 | 点名仓库内可重放的测试或命令；一次性本地模拟须注明，不能作唯一 before/after |
| 纯文档改动 | `python scripts/check_all.py` 通过即可，写清改了哪几处、为什么改 |
| 涉及配置/坐标 | 写清「哪些数值改了、哪些没动」 |
| 涉及签到坐标 / 周次解析 | 须给出 L2 干跑、真机实签或真实课表重放的 before/after |
| 重放 / 基线对比 | 提交**可重跑的生成器或精确命令** |

## Merge Danger 高危项

`Door` 填 `one-way`（难回退）或 `two-way`（可 `git revert`）；`Blast Radius` 填一个量级词（如 `docs-only`、`layout`、`consumers`、`repo-wide`）并补一句连带影响。

| 东西 | 为什么危险 |
|---|---|
| 签名位置与楼栋默认点 | 错了会签到错误的位置，服务端拒签或记错考勤 |
| 账本与状态迁移语义 | 已签记忆失效 = 对同一活动重复提交，服务端不限次数、没有熔断 |
| `AGENTS.md` 的规则 | 所有后续 agent 都读它。改错了是系统性偏差 |
| 任何守门脚本 | 守门失效是静默的 —— 它会继续显示「通过」 |
