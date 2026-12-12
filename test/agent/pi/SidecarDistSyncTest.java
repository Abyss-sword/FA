package agent.pi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import util.SimpleJson;

/**
 * 防止 agent-sidecar 源码与构建产物脱节（例如 12-02 的 analysis_query metric enum 修复
 * 只进了 src 未进 dist）。构建时 npm run build 生成 build-info.json，本测试在 Java 侧
 * 重新计算源码哈希，因此无 Node 的 CI 也能拦截。
 */
class SidecarDistSyncTest {

    private static final Path MODULE = Path.of("agent-sidecar").toAbsolutePath();
    private static final Path INFO = MODULE.resolve("dist").resolve("build-info.json");

    @Test
    @DisplayName("sidecar dist/build-info.json 中的源码哈希与当前 src 一致")
    void distMatchesSourceHashes() throws Exception {
        assertTrue(Files.isRegularFile(INFO),
                "缺少 agent-sidecar/dist/build-info.json，请在 agent-sidecar/ 执行 npm run build");
        Map<String, Object> info = SimpleJson.asObject(SimpleJson.parse(
                Files.readString(INFO, StandardCharsets.UTF_8)));
        Map<String, Object> sources = SimpleJson.asObject(info.get("sources"));
        assertFalse(sources.isEmpty(), "build-info.json 应记录至少一个源码文件");

        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        StringBuilder failures = new StringBuilder();
        for (Map.Entry<String, Object> entry : sources.entrySet()) {
            String relative = entry.getKey();
            String expected = String.valueOf(entry.getValue());
            Path source = MODULE.resolve(relative);
            if (!Files.isRegularFile(source)) {
                failures.append("\n- 清单文件不存在: ").append(relative);
                continue;
            }
            byte[] hash = digest.digest(Files.readAllBytes(source));
            String actual = HexFormat.of().formatHex(hash);
            if (!expected.equalsIgnoreCase(actual)) {
                failures.append("\n- 源码已变更，需重新构建: ").append(relative);
            }
        }
        assertEquals("", failures.toString(),
                "sidecar 源码与 dist 不一致，请执行 cd agent-sidecar && npm run build：" + failures);
    }

    @Test
    @DisplayName("关键协议修复已进入构建产物：analysis_query metric 枚举")
    void metricEnumPresentInBuiltTools() throws Exception {
        Path tools = MODULE.resolve("dist").resolve("tools.js");
        assertTrue(Files.isRegularFile(tools), "缺少 agent-sidecar/dist/tools.js");
        String text = Files.readString(tools, StandardCharsets.UTF_8);
        assertTrue(text.contains("E1RM") && text.contains("REPS_AT_LOAD") && text.contains("WORK_SETS"),
                "dist/tools.js 缺失 metric 枚举，说明 12-02 修复未编译进产物");
    }
}
