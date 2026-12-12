# 3.1 证据目录

日期：2026-12-02。所有文件都是本机运行产物；合成数据，不代表真实用户。

## 文件

| 文件 | 内容 | 结果 |
| --- | --- | --- |
| `agent-benchmark-v2.2-final-offline.json` | tasks-v2（44+6）离线 | 44/44，权限 6/6 |
| `agent-benchmark-v2.2-final-holdout-v1-offline.json` | holdout-v1（17+3）离线 | 17/17，权限 3/3 |
| `agent-benchmark-v2.2-final-holdout-v2-offline.json` | holdout-v2（20+3）离线 | 20/20，权限 3/3 |
| `online-not-run.json` | 旧授权闸门记录 | 已由本轮明确授权替代；保留为历史 |
| `pi-not-run.json` | 旧授权闸门记录 | 已由本轮明确授权替代；保留为历史 |
| `full-test-summary.txt` | 全量 `mvn test` 汇总 | 见文件 |
| `online-v2-paid-final-20261202.json` | Online 付费 V2（44） | 38/44，证据 100% |
| `online-holdout-v1-paid-20261202.json` / `online-holdout-v2-paid-20261202.json` | Online 付费保留集 | 13/17、15/20 |
| `pi-v2-paid-20261202.json` | Pi 付费 V2（44） | 33/44，证据 100% |
| `pi-holdout-v1-paid-20261202.json` / `pi-holdout-v2-paid-20261202.json` | Pi 付费保留集 | 11/17、13/20 |
| `online-toolfix-subset-20261202.json` | Online 修复后定向（V2-19/39/43） | V2-19/39 通过，V2-43 当时未通过 |
| `online-proposal-fix-20261202.json` | V2-43 提案协议定向 | 通过 |
| `pi-analysis-fix-subset-20261202.json` | Pi analysis_query 修复定向（V2-03/08/34） | V2-03/08 通过，V2-34 任务表述歧义 |

离线报告包含：`successRate`、`toolSelectionValidityRate`、`evidenceValidityRate`、`permissionProbe`、逐任务 `claimDetails`、`usageAvailableTasks`/`usageUnknownTasks`/`usageTotals`、`recoverableToolErrors`/`finalToolErrors`。

## 复跑

见 `agent-eval/README.md` 与 `docs/3.1_评测报告.md`。付费运行时必须设置 `AGENT_BENCHMARK_PAID_CALLS_ALLOWED=1` 且取得用户当轮明确授权；不要复用旧授权。

## 发布验收证据

安装/便携的真实执行证据在 `docs/evidence/release/`，不在本目录。
