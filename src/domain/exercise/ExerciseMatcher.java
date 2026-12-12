package domain.exercise;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 纯内存动作名称匹配器（EX-01）：规范名/英文名/别名/版本变式/包含关系/字符相似度。
 *
 * <p>匹配是有序的保守策略：</p>
 * <ol>
 *   <li>规范中文名/英文名按原字符串精确匹配 → HIGH；
 *       目录中存在“仅标点/空格不同”的近重复名称时，原字符串匹配优先，避免张冠李戴；</li>
 *   <li>归一化（NFKC/空白/大小写/标点/全半角）后精确命中 → HIGH；
 *       归一化后命中多个动作时 → LOW 歧义（给出候选，需人工确认），不静默取第一个；</li>
 *   <li>显式别名（原字符串或归一化）命中 → HIGH；多动作共享别名 → LOW 歧义；</li>
 *   <li>去掉“版本 N/变式”后缀后命中基准动作 → MEDIUM；</li>
 *   <li>名称包含关系（如“杠铃卧推 (平板)”包含“杠铃卧推”）→ MEDIUM/LOW；</li>
 *   <li>字符 bigram 相似度（阈值保守）→ MEDIUM/LOW；</li>
 *   <li>仍无法判断 → unknown，并给出确定性自定义 ID 候选与相似动作列表。</li>
 * </ol>
 *
 * <p>本类不访问数据库，构造后线程安全（只读）。未知/歧义不会被描述成精确匹配。</p>
 */
public final class ExerciseMatcher {

    /** 包含关系自动采用 MEDIUM 的最低比例。 */
    private static final double CONTAINMENT_ACCEPT = 0.75;
    /** 包含关系歧义/低置信的最低比例。 */
    private static final double CONTAINMENT_CANDIDATE = 0.60;
    /** 相似度自动采用 MEDIUM 的阈值。 */
    private static final double SIMILARITY_ACCEPT = 0.88;
    /** 相似度自动采用 LOW 的阈值（仍会记录 reasons 与候选）。 */
    private static final double SIMILARITY_LOW = 0.82;

    private final List<ExerciseRecord> records;
    private final Map<String, ExerciseRecord> byId;
    private final Map<String, ExerciseRecord> byExactName;
    private final Map<String, ExerciseRecord> byExactEnglish;
    private final Map<String, List<ExerciseRecord>> byNameKey;
    private final Map<String, List<ExerciseRecord>> byEnglishKey;
    private final Map<String, List<ExerciseRecord>> byExactAlias;
    private final Map<String, List<ExerciseRecord>> byAliasKey;
    private final Map<String, List<ExerciseRecord>> byVariantKey;
    private final Map<String, List<String>> keysById;

