package model;

/**
 * 常吃食物（用于快速录入饮食记录）。
 */
public record FavoriteFood(long id, String name,
                           double calories, double protein, double carbs, double fat) {
}
