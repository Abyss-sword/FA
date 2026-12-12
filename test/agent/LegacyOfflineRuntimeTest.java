package agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import model.TrainingPlan;
import model.TrainingSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import service.AiAnalysisService;

/**
 * 离线规则运行时：无 Key/无网络可用、事件顺序、取消与确定性文本。
 */
class LegacyOfflineRuntimeTest {

    @TempDir
    Path tempDir;

    private AgentGateway gateway;

    @BeforeEach
    void setUp() throws Exception {
        AgentTestSupport.prepare(tempDir.resolve("data"));
    }

    @AfterEach
    void tearDown() {
        if (gateway != null) {
            gateway.close();
            gateway = null;
        }
        AgentTestSupport.cleanup();
    }

    @Test
    @DisplayName("无 Key/无配置时 available=true，事件 START→…→DONE 且文本非空")
    void offlineRuntimeWorksWithoutKey() {
        assertFalse(AiAnalysisService.isConfigured(), "隔离数据目录中不应配置 AI 接口");
        TrainingPlan plan = AgentTestSupport.createPlan("离线计划", "卧推", "深蹲");
        AgentTestSupport.saveSession(plan, LocalDate.now().minusDays(2), "卧推", 60.0, 8, 3);

        ToolRegistry registry = new ToolRegistry();
        LegacyOfflineRuntime runtime = new LegacyOfflineRuntime(registry);
        assertTrue(runtime.available());

        List<AgentEvent> events = new ArrayList<>();
        runtime.start(AgentRequest.of(null, "卧推最近有进步吗").withSessionId("s-offline")
                .withPlanName("离线计划"), events::add);

        assertFalse(events.isEmpty());
        assertEquals(AgentEvent.Type.START, events.get(0).type());
        assertEquals(AgentEvent.Type.DONE, events.get(events.size() - 1).type());
        assertTrue(events.stream().anyMatch(event -> event.type() == AgentEvent.Type.DELTA),
                "应至少有一个 DELTA 事件");
        assertTrue(events.stream().anyMatch(event -> event.type() == AgentEvent.Type.TOOL_CALL),
                "应发出工具调用事件");
        assertTrue(events.stream().anyMatch(event -> event.type() == AgentEvent.Type.TOOL_RESULT),
                "应发出工具结果事件");
        assertFalse(events.stream().anyMatch(event -> event.type() == AgentEvent.Type.ERROR),
                "不应出现 ERROR 事件");
        for (AgentEvent event : events) {
            assertEquals("s-offline", event.sessionId(), "事件必须带会话 id");
        }
        String text = joined(events);
        assertTrue(text.contains("离线教练"), "应明确是离线规则模式");
        assertTrue(text.contains("本周训练小结"), "应包含规则周小结");
        assertTrue(text.contains("分析查询"), "用户问题提到卧推时应调用分析工具");
        assertTrue(text.contains("数据充分度"), "应标注数据充分度");
    }