    public ExerciseMatcher(List<ExerciseRecord> records) {
        List<ExerciseRecord> copy = records == null ? List.of() : List.copyOf(records);
        this.records = copy;
        Map<String, ExerciseRecord> ids = new LinkedHashMap<>();
        Map<String, ExerciseRecord> exactNames = new LinkedHashMap<>();
        Map<String, ExerciseRecord> exactEnglish = new LinkedHashMap<>();
        Map<String, List<ExerciseRecord>> names = new LinkedHashMap<>();
        Map<String, List<ExerciseRecord>> english = new LinkedHashMap<>();
        Map<String, List<ExerciseRecord>> exactAliases = new LinkedHashMap<>();
        Map<String, List<ExerciseRecord>> aliases = new LinkedHashMap<>();
        Map<String, List<ExerciseRecord>> variants = new LinkedHashMap<>();
        Map<String, List<String>> keys = new LinkedHashMap<>();
        for (ExerciseRecord record : copy) {
            ids.put(record.exerciseId(), record);
            String trimmedName = record.nameZh().trim();
            exactNames.putIfAbsent(trimmedName, record);
            String nameKey = ExerciseIds.matchKey(record.nameZh());
            if (!nameKey.isBlank()) {
                names.computeIfAbsent(nameKey, ignored -> new ArrayList<>()).add(record);
                List<String> recordKeys = new ArrayList<>();
                recordKeys.add(nameKey);
                keys.put(record.exerciseId(), recordKeys);
            }
            if (record.nameEn() != null) {
                String trimmedEnglish = record.nameEn().trim();
                exactEnglish.putIfAbsent(trimmedEnglish.toLowerCase(Locale.ROOT), record);
                String englishKey = ExerciseIds.matchKey(record.nameEn());
                if (!englishKey.isBlank()) {
                    english.computeIfAbsent(englishKey, ignored -> new ArrayList<>()).add(record);
                    keys.computeIfAbsent(record.exerciseId(), ignored -> new ArrayList<>())
                            .add(englishKey);
                }
            }
            for (String alias : record.aliases()) {
                String trimmedAlias = alias.trim();
                exactAliases.computeIfAbsent(trimmedAlias, ignored -> new ArrayList<>())
                        .add(record);
                String aliasKey = ExerciseIds.matchKey(alias);
                if (aliasKey.isBlank()) {
                    continue;
                }
                aliases.computeIfAbsent(aliasKey, ignored -> new ArrayList<>()).add(record);
                keys.computeIfAbsent(record.exerciseId(), ignored -> new ArrayList<>())
                        .add(aliasKey);
            }
            String normalized = ExerciseIds.normalizeName(record.nameZh());
            String base = ExerciseIds.variantBaseName(record.nameZh());
            if (!base.isBlank() && !base.equals(normalized)) {
                variants.computeIfAbsent(base, ignored -> new ArrayList<>()).add(record);
            }
        }
        this.byId = Map.copyOf(ids);
        this.byExactName = Map.copyOf(exactNames);
        this.byExactEnglish = Map.copyOf(exactEnglish);
        this.byNameKey = freeze(names);
        this.byEnglishKey = freeze(english);
        this.byExactAlias = freeze(exactAliases);
        this.byAliasKey = freeze(aliases);
        this.byVariantKey = freeze(variants);
        Map<String, List<String>> frozenKeys = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : keys.entrySet()) {
            frozenKeys.put(entry.getKey(), List.copyOf(new LinkedHashSet<>(entry.getValue())));
        }
        this.keysById = Map.copyOf(frozenKeys);
    }

    private static Map<String, List<ExerciseRecord>> freeze(
            Map<String, List<ExerciseRecord>> source) {
        Map<String, List<ExerciseRecord>> frozen = new HashMap<>();
        for (Map.Entry<String, List<ExerciseRecord>> entry : source.entrySet()) {
            List<ExerciseRecord> unique = new ArrayList<>();
            Set<String> seen = new LinkedHashSet<>();
            for (ExerciseRecord record : entry.getValue()) {
                if (seen.add(record.exerciseId())) {
                    unique.add(record);
                }
            }
            frozen.put(entry.getKey(), List.copyOf(unique));
        }
        return Map.copyOf(frozen);
    }

    /** 已索引动作数。 */
    public int size() {
        return records.size();
    }

    /** 全部动作（只读）。 */
    public List<ExerciseRecord> records() {
        return records;
    }

    /** 按 ID 查找。 */
    public ExerciseRecord byId(String exerciseId) {
        return exerciseId == null ? null : byId.get(exerciseId);
    }

    /** 解析动作名称；永不返回 null。 */
    public ExerciseResolution match(String rawName) {
        String raw = rawName == null ? "" : rawName.trim();
        String key = ExerciseIds.matchKey(raw);
        if (key.isBlank()) {
            return ExerciseResolution.unknown(null,
                    List.of("名称为空，无法解析"), List.of());
        }
        // 1. 原字符串精确匹配优先：目录存在“仅标点/空格不同”的近重复名称。
        ExerciseRecord exactName = byExactName.get(raw);
        if (exactName != null) {
            return ExerciseResolution.high(exactName.exerciseId(),
                    "中文名精确匹配：" + exactName.nameZh());
        }
        ExerciseRecord exactEnglish = byExactEnglish.get(raw.toLowerCase(Locale.ROOT));
        if (exactEnglish != null) {
            return ExerciseResolution.high(exactEnglish.exerciseId(),
                    "英文名精确匹配：" + exactEnglish.nameEn());
        }
        // 2. 归一化规范名；命中多个近重复动作时如实给 LOW 歧义。
        ExerciseResolution nameResolution = resolutionForHits(byNameKey.get(key),
                "归一化中文名匹配", null);
        if (nameResolution != null) {
            return nameResolution;
        }
        ExerciseResolution englishResolution = resolutionForHits(byEnglishKey.get(key),
                "归一化英文名匹配", null);
        if (englishResolution != null) {
            return englishResolution;
        }
        // 3. 别名：原字符串优先，其次归一化键。
        ExerciseResolution exactAliasResolution = resolutionForHits(byExactAlias.get(raw),
                "别名精确匹配", raw);
        if (exactAliasResolution != null) {
            return exactAliasResolution;
        }
        ExerciseResolution aliasResolution = resolutionForHits(byAliasKey.get(key),
                "别名归一化匹配", raw);
        if (aliasResolution != null) {
            return aliasResolution;
        }
        // 4. 版本/变式后缀。
        String variantBase = ExerciseIds.variantBaseName(raw);
        String variantKey = ExerciseIds.matchKey(variantBase);
        if (!variantKey.isBlank() && !variantKey.equals(key)) {
            ExerciseRecord base = byExactName.get(variantBase);
            if (base == null) {
                List<ExerciseRecord> baseHits = byNameKey.get(variantKey);
                if (baseHits != null && baseHits.size() == 1) {
                    base = baseHits.get(0);
                }
            }
            List<ExerciseRecord> variantHits = base != null
                    ? List.of(base) : byVariantKey.get(variantKey);
            if (variantHits != null && !variantHits.isEmpty()) {
                List<ExerciseRecord> sorted = sortedById(variantHits);
                ExerciseRecord chosen = sorted.get(0);
                List<ExerciseResolution.Candidate> candidates = new ArrayList<>();
                for (ExerciseRecord record : sorted) {
                    candidates.add(new ExerciseResolution.Candidate(record.exerciseId(),
                            record.nameZh(), 0.9, "去除版本/变式后缀后命中"));
                }
                return new ExerciseResolution(chosen.exerciseId(), MatchConfidence.MEDIUM,
                        List.of("去除版本/变式后缀后命中「" + chosen.nameZh() + "」"),
                        null, false, null, candidates);
            }
        }
        // 5. 包含关系。
        Match bestContainment = bestContainment(key);
        if (bestContainment != null && bestContainment.score() >= CONTAINMENT_ACCEPT) {
            ExerciseRecord record = byId.get(bestContainment.exerciseId());
            return new ExerciseResolution(record.exerciseId(), MatchConfidence.MEDIUM,
                    List.of("名称包含关系近似：" + raw + " ⊃ " + record.nameZh()),
                    null, false, null,
                    List.of(new ExerciseResolution.Candidate(record.exerciseId(),
                            record.nameZh(), bestContainment.score(), "名称包含关系")));
        }
        // 6. 字符相似度。
        List<Match> similarities = bestSimilarity(key, 5);
        Match best = similarities.isEmpty() ? null : similarities.get(0);
        double gap = similarities.size() < 2 ? 1.0
                : best.score() - similarities.get(1).score();
        if (best != null && best.score() >= SIMILARITY_ACCEPT && gap >= 0.05) {
            ExerciseRecord record = byId.get(best.exerciseId());
            return new ExerciseResolution(record.exerciseId(), MatchConfidence.MEDIUM,
                    List.of(String.format(Locale.ROOT, "字符相似度 %.2f，唯一最佳候选「%s」",
                            best.score(), record.nameZh())),
                    null, false, null, toCandidates(similarities, 3));
        }
        if (best != null && best.score() >= SIMILARITY_LOW && gap >= 0.10) {
            ExerciseRecord record = byId.get(best.exerciseId());
            return new ExerciseResolution(record.exerciseId(), MatchConfidence.LOW,
                    List.of(String.format(Locale.ROOT, "字符相似度 %.2f 的近似候选「%s」，"
                            + "需人工确认", best.score(), record.nameZh())),
                    null, false, null, toCandidates(similarities, 3));
        }
        // 7. 未知：给候选与确定性自定义 ID，不静默猜测。
        List<ExerciseResolution.Candidate> candidates = new ArrayList<>();
        if (bestContainment != null && bestContainment.score() >= CONTAINMENT_CANDIDATE) {
            ExerciseRecord record = byId.get(bestContainment.exerciseId());
            candidates.add(new ExerciseResolution.Candidate(record.exerciseId(), record.nameZh(),
                    bestContainment.score(), "名称包含关系候选"));
        }
        for (ExerciseResolution.Candidate candidate : toCandidates(similarities, 5)) {
            boolean duplicated = candidates.stream()
                    .anyMatch(existing -> existing.exerciseId().equals(candidate.exerciseId()));
            if (!duplicated) {
                candidates.add(candidate);
            }
        }
        String customId = ExerciseIds.customId(raw);
        return ExerciseResolution.unknown(customId,
                List.of("未匹配到内置/用户动作，建议保留为自定义动作并人工确认"),
                candidates);
    }

    /** 单条命中规则：唯一命中 HIGH；多个命中 LOW 歧义（不静默取第一个）。 */
    private ExerciseResolution resolutionForHits(List<ExerciseRecord> hits, String rule,
                                                 String matchedAlias) {
        if (hits == null || hits.isEmpty()) {
            return null;
        }
        if (hits.size() == 1) {
            ExerciseRecord record = hits.get(0);
            return new ExerciseResolution(record.exerciseId(), MatchConfidence.HIGH,
                    List.of(rule + "：" + record.nameZh()), matchedAlias, false, null,
                    List.of());
        }
        List<ExerciseRecord> sorted = sortedById(hits);
        ExerciseRecord chosen = sorted.get(0);
        List<ExerciseResolution.Candidate> candidates = new ArrayList<>();
        for (ExerciseRecord record : sorted) {
            candidates.add(new ExerciseResolution.Candidate(record.exerciseId(), record.nameZh(),
                    1.0, rule + "命中"));
        }
        return new ExerciseResolution(chosen.exerciseId(), MatchConfidence.LOW,
                List.of(rule + "命中 " + sorted.size() + " 个动作，需人工确认；暂按 ID 字典序选「"
                        + chosen.nameZh() + "」"),
                matchedAlias, false, null, candidates);
    }

    private static List<ExerciseRecord> sortedById(List<ExerciseRecord> records) {
        List<ExerciseRecord> sorted = new ArrayList<>(records);
        sorted.sort(Comparator.comparing(ExerciseRecord::exerciseId));
        return sorted;
    }

    /** 单条匹配候选（内部使用）。 */
    private record Match(String exerciseId, String nameZh, double score) {
    }

    private Match bestContainment(String rawKey) {
        Match best = null;
        for (ExerciseRecord record : records) {
            for (String candidateKey : keysById.getOrDefault(record.exerciseId(), List.of())) {
                double score = containmentScore(rawKey, candidateKey);
                if (score > 0.0 && (best == null || score > best.score()
                        || (score == best.score()
                        && record.exerciseId().compareTo(best.exerciseId()) < 0))) {
                    best = new Match(record.exerciseId(), record.nameZh(), score);
                }
            }
        }
        return best;
    }

    private static double containmentScore(String left, String right) {
        if (left == null || right == null || left.length() < 2 || right.length() < 2) {
            return 0.0;
        }
        if (left.equals(right)) {
            return 0.0;
        }
        if (!left.contains(right) && !right.contains(left)) {
            return 0.0;
        }
        int min = Math.min(left.length(), right.length());
        int max = Math.max(left.length(), right.length());
        return (double) min / (double) max;
    }

    private List<Match> bestSimilarity(String rawKey, int limit) {
        List<Match> matches = new ArrayList<>();
        for (ExerciseRecord record : records) {
            double best = 0.0;
            for (String candidateKey : keysById.getOrDefault(record.exerciseId(), List.of())) {
                best = Math.max(best, dice(rawKey, candidateKey));
            }
            if (best > 0.0) {
                matches.add(new Match(record.exerciseId(), record.nameZh(), best));
            }
        }
        matches.sort(Comparator.comparingDouble(Match::score).reversed()
                .thenComparing(Match::exerciseId));
        if (matches.size() > limit) {
            return new ArrayList<>(matches.subList(0, limit));
        }
        return matches;
    }

    private static List<ExerciseResolution.Candidate> toCandidates(List<Match> matches, int limit) {
        List<ExerciseResolution.Candidate> candidates = new ArrayList<>();
        for (Match match : matches) {
            if (candidates.size() >= limit) {
                break;
            }
            candidates.add(new ExerciseResolution.Candidate(match.exerciseId(), match.nameZh(),
                    match.score(), "字符相似度候选"));
        }
        return candidates;
    }

    /** 字符 bigram Dice 相似度（0..1）；短字符串退回单字符比较。 */
    static double dice(String left, String right) {
        if (left == null || right == null || left.isBlank() || right.isBlank()) {
            return 0.0;
        }
        if (left.equals(right)) {
            return 1.0;
        }
        if (left.length() < 2 || right.length() < 2) {
            return 0.0;
        }
        Map<String, Integer> grams = new HashMap<>();
        for (int i = 0; i < left.length() - 1; i++) {
            grams.merge(left.substring(i, i + 2), 1, Integer::sum);
        }
        int common = 0;
        int rightCount = 0;
        for (int i = 0; i < right.length() - 1; i++) {
            rightCount++;
            String gram = right.substring(i, i + 2);
            Integer count = grams.get(gram);
            if (count != null && count > 0) {
                common++;
                grams.put(gram, count - 1);
            }
        }
        int leftCount = left.length() - 1;
        return 2.0 * common / (leftCount + rightCount);
    }
}
