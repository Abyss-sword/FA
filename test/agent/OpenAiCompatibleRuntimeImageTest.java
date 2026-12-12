package agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import service.AiAnalysisService;
import service.AiChatStore;
import util.AppPreferences;

/** 在线运行时：用户附加图片经 ImageChatClient 传给视觉模型；AgentRequest 不泄露名外内容。 */
class OpenAiCompatibleRuntimeImageTest {

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws Exception {
        AgentTestSupport.prepare(tempDir.resolve("data"));
        AppPreferences.setBoolean(AiAnalysisService.KEY_ENABLED, true);
        AppPreferences.setString(AiAnalysisService.KEY_ENDPOINT, "http://127.0.0.1:1/v1/chat");
        AppPreferences.setString(AiAnalysisService.KEY_MODEL, "test-model");
    }

    @AfterEach
    void tearDown() {
        AppPreferences.remove(AiAnalysisService.KEY_ENABLED);
        AppPreferences.remove(AiAnalysisService.KEY_ENDPOINT);
        AppPreferences.remove(AiAnalysisService.KEY_MODEL);
        AgentTestSupport.cleanup();
    }

    @Test
    @DisplayName("图片附件传给在线视觉调用，且未附加图片时传 null")
    void passesImageToOnlineClient() throws Exception {
        Path image = tempDir.resolve("meal.jpg");
        Files.write(image, new byte[] {1, 2, 3, 4});
        AtomicReference<File> imageRef = new AtomicReference<>();
        OpenAiCompatibleRuntime.ImageChatClient client = new OpenAiCompatibleRuntime.ImageChatClient() {
            @Override
            public String chatPrepared(List<AiChatStore.Message> history, String context) {
                return "ok";
            }

            @Override
            public String chatPrepared(List<AiChatStore.Message> history, String context, File file) {
                imageRef.set(file);
                return "估算完成";
            }
        };
        ToolRegistry registry = new ToolRegistry();
        OpenAiCompatibleRuntime runtime = new OpenAiCompatibleRuntime(registry,
                new ContextBuilder(registry), client);
        List<AgentEvent> events = new ArrayList<>();
        runtime.start(AgentRequest.of(null, "估算这餐").withSessionId("img-1")
                .withPrebuiltContext("估算上下文").withImage(image), events::add);
        assertEquals(image.toFile(), imageRef.get());
        assertTrue(events.stream().anyMatch(e -> e.type() == AgentEvent.Type.DONE));
        imageRef.set(null);
        runtime.start(AgentRequest.of(null, "文字").withSessionId("img-2")
                .withPrebuiltContext("文字上下文"), events::add);
        assertNull(imageRef.get());
    }
}
