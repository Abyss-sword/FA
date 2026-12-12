package util;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 中英文案一致性：键集合相同、同一文件内不重复、MessageFormat 占位符一致。
 *
 * <p>这三条以前靠人工检查，出过「中文加了键、英文忘了加」和「同名键写两遍、后者静默覆盖」的问题。</p>
 */
class MessagesParityTest {

    private static final Path ZH = Path.of("src", "messages_zh_CN.properties");
    private static final Path EN = Path.of("src", "messages_en_US.properties");
    private static final Pattern ENTRY = Pattern.compile("^\\s*([^=:\\s]+)\\s*[=:]\\s*(.*)$");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{(\\d+)\\}");

    @Test
    void localesUseTheSameKeys() throws IOException {
        Map<String, String> zh = load(ZH);
        Map<String, String> en = load(EN);

        Set<String> onlyZh = new TreeSet<>(zh.keySet());
        onlyZh.removeAll(en.keySet());
        Set<String> onlyEn = new TreeSet<>(en.keySet());
        onlyEn.removeAll(zh.keySet());

        assertEquals(Set.of(), onlyZh, "中文有、英文缺的键：" + onlyZh);
        assertEquals(Set.of(), onlyEn, "英文有、中文缺的键：" + onlyEn);
        assertTrue(zh.size() > 1000, "消息键数量异常：" + zh.size());
    }

    @Test
    void noDuplicateKeys() throws IOException {
        assertEquals(List.of(), duplicates(ZH), "中文文案有重复键（后者会静默覆盖前者）");
        assertEquals(List.of(), duplicates(EN), "英文文案有重复键（后者会静默覆盖前者）");
    }

    @Test
    void placeholdersMatch() throws IOException {
        Map<String, String> zh = load(ZH);
        Map<String, String> en = load(EN);
        List<String> problems = new ArrayList<>();
        for (Map.Entry<String, String> entry : zh.entrySet()) {
            String other = en.get(entry.getKey());
            if (other == null) {
                continue;
            }
            if (!placeholders(entry.getValue()).equals(placeholders(other))) {
                problems.add(entry.getKey());
            }
        }
        assertEquals(List.of(), problems, "中英占位符不一致的键：" + problems);
    }

    private static Map<String, String> load(Path path) throws IOException {
        Map<String, String> map = new LinkedHashMap<>();
        for (String raw : Files.readAllLines(path, StandardCharsets.UTF_8)) {
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) {
                continue;
            }
            Matcher matcher = ENTRY.matcher(raw);
            if (matcher.matches()) {
                map.put(matcher.group(1), matcher.group(2));
            }
        }
        return map;
    }

    private static List<String> duplicates(Path path) throws IOException {
        List<String> seen = new ArrayList<>();
        List<String> dupes = new ArrayList<>();
        for (String raw : Files.readAllLines(path, StandardCharsets.UTF_8)) {
            Matcher matcher = ENTRY.matcher(raw);
            if (!matcher.matches()) {
                continue;
            }
            String key = matcher.group(1);
            if (seen.contains(key)) {
                dupes.add(key);
            } else {
                seen.add(key);
            }
        }
        return dupes;
    }

    private static String placeholders(String value) {
        Set<String> found = new TreeSet<>();
        Matcher matcher = PLACEHOLDER.matcher(value);
        while (matcher.find()) {
            found.add(matcher.group(1));
        }
        return String.join(",", found);
    }
}