    @Test
    @DisplayName("M6 工具路由：饮食意图必须调用 diet_summary，而不是固定四连")
    void routesDietIntentToDietSummary() {
        TrainingPlan plan = AgentTestSupport.createPlan("路由计划", "卧推");
        AgentTestSupport.saveSession(plan, LocalDate.now().minusDays(1), "卧推", 60.0, 8, 3);
        new storage.DietStorage().addEntry(model.DietEntry.newEntry(LocalDate.now(),
                "Breakfast", "Oats", 300, 15, 50, 5));
        LegacyOfflineRuntime runtime = new LegacyOfflineRuntime(new ToolRegistry());
        List<AgentEvent> events = new ArrayList<>();
        runtime.start(AgentRequest.of(null, "最近 14 天饮食记录有多少天？")
                .withSessionId("s-route-diet").withPlanName("路由计划"), events::add);
        assertTrue(events.stream().filter(event -> event.type() == AgentEvent.Type.TOOL_CALL)
                .anyMatch(event -> AgentPolicy.TOOL_DIET_SUMMARY.equals(event.toolName())),
                "饮食意图应路由 diet_summary");
        assertTrue(events.stream().anyMatch(event -> event.type() == AgentEvent.Type.DONE));
    }
    @Test
    @DisplayName("M6 提案：必须由目标动作驱动；连接进阶引擎、给证据、等待确认")
    void proposalRequiresTargetAndAwaitsConfirmation() {
        TrainingPlan plan = AgentTestSupport.createPlan("提案计划", "卧推");
        AgentTestSupport.saveSession(plan, LocalDate.now().minusDays(2), "卧推", 60.0, 8, 3);
        TrainingPlan loadedPlan = new storage.DatabaseTrainingPlanStorage().loadPlanDefinition("提案计划");
        new storage.TrainingSessionStorage().loadAllSessions(loadedPlan);
        for (TrainingSession loadedSession : loadedPlan.getSessions()) {
            for (var record : loadedSession.getRecords()) {
                for (var set : record.getSets()) { set.setRir(2.0); set.setRpe(8.0); }
            }
            new storage.TrainingSessionStorage().saveSession(loadedPlan, loadedSession);
        }
        String workoutId = storage.Database.inTransaction(connection -> service.PlannedWorkoutStore.insertScheduled(
                connection, new service.PlannedWorkoutStore.NewScheduledWorkout("提案计划",
                        LocalDate.now().plusDays(1), "Push", "chest", "plan-v1", "",
                        List.of(new service.PlannedWorkoutStore.PlannedExercise("卧推", 3, 8, 9, 60)),
                        "PLANNED")), "seed proposal");
        LegacyOfflineRuntime runtime = new LegacyOfflineRuntime(new ToolRegistry());
        List<AgentEvent> events = new ArrayList<>();
        runtime.start(AgentRequest.of(null, "给我卧推的待确认重量调整提案")
                .withSessionId("s-proposal").withPlanName("提案计划"), events::add);
        assertTrue(events.stream().filter(e -> e.type() == AgentEvent.Type.TOOL_CALL)
                .anyMatch(e -> AgentPolicy.TOOL_PROPOSE_SCHEDULE_WEIGHT.equals(e.toolName())),
                "有目标动作时应生成待确认提案");
        String answer = events.stream().filter(e -> e.type() == AgentEvent.Type.DELTA
                && e.text() != null).map(AgentEvent::text).reduce("", String::concat);
        assertTrue(answer.contains("等待用户确认") || answer.contains("待确认"), answer);
        Integer changedRevisions = storage.Database.inTransaction(connection -> {
            try (var ps = connection.prepareStatement(
                    "SELECT COUNT(*) FROM planned_workout WHERE uuid = ? AND revision > 1")) {
                ps.setString(1, workoutId);
                try (var rs = ps.executeQuery()) { return rs.next() ? rs.getInt(1) : 0; }
            }
        }, "check proposal not applied");
        assertEquals(0, changedRevisions.intValue());

        List<AgentEvent> noTarget = new ArrayList<>();
        runtime.start(AgentRequest.of(null, "给我一个重量调整提案")
                .withSessionId("s-proposal-no-target").withPlanName("提案计划"), noTarget::add);
        assertFalse(noTarget.stream().filter(e -> e.type() == AgentEvent.Type.TOOL_CALL)
                .anyMatch(e -> AgentPolicy.TOOL_PROPOSE_SCHEDULE_WEIGHT.equals(e.toolName())),
                "未指定动作时不得默认选择首个动作");
    }
    @Test
    @DisplayName("P0 回归：提案工具失败时不得声称已创建（状态以工具结果为准）")
    void failedProposalIsNotReportedAsCreated() {
        TrainingPlan plan = AgentTestSupport.createPlan("失败提案计划", "卧推");
        AgentTestSupport.saveSession(plan, LocalDate.now().minusDays(2), "卧推", 60.0, 8, 3);
        TrainingPlan loadedPlan = new storage.DatabaseTrainingPlanStorage().loadPlanDefinition("失败提案计划");
        new storage.TrainingSessionStorage().loadAllSessions(loadedPlan);
        for (TrainingSession loadedSession : loadedPlan.getSessions()) {
            for (var record : loadedSession.getRecords()) {
                for (var set : record.getSets()) { set.setRir(2.0); set.setRpe(8.0); }
            }
            new storage.TrainingSessionStorage().saveSession(loadedPlan, loadedSession);
        }
        try {
            storage.Database.inTransaction(connection -> service.PlannedWorkoutStore.insertScheduled(
                    connection, new service.PlannedWorkoutStore.NewScheduledWorkout("失败提案计划",
                            LocalDate.now().plusDays(1), "Push", "chest", "plan-v1", "",
                            List.of(new service.PlannedWorkoutStore.PlannedExercise("卧推", 3, 8, 9, 60)),
                            "PLANNED")), "seed failed proposal");
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
        ToolRegistry registry = new ToolRegistry();
        LegacyOfflineRuntime runtime = new LegacyOfflineRuntime(registry);
        runtime.bindToolExecutor((sessionId, toolName, argsJson) ->
                AgentPolicy.TOOL_PROPOSE_SCHEDULE_WEIGHT.equals(toolName)
                        ? ToolResult.error(toolName, "STORAGE", "日程已被修改")
                        : registry.invoke(sessionId, toolName, argsJson));
        List<AgentEvent> events = new ArrayList<>();
        runtime.start(AgentRequest.of(null, "给我卧推的待确认重量调整提案")
                .withSessionId("s-proposal-fail").withPlanName("失败提案计划"), events::add);
        assertTrue(events.stream().filter(e -> e.type() == AgentEvent.Type.TOOL_CALL)
                        .anyMatch(e -> AgentPolicy.TOOL_PROPOSE_SCHEDULE_WEIGHT.equals(e.toolName())),
                "应实际调用提案工具");
        String answer = joined(events);
        assertFalse(answer.contains("已创建，等待用户确认"),
                "工具失败时不得声称提案已创建：" + answer);
        assertTrue(answer.contains("创建失败") || answer.contains("未创建提案"),
                "应如实说明未创建：" + answer);
        assertEquals(0L, AgentTestSupport.count("SELECT COUNT(*) FROM action_proposal"));
    }

    @Test
    @DisplayName("取消后不再发事件、不会出现迟到 DONE")
    void cancelStopsFurtherEvents() {
        TrainingPlan plan = AgentTestSupport.createPlan("取消计划", "卧推");
        AgentTestSupport.saveSession(plan, LocalDate.now().minusDays(1), "卧推", 60.0, 8, 2);
        LegacyOfflineRuntime runtime = new LegacyOfflineRuntime(new ToolRegistry());

        // 提前取消：不应发出任何事件
        runtime.cancel("s-pre");
        List<AgentEvent> pre = new ArrayList<>();
        runtime.start(AgentRequest.of(null, "本周总结").withSessionId("s-pre")
                .withPlanName("取消计划"), pre::add);
        assertTrue(pre.isEmpty(), "提前取消后不应发出事件");

        // 运行中取消：第一个 DELTA 后取消，不应再有 DONE / 迟到事件
        List<AgentEvent> mid = new ArrayList<>();
        int[] deltas = {0};
        runtime.start(AgentRequest.of(null, "本周总结").withSessionId("s-mid")
                .withPlanName("取消计划"), event -> {
                    mid.add(event);
                    if (event.type() == AgentEvent.Type.DELTA) {
                        deltas[0]++;
                        if (deltas[0] == 1) {
                            runtime.cancel("s-mid");
                        }
                    }
                });
        assertNotEquals(AgentEvent.Type.DONE, mid.get(mid.size() - 1).type(),
                "取消后不应出现 DONE");
        assertFalse(mid.stream().anyMatch(event -> event.type() == AgentEvent.Type.DONE));
        assertEquals(1, deltas[0], "取消后不应继续发出 DELTA");
    }

    @Test
    @DisplayName("没有计划也不伪造数据：明确提示先创建计划并正常结束")
    void noPlanStillFinishesHonestly() {
        LegacyOfflineRuntime runtime = new LegacyOfflineRuntime(new ToolRegistry());
        List<AgentEvent> events = new ArrayList<>();
        runtime.start(AgentRequest.of(null, "今天练什么").withSessionId("s-empty"), events::add);

        assertEquals(AgentEvent.Type.START, events.get(0).type());
        assertEquals(AgentEvent.Type.DONE, events.get(events.size() - 1).type());
        String text = joined(events);
        assertTrue(text.contains("还没有可用的训练计划"), "无计划时应明确说明：" + text);
        assertTrue(text.contains("数据充分度") || text.contains("缺少"),
                "应体现数据不足而不是编造结果");
    }

    @Test
    @DisplayName("同一输入生成确定性文本（便于审计与回归）")
    void textIsDeterministic() {
        TrainingPlan plan = AgentTestSupport.createPlan("确定性计划", "卧推");
        AgentTestSupport.saveSession(plan, LocalDate.now().minusDays(2), "卧推", 62.5, 8, 3);
        LegacyOfflineRuntime runtime = new LegacyOfflineRuntime(new ToolRegistry());
        List<AgentEvent> first = new ArrayList<>();
        List<AgentEvent> second = new ArrayList<>();
        runtime.start(AgentRequest.of(null, "本周总结").withSessionId("s-d1")
                .withPlanName("确定性计划"), first::add);
        runtime.start(AgentRequest.of(null, "本周总结").withSessionId("s-d2")
                .withPlanName("确定性计划"), second::add);
        assertEquals(joined(first), joined(second), "同一数据/问题应生成相同文本");
    }

    private static String joined(List<AgentEvent> events) {
        StringBuilder sb = new StringBuilder();
        for (AgentEvent event : events) {
            if (event.type() == AgentEvent.Type.DELTA && event.text() != null) {
                sb.append(event.text());
            }
        }
        return sb.toString();
    }
}
