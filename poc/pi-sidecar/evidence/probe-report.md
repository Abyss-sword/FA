# Pi Sidecar Probe - PASS/FAIL matrix

Generated: 2026-11-29T13:15:52.939737500Z

## Environment

- os: Windows 11 10.0
- javaVersion: 22.0.2
- nodePath: C:\Program Files\nodejs\node.exe
- nodeVersion: v24.4.1
- root: D:\Programs\FitnessAnalyzer\poc\pi-sidecar
- protocolVersion: 1

## Tests

| ID | Status | Duration (ms) | Name | Detail |
|---|---|---|---|---|
| T01 | PASS | 1481.304 | handshake/ready capabilities |  |
| T02 | PASS | 1898.756 | hello with v=2 rejected fatally |  |
| T03 | PASS | 1533.311 | hello with unsupported protocolVersion rejected |  |
| T04 | PASS | 1473.696 | ping before hello rejected with NOT_READY |  |
| T05 | PASS | 1840.325 | simple run streaming + seq monotonic |  |
| T06 | PASS | 1501.036 | tool loop echo + query_training_history |  |
| T07 | PASS | 1519.362 | tool call determinism across runs |  |
| T08 | PASS | 1506.181 | unknown tools bash/read/execute_sql rejected |  |
| T09 | PASS | 1524.518 | malicious/extra/cross-field args rejected |  |
| T10 | PASS | 1484.322 | invalid JSON + unknown type rejected, connection alive |  |
| T11 | PASS | 1516.549 | per-message version mismatch rejected |  |
| T12 | PASS | 1633.239 | oversized message rejected, connection alive |  |
| T13 | PASS | 2113.293 | duplicate runId / busy run rejected |  |
| T14 | PASS | 2904.802 | cancel mid-stream -> run.cancelled only |  |
| T15 | PASS | 3891.273 | cancel before delayed tool -> no late tool.call |  |
| T16 | PASS | 2381.714 | cancel during tool wait -> late tool.result rejected |  |
| T17 | PASS | 2077.982 | run deadline -> run.error TIMEOUT |  |
| T18 | PASS | 2866.646 | tool.result timeout + late result rejected |  |
| T19 | PASS | 1617.146 | duplicate tool.result rejected |  |
| T20 | PASS | 1624.738 | unknown callId rejected |  |
| T21 | PASS | 1519.771 | tool call budget -> run.error TOOL_CALL_LIMIT |  |
| T22 | PASS | 1517.689 | run budget/script validation |  |
| T23 | PASS | 1773.453 | heartbeat events during run |  |
| T24 | PASS | 4049.734 | kill sidecar then restart and re-handshake |  |
| T25 | PASS | 1827.238 | graceful shutdown exit code 0 |  |
| T26 | PASS | 1644.713 | late tool.call after run terminal rejected by Java |  |
| T27 | PASS | 2322.945 | malicious tool args rejected by Java validator |  |
| T28 | PASS | 1798.783 | isolation: no ~/.pi, no user config dirs |  |
| T29 | PASS | 10867.641 | cold start (7x) P50/P95 |  |
| T30 | PASS | 1544.383 | local tool round trip (22x) P50/P95 |  |

Passed 30/30, failed 0.

## Metrics

~~~json
{"sidecarRssBytes":162140160,"sidecarHeapUsedBytes":69432072,"sidecarEnvKeys":["HOME","PI_SIDECAR_AGENT_DIR","PI_SIDECAR_HEARTBEAT_MS","PI_SIDECAR_WORKDIR","SystemDrive","SystemRoot","TEMP","TMP","USERPROFILE","windir"],"cancelMidStreamLatencyMs":0.938,"deadlineEnforcedMs":514.599,"killRestart":"PASS","shutdownMs":106.703,"javaRejectedLateToolCall":true,"javaRejectedUnsafeArgs":true,"sandboxHomeEntries":[],"agentHomeEntries":[],"realUserPiDirExists":true,"homeSandbox":"D:\\Programs\\FitnessAnalyzer\\poc\\pi-sidecar\\work\\home-sandbox","coldStartRun1Ms":1412.202,"coldStartRun2Ms":1403.54,"coldStartRun3Ms":1374.621,"coldStartRun4Ms":1575.743,"coldStartRun5Ms":1703.309,"coldStartRun6Ms":1383.322,"coldStartRun7Ms":1360.497,"coldStartSamplesMs":[1412.202,1403.5404,1374.6212,1575.7428,1703.3094,1383.3218,1360.497],"coldStartP50Ms":1403.54,"coldStartP95Ms":1703.309,"coldStartMinMs":1360.497,"coldStartMaxMs":1703.309,"toolRoundtripSamples":22,"toolRoundtripP50Ms":0.717,"toolRoundtripP95Ms":1.791,"toolRoundtripMinMs":0.211,"toolRoundtripMaxMs":5.765,"javaToolHandlerP50Ms":0.057,"javaToolHandlerP95Ms":0.105}
~~~
