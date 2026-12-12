package agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import model.DietEntry;
import model.TrainingPlan;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.DietStorage;
import service.AiAnalysisService;
import util.AppPreferences;

/**
 * 受限上下文（NFR-03/NFR-04）：不含 API Key、照片路径/内容、完整健康数据全文。
 */
class ContextBuilderTest {

    @TempDir
    Path tempDir;

    private String planName;

    @BeforeEach
    void setUp() throws Exception {
        AgentTestSupport.prepare(tempDir.resolve("data"));
        planName = "上下文计划";
        TrainingPlan plan = AgentTestSupport.createPlan(planName, "卧推");
        AgentTestSupport.saveSession(plan, LocalDate.now().minusDays(2), "卧推", 60.0, 8, 3);
        new DietStorage().addEntry(DietEntry.newEntry(LocalDate.now(), "BREAKFAST", "燕麦",
                300, 10, 50, 5, DietEntry.BASIS_TOTAL, null, DietEntry.COMPLETE,
                DietEntry.PROVENANCE_MANUAL));
        AgentTestSupport.seedProgressPhoto("photos/vault/secret-photo.fapv");
        // 即使偏好里存在 Key，上下文构建也绝不能读取/外发
        AppPreferences.setString(AiAnalysisService.KEY_API_KEY, "sk-test-secret-should-not-leak");
        new MemoryService().remember(null, MemoryService.Category.PREFERENCE,
                "preferred_equipment", "杠铃", "用户设置", MemoryService.Confidence.USER_CONFIRMED);
    }

    @AfterEach
    void tearDown() {
        AgentTestSupport.cleanup();
    }

    @Test
    @DisplayName("默认范围：包含只读摘要与记忆引用，但不含 Key/照片路径/完整健康数据")
    void contextContainsSummariesButNoSecretsOrPhotos() {
        ToolRegistry registry = new ToolRegistry();
        ContextBuilder builder = new ContextBuilder(registry, new MemoryService(), 5_000);
        ContextBuilder.BuiltContext context = builder.build(AgentRequest.of(null,
                "本周训练怎么样").withPlanName(planName));

        String text = context.text();
        assertTrue(text.contains("FitnessAnalyzer"), "应包含系统角色");
        assertTrue(text.contains("本周训练怎么样"), "应包含用户问题");
        assertTrue(context.sections().contains("今日摘要"));
        assertTrue(context.sections().contains("本周回顾"));
        assertTrue(context.sections().contains("营养目标"));
        assertTrue(context.sections().contains("长期记忆"));
        assertFalse(context.evidenceRefs().isEmpty(), "应带引用 id");

        assertFalse(text.contains("sk-test-secret-should-not-leak"), "上下文不得包含 API Key");
        assertFalse(text.contains("vault"), "上下文不得包含照片路径");
        assertFalse(text.contains(".fapv"), "上下文不得包含照片路径");
        assertFalse(text.contains("encrypted_path"), "上下文不得包含照片数据库字段");
        assertFalse(text.contains("secret-photo"), "上下文不得包含照片文件名");
        assertFalse(context.truncated(), "小数据不应触发截断");
    }

    @Test
    @DisplayName("外发范围可配置：none 时只发系统角色与用户问题")
    void scopeNoneSendsOnlySystemRoleAndQuestion() {
        ToolRegistry registry = new ToolRegistry();
        ContextBuilder builder = new ContextBuilder(registry, new MemoryService(), 4_000);
        ContextBuilder.BuiltContext context = builder.build(new AgentRequest(null,
                "只回答这个问题", AgentRequest.ContextScope.none(), 8, 60_000L, 6_000, null,
                planName));
        assertTrue(context.sections().isEmpty(), "不应装入任何数据段落");
        assertTrue(context.evidenceRefs().isEmpty());
        assertFalse(context.text().contains("今日摘要"));
        assertFalse(context.text().contains("本周回顾"));
        assertTrue(context.text().contains("只回答这个问题"));
    }

    @Test
    @DisplayName("长度上限：超限显式截断并标注")
    void contextIsTruncatedAtLimit() {
        ToolRegistry registry = new ToolRegistry();
        ContextBuilder builder = new ContextBuilder(registry, new MemoryService(), 600);
        ContextBuilder.BuiltContext context = builder.build(AgentRequest.of(null,
                "本周训练怎么样").withPlanName(planName));
        assertTrue(context.truncated(), "应触发截断");
        assertTrue(context.text().length() <= 600, "截断后不得超过上限");
        assertTrue(context.text().contains("上下文已截断"));
    }
}
