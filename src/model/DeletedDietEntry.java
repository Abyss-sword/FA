package model;

import java.io.Serializable;
import java.time.LocalDate;

/** 回收站中的饮食记录快照。 */
public record DeletedDietEntry(LocalDate date, String name,
                               double calories, double protein, double carbs, double fat)
        implements Serializable {

    public static DeletedDietEntry from(DietEntry entry) {
        return new DeletedDietEntry(entry.date(), entry.name(), entry.calories(),
                entry.protein(), entry.carbs(), entry.fat());
    }

    public DietEntry toEntry() {
        return DietEntry.newEntry(date, name, calories, protein, carbs, fat);
    }
}
