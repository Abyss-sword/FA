# agent-eval 任务集说明

本目录是 Agent 评测任务集，**只用合成数据**，不读取真实用户记录。

## 文件

| 文件 | 用途 |
|---|---|
| `tasks-v2.json` | 主任务集（44 运行时 + 6 权限探针），用于回归与 baseline 对比 |
| `holdout-v1.json` | 第一版独立保留集（17 + 3），2026-12-01 冻结，不用于关键词调优 |
| `holdout-v2.json` | 第二版独立保留集（20 + 3），2026-12-02 从真实口语变体与 Pi 失败模式整理 |
| `real-user-tasks-template.json` | 真实用户任务收集模板（脱敏后填写，不直接进入评测） |

## 运行

```powershell
# Offline 主任务集
mvn -B -q -s D:\Java\_m2settings.xml test-compile exec:java ^
  -Dexec.mainClass=agent.eval.AgentBenchmarkV2 -Dexec.classpathScope=test ^
  "-Dexec.args=--runtime offline --routing m6 --tasks agent-eval/tasks-v2.json --out .runtime-tmp/bench-v2.json --data-dir .runtime-tmp/bench-data-v2"

# 保留集
... --tasks agent-eval/holdout-v2.json --out .runtime-tmp/bench-h2.json --data-dir .runtime-tmp/bench-data-h2
```

Online/Pi 需要显式付费授权（`AGENT_BENCHMARK_PAID_CALLS_ALLOWED=1`）和 token 上限；
AI 配置需复制到隔离数据目录，跑完删除凭据副本。**3.1 本轮没有新授权，未发起任何付费调用**；
未授权时 runner 直接写 `NOT_RUN_AUTHORIZATION_REQUIRED` 报告。

## 任务字段

- `expectedTools`：必须调用的工具；缺失即硬失败。
- `forbiddenTools`：出现即硬失败。
- `checks`：校验工具结果字段（路径相对完整 payload，如 `data.returned`），支持 `fact`/`value`。
- `claims`：**结构化 Claim**——工具 + 字段路径（相对 `data`）+ 期望值 + 容差 + 证据前缀；
  工具结果、值与证据缺一不可；证据必须来自**声明工具自身**的 `evidenceRefs`，并可选经
  `EvidenceVerifier` 解析到真实数据库记录（见 `agent/evidence/ClaimValidator`）。
- `evidencePrefixes` / `minEvidence`：证据引用前缀与最少条数。
- `answerAny` / `answerNotContain` / `answerNumbers` / `answerContainsFacts`：最终回答校验。
- `evidencePrefixes` / `minEvidence`：证据引用前缀与最少条数。
- `permission`：权限探针（`tool` + `args` + `expectCode`），单独统计。

## 3.1 新增事实与窗口

- `dietWeekRecordedDays=7`：最近 7 天有饮食记录的天数（"一周饮食"）。
- `dietLastMonthRecordedDays`：上一自然月内、落在种子 14 天窗口里的记录天数；随执行日期变化，V2-13/V2-35/H-16 使用。
- `trainingCount=12`：全部训练次数（"最近 180 天/所有训练"）。
- 事件查询（"上次训练"）由 `QueryArgs` 用授权最早日期 + `limit=1`，不再用固定 7 天。
- 日期事实都相对执行日生成；不要手写死日期。

## 3.1 结果字段（报告 JSON）

- `usageAvailableTasks` / `usageUnknownTasks` / `usageTotals{input,output,cached,total}`：模型上报的用量；离线为 0。
- `budgetUnverifiable`：付费运行时未上报 usage 且未显式 `--allow-unknown-usage` 时为 true，runner 会 fail-closed 停止；只有明确接受"费用不可核验"时才加该参数。
- `recoverableToolErrors` / `finalToolErrors`：工具失败后模型修正并完成任务 / 仍失败的任务数。
- `claims` 校验结果在每行 `claimDetails`，失败码 `claim_invalid:<id>:<status>`。

## 新增任务的规则

1. 先来自真实使用或明确场景，不为了“通过”改关键词；
2. 任务必须能被确定性数据回答，或明确标注为“数据不足”场景；
3. 优先写 `claims`，把“回答里说了什么”绑定到工具字段与证据；
4. 新任务先在 Offline 跑，失败先判断是实现缺口还是任务期望错误；
5. 保留集冻结后不做关键词调优，失败案例进入下一版。
