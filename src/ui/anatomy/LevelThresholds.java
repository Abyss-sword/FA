package ui.anatomy;

/**
 * 训练组数 → 人体肌群图量级（level 0–4）的阈值配置。
 *
 * <p>level 的语义是“本周记录到的完成工作组数量级”，不是恢复程度、损伤风险或医学结论：
 * <ul>
 *   <li>0：0 组（无数据；计划组/缺失数据不得伪造强度）</li>
 *   <li>1：1 组 ~ level2From-1 组</li>
 *   <li>2：level2From ~ level3From-1 组</li>
 *   <li>3：level3From ~ level4From-1 组</li>
 *   <li>4：level4From 组及以上</li>
 * </ul>
 *
 * <p>阈值集中定义在本类，{@link BodyMapData} 的所有映射函数都接收可替换的阈值实例；
 * 默认值 {@link #DEFAULT} 为 6 / 12 / 20 组，仅为产品展示刻度，后续可由调用方按数据口径调整。
 * @param level2From 达到 level 2 所需的最小完成组数（含）
 * @param level3From 达到 level 3 所需的最小完成组数（含）
 * @param level4From 达到 level 4 所需的最小完成组数（含）
 */
public record LevelThresholds(int level2From, int level3From, int level4From) {

    /** 默认阈值：1–5 组为 level 1，6–11 为 level 2，12–19 为 level 3，20+ 为 level 4。 */
    public static final LevelThresholds DEFAULT = new LevelThresholds(6, 12, 20);

    /** 允许的最小待选组数阈值（保证 level 1 至少有一档）。 */
    private static final int MIN_BOUNDARY = 2;

    /** 校验阈值严格升序，避免出现空档或重复档位。 */
    public LevelThresholds {
        if (level2From < MIN_BOUNDARY) {
            throw new IllegalArgumentException("level2From 至少为 " + MIN_BOUNDARY + "，实际=" + level2From);
        }
        if (level3From <= level2From) {
            throw new IllegalArgumentException("阈值必须严格升序: " + level2From + " < " + level3From);
        }
        if (level4From <= level3From) {
            throw new IllegalArgumentException("阈值必须严格升序: " + level3From + " < " + level4From);
        }
    }

    /**
     * 把完成组数映射为 level 0–4；负数按 0 处理。
     *
     * <p>只统计已完成组；计划组必须由调用方单独传入，不得计入本方法的 sets。</p>
     */
    public int levelOf(int sets) {
        if (sets <= 0) {
            return 0;
        }
        if (sets < level2From) {
            return 1;
        }
        if (sets < level3From) {
            return 2;
        }
        if (sets < level4From) {
            return 3;
        }
        return 4;
    }

    /** 指定 level 的最小完成组数（0 表示无数据）。 */
    public int minSetsForLevel(int level) {
        return switch (level) {
            case 0 -> 0;
            case 1 -> 1;
            case 2 -> level2From;
            case 3 -> level3From;
            case 4 -> level4From;
            default -> throw new IllegalArgumentException("level 必须在 0–4 之间: " + level);
        };
    }

    /** 指定 level 的最大完成组数（含）；level 4 无上限时返回 {@link Integer#MAX_VALUE}。 */
    public int maxSetsForLevel(int level) {
        return switch (level) {
            case 0 -> 0;
            case 1 -> level2From - 1;
            case 2 -> level3From - 1;
            case 3 -> level4From - 1;
            case 4 -> Integer.MAX_VALUE;
            default -> throw new IllegalArgumentException("level 必须在 0–4 之间: " + level);
        };
    }
}

