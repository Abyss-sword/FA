package application.nutrition;

import application.JsonLite;
import model.DietEntry;
import util.SimpleJson;
import util.StoragePaths;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 整日饮食完整度确认：确认与当日实际食物记录哈希绑定；记录新增/修改/删除/恢复后旧确认自动失效。
 */
public final class DietDayCompletenessService {

    public static final String FILE_NAME = "day_completeness.json";

    private record Entry(LocalDate date, String dataHash, Instant confirmedAt) {
    }

    private final Path file;
    private final Map<LocalDate, Entry> entries = new LinkedHashMap<>();
    private boolean loaded;

    public DietDayCompletenessService() {
        this(StoragePaths.dataDir());
    }

    public DietDayCompletenessService(Path dataDir) {
        this.file = dataDir.toAbsolutePath().normalize().resolve("nutrition").resolve(FILE_NAME);
    }

    /** 用户确认某日饮食记录完整；dataHash 必须与当前记录一致。 */
    public synchronized void confirmComplete(LocalDate date, String dataHash) {
        if (date == null) throw new IllegalArgumentException("日期不能为空");
        if (dataHash == null || dataHash.isBlank()) {
            throw new IllegalArgumentException("确认必须绑定当日饮食数据哈希");
        }
        ensureLoaded();
        entries.put(date, new Entry(date, dataHash, Instant.now()));
        save();
    }

    public synchronized void clear(LocalDate date) {
        if (date == null) return;
        ensureLoaded();
        if (entries.remove(date) != null) save();
    }

    /** 仅当确认哈希与当前数据哈希一致时才算有效确认。 */
    public synchronized boolean isConfirmedComplete(LocalDate date, String currentDataHash) {
        ensureLoaded();
        if (date == null || currentDataHash == null || currentDataHash.isBlank()) return false;
        Entry entry = entries.get(date);
        return entry != null && entry.dataHash() != null && entry.dataHash().equals(currentDataHash);
    }

    /** 返回指定区间内确认仍与当前哈希一致的日期。 */
    public synchronized Set<LocalDate> confirmedDays(LocalDate from, LocalDate to,
                                                     Map<LocalDate, String> currentHashes) {
        ensureLoaded();
        Set<LocalDate> result = new LinkedHashSet<>();
        if (currentHashes == null || currentHashes.isEmpty()) return result;
        for (Map.Entry<LocalDate, Entry> item : entries.entrySet()) {
            LocalDate date = item.getKey();
            if ((from != null && date.isBefore(from)) || (to != null && date.isAfter(to))) continue;
            String current = currentHashes.get(date);
            if (current != null && current.equals(item.getValue().dataHash())) result.add(date);
        }
        return result;
    }

    /** 当日实际饮食记录的内容哈希；排序后计算，避免查询顺序影响。 */
    public static String dayContentHash(List<DietEntry> entries) {
        List<DietEntry> sorted = entries == null ? List.of() : new ArrayList<>(entries);
        sorted.sort(Comparator.comparingLong(DietEntry::id)
                .thenComparing(entry -> entry.name() == null ? "" : entry.name())
                .thenComparing(entry -> entry.meal() == null ? "" : entry.meal()));
        List<Object> rows = new ArrayList<>();
        for (DietEntry entry : sorted) {
            if (entry == null) continue;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", entry.id());
            row.put("date", entry.date() == null ? null : entry.date().toString());
            row.put("meal", entry.meal());
            row.put("name", entry.name());
            row.put("calories", entry.calories());
            row.put("protein", entry.protein());
            row.put("carbs", entry.carbs());
            row.put("fat", entry.fat());
            row.put("basis", entry.basis());
            row.put("portionGrams", entry.portionGrams());
            row.put("completeness", entry.completeness());
            row.put("provenance", entry.provenance());
            rows.add(row);
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(JsonLite.write(rows).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** 按日期分组计算当前哈希。 */
    public static Map<LocalDate, String> hashesByDate(List<DietEntry> entries) {
        Map<LocalDate, List<DietEntry>> grouped = new LinkedHashMap<>();
        if (entries != null) {
            for (DietEntry entry : entries) {
                if (entry == null || entry.date() == null) continue;
                grouped.computeIfAbsent(entry.date(), ignored -> new ArrayList<>()).add(entry);
            }
        }
        Map<LocalDate, String> result = new LinkedHashMap<>();
        for (Map.Entry<LocalDate, List<DietEntry>> item : grouped.entrySet()) {
            result.put(item.getKey(), dayContentHash(item.getValue()));
        }
        return result;
    }

    private synchronized void ensureLoaded() {
        if (loaded) return;
        loaded = true;
        if (!Files.isRegularFile(file)) return;
        try {
            Map<String, Object> root = SimpleJson.asObject(SimpleJson.parse(Files.readString(file)));
            for (Object item : SimpleJson.asArray(root.get("days"))) {
                Map<String, Object> row = SimpleJson.asObject(item);
                String date = SimpleJson.string(row, "date");
                String hash = SimpleJson.string(row, "dataHash");
                String confirmedAt = SimpleJson.string(row, "confirmedAt");
                if (date == null || date.isBlank()) continue;
                entries.put(LocalDate.parse(date), new Entry(LocalDate.parse(date), hash,
                        confirmedAt == null || confirmedAt.isBlank() ? Instant.now() : Instant.parse(confirmedAt)));
            }
        } catch (RuntimeException | IOException invalid) {
            throw new IllegalStateException("读取整日饮食完整度文件失败；拒绝静默重置", invalid);
        }
    }

    private synchronized void save() {
        try {
            Files.createDirectories(file.getParent());
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("version", 2);
            List<Object> days = new ArrayList<>();
            for (Entry entry : entries.values()) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("date", entry.date().toString());
                row.put("dataHash", entry.dataHash());
                row.put("confirmedAt", entry.confirmedAt().toString());
                days.add(row);
            }
            root.put("days", days);
            Path temp = Files.createTempFile(file.getParent(), "day-completeness-", ".tmp");
            try {
                Files.writeString(temp, JsonLite.write(root), StandardCharsets.UTF_8);
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException failure) {
            throw new IllegalStateException("写入整日饮食完整度失败", failure);
        }
    }
}
