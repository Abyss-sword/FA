package service;

import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AiAnalysisServiceTest {

    @Test
    void configuredOnlyWhenEnabledAndEndpointAndModelPresent() {
        assertFalse(AiAnalysisService.isConfigured(false, "https://api.example.com/v1/chat/completions", "model"));
        assertFalse(AiAnalysisService.isConfigured(true, "", "model"));
        assertFalse(AiAnalysisService.isConfigured(true, "https://api.example.com", ""));
        assertTrue(AiAnalysisService.isConfigured(true, "https://api.example.com/v1/chat/completions", "gpt-4o-mini"));
    }

    @Test
    void buildsOpenAiCompatibleRequestBodyWithEscaping() {
        String body = AiAnalysisService.buildRequestBody("gpt-4o-mini",
                "system \"quoted\"", "line1\nline2\tend");
        assertTrue(body.contains("\"model\":\"gpt-4o-mini\""), "应包含模型名");
        assertTrue(body.contains("system \\\"quoted\\\""), "引号应转义");
        assertTrue(body.contains("line1\\nline2\\tend"), "换行/制表符应转义");
        assertTrue(body.contains("\"role\":\"user\""), "应包含用户消息");
    }

    @Test
    void extractsContentFromChatCompletionResponse() {
        String json = "{\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\","
                + "\"content\":\"Hello\\nWorld \\\"x\\\" \\u4f60\\u597d\"}}]}";
        assertEquals("Hello\nWorld \"x\" 你好", AiAnalysisService.extractContent(json));
    }

    @Test
    void extractsVeryLongContentWithoutStackOverflow() {
        String content = "A".repeat(200_000);
        String json = "{\"choices\":[{\"message\":{\"content\":\"" + content + "\"}}]}";
        assertEquals(content, AiAnalysisService.extractContent(json));
    }

    @Test
    void promptContainsWeeklySummaryAndRecentSessions() {
        TrainingPlan plan = new TrainingPlan("AI测试计划");
        Exercise squat = new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED);
        TrainingSession session = new TrainingSession(LocalDate.now().minusDays(1));
        session.addRecord(new TrainingRecord(squat, List.of(new TrainingSet(100, 5)), 8, 90));
        plan.addSession(session);

        String prompt = new AiAnalysisService().buildPrompt(plan);

        assertTrue(prompt.contains("深蹲"), "应包含动作数据");
        assertTrue(prompt.contains("100kg×5"), "应包含组数据");
        assertTrue(prompt.contains("本周小结") || prompt.contains("Weekly summary"), "应包含周小结");
        assertTrue(prompt.contains("=== 最近训练 ===") || prompt.contains("=== Recent sessions ==="),
                "应包含最近训练段");
    }
}
