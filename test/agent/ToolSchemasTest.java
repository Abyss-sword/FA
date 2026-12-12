package agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import util.SimpleJson;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 工具 schema 必须是合法 JSON，且与注册工具一一对应。 */
class ToolSchemasTest {

    @Test
    @DisplayName("普通查询只发送相关工具 schema，减少输入 token")
    void simpleQueryUsesSmallerToolSet() {
        var q = agent.understanding.QueryUnderstanding.analyze("今天状态怎么样", null,
                java.time.LocalDate.now());
        String all = ToolSchemas.toolsJson();
        String simple = ToolSchemas.toolsJsonFor(q);
        assertTrue(simple.length() < all.length() * 0.85,
                "普通查询 schema 应至少减少 15%：all=" + all.length() + " simple=" + simple.length());
        assertFalse(simple.contains("\"name\":\"run_skill\""));
    }

    @Test
    @DisplayName("13 个工具 schema 可解析、无重复、参数对象完整")
    void schemasAreValidAndCoverRegistry() {
        List<Object> tools = SimpleJson.asArray(SimpleJson.parse(ToolSchemas.toolsJson()));
        assertEquals(ToolRegistry.SPECS.size(), tools.size());
        Set<String> names = new HashSet<>();
        for (Object raw : tools) {
            Map<String, Object> tool = SimpleJson.asObject(raw);
            assertEquals("function", SimpleJson.string(tool, "type"));
            Map<String, Object> function = SimpleJson.asObject(tool.get("function"));
            String name = SimpleJson.string(function, "name");
            assertTrue(names.add(name), "重复工具：" + name);
            assertFalse(SimpleJson.string(function, "description").isBlank());
            Map<String, Object> parameters = SimpleJson.asObject(function.get("parameters"));
            assertEquals("object", SimpleJson.string(parameters, "type"));
            assertTrue(parameters.get("properties") instanceof Map);
        }
        for (ToolRegistry.ToolSpec spec : ToolRegistry.SPECS) {
            assertTrue(names.contains(spec.name()), "schema 缺工具：" + spec.name());
        }
    }
}
