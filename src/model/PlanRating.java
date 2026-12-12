package model;

import util.LanguageManager;

/**
 * 训练计划评分等级
 * 用于评估训练计划的合理性和可持续性
 */
public enum PlanRating {
    EXCELLENT("rating.excellent", 90.0),
    GOOD("rating.good", 75.0),
    AVERAGE("rating.average", 60.0),
    POOR("rating.poor", 0.0);

    private final String descriptionKey;
    private final double minScore;

    PlanRating(String descriptionKey, double minScore) {
        this.descriptionKey = descriptionKey;
        this.minScore = minScore;
    }

    public String getDescription() {
        LanguageManager languageManager = LanguageManager.getInstance();
        return languageManager.getString(descriptionKey);
    }

    public double getMinScore() {
        return minScore;
    }

    /**
     * 根据评分值获取对应的等级
     * @param score 评分值（0-100）
     * @return 评分等级
     */
    public static PlanRating fromScore(double score) {
        if (score >= EXCELLENT.minScore) {
            return EXCELLENT;
        } else if (score >= GOOD.minScore) {
            return GOOD;
        } else if (score >= AVERAGE.minScore) {
            return AVERAGE;
        } else {
            return POOR;
        }
    }
}

