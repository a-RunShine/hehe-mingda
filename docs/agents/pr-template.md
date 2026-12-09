# PR 正文模板

AGENTS.md 的「改动流程」第 3 步指向这里。**所有 PR 按这个格式写。**

三个小节，顺序固定，不要加前言、不要写「本 PR 做了什么」的散文。

**第一行必须是声明**（合 `main` 写 `Closes #n`；合 `integration/*` 阶段切片 PR 写 `Refs #n`，无关联票可省略）：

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

### 为什么关闭声明必须写在正文里

**GitHub 只认 PR 正文第一行的 `Closes`，不认标题、不认评论、不认 commit message。**

2026-11-24 发生过一次：PR #34 合并前我按这个模板重写了正文，模板没有这个位置，
那段 `Closes #12` … `Closes #20` 就丢了。结果合并之后 **11 个 issue 一个都没关**，
得手工补关。

放在最前面而不是文末，是因为文末容易在改稿时被整段替换掉——这次就是这么丢的。

---

## Summary —— 挑最小的那个视图

目的是让人**一眼看出关键点**，不是罗列改动文件。按改动性质选一种：

### 逻辑 / 算法 → 伪代码

```text
on(save)
  if content is unchanged
    return cached result
  write new content
  return fresh result
```

### 运行时控制流 → 调用树

```text
submitForm
  createSession
    persistPrompt
    launchAgent
  navigateToSession
```

### UI 结构 → 组件树（含关键状态与模块边界）

```text
<SessionPage> (apps/example/src/routes/session.tsx)
  useSessionEvents()
  <SessionToolbar>
    <RunSkillButton> (packages/ui)
```

### 文件职责 / 大范围重构 → 浅层目录树

```text
src/
├── commands/       # parses user actions
├── sessions/       # owns session state
└── transport/      # sends API requests
```

### 组件交互 / 数据流 → Mermaid

```mermaid
sequenceDiagram
    participant User
    participant UI
    participant Daemon
    User->>UI: choose command
    UI->>Daemon: send expanded prompt
    Daemon-->>UI: stream result
```

### 已有形状不变、只是增删 → diff

组件改动：

```diff
 <SessionPage>
   useSessionEvents()
   <SessionToolbar>
+    <RunSkillButton />
   <SessionTimeline>
+    <SkillResultCard />
```

文件布局改动：

```diff
 src/
 ├── commands/
+│   └── show-me.ts       # expands the slash command
 ├── sessions/
-└── transport.ts
+└── transport/
+    ├── client.ts
+    └── stream.ts
```

状态 / 控制流改动：

```diff
 on(save)
-  write content
+  if content is unchanged
+    return cached result
+  write new content
+  invalidate cache
```

### 整块都是新的 → 贴完整代码

当省略上下文会藏住归属或顺序，或读者需要一个能直接抄的目标形状时。

### 选型指导

每个视图挨着它所支撑的那句话放。**只保留回答当前问题所需的那几个调用、文件、props、状态与边界。**

可以用一种，也可以用几种，但**几乎不会全用**。别把人淹了。

---

## Evidence —— 必须给 before / after

证明这个改动真的工作，而不是「我写了代码所以它应该工作」。

- **截图是 S 级** —— 环境允许且改动是视觉的时候
- **执行结果 A 级** —— 测试输出、控制台输出。写清「哪条测试从失败变成通过」

### 本仓库的具体要求

这个仓库对一个 PR 的验证有硬性标准，别跳过：

| 情况 | 要求 |
|---|---|
| 新增/修改测试 | 必须给出**新测试在旧实现上失败**的证据。只在旧代码上也通过的测试，只证明它自洽 |
| 修改守门脚本 | 必须给出**注入违规后它变红**的证据。见 `CODING_STANDARDS.md` 第 1 条 |
| 行为类重构（搬移执行序列） | Evidence 必须点名仓库内可重放的测试或命令；一次性本地模拟要注明「本地一次性、未提交」，不能作为唯一 before/after。守门迁移可把新守门直接喂给基线提交的旧源码（`git show <base>:<file>`）来生成 Before。 |
| 纯文档改动 | `python scripts/check_all.py` 通过即可，但要说清改了哪几处、为什么改 |
| 涉及配置/坐标 | 明确写出「哪些数值改了、哪些没动」 |
| 涉及签到坐标 / 周次解析 | 必须给出一次 L2 干跑、真机实签或真实课表重放的 before/after；只有单测和 CI 绿不算验证 |
| 重放 / 基线 / before-after 对比 | 必须提交**可重跑的生成器或精确命令**；只有一份静态 JSON 不算证据。截图仍按上面的 S/A 级规则 |

模板（照抄，别省）：

```
**Before:**
```
```
4 failed, 4 passed        <- 旧实现上跑新测试
FAILED test_SCAN活动提交detail里下发的code    assert '' == 'ACT-XYZ'
```

**After:**
```
```
27 passed
```
```

---

## Merge Danger —— 这扇门能不能退回来

### Door

**one-way**：合并后难以回退。数据迁移、凭据轮换、对外承诺、删掉的东西。
**two-way**：合并后可以干净回滚。纯代码、纯文档、纯测试。

判断方法：**合并之后 5 分钟发现错了，能不能 `git revert` 完事？** 能就是 two-way。

### Blast Radius

一个词，说清影响范围的量级。例子：`layout`、`consumers`、`mobile`、`docs-only`、`repo-wide`、`single-file`。

再补一句**可能的连带影响**——不是复述改动，而是「合并之后什么可能跟着变」。

### 本仓库的高危项（写这两个小节时对照）

| 东西 | 为什么危险 |
|---|---|
| 签名位置与楼栋默认点 | 错了会签到错误的位置，服务端拒签或记错考勤 |
| 账本与状态迁移语义 | 已签记忆失效 = 对同一活动重复提交，服务端不限次数、没有熔断 |
| `AGENTS.md` 的规则 | 所有后续 agent 都读它。改错了是系统性偏差 |
| 任何守门脚本 | 守门失效是静默的 —— 它会继续显示「通过」 |
