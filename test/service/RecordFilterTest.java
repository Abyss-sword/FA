package service;

import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import org.junit.jupiter.api.Test;
import util.LanguageManager;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecordFilterTest {

    private final Exercise squat = new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED);
    private final Exercise bench = new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED);

    private TrainingSession session(LocalDate date, Exercise exercise) {
        TrainingSession session = new TrainingSession(date);
        session.addRecord(new TrainingRecord(exercise, List.of(new TrainingSet(100, 5)), 8, 90));
        return session;
    }

    @Test
    void keywordMatchesRawOrLocalizedName() {
        TrainingSession s = session(LocalDate.of(2026, 1, 10), squat);
        assertTrue(RecordFilter.matches(s, "深蹲", null, null));
        assertFalse(RecordFilter.matches(s, "卧推", null, null));

        LanguageManager languageManager = LanguageManager.getInstance();
        languageManager.setCurrentLanguage(LanguageManager.Language.ENGLISH);
        try {
            assertTrue(RecordFilter.matches(s, "Squat", null, null));
            assertTrue(RecordFilter.matches(s, "  squat ", null, null));
            assertFalse(RecordFilter.matches(s, "bench", null, null));
        } finally {
            languageManager.setCurrentLanguage(LanguageManager.Language.CHINESE);
        }
    }

    @Test
    void dateRangeFiltersInclusively() {
        TrainingSession s = session(LocalDate.of(2026, 2, 15), bench);
        assertTrue(RecordFilter.matches(s, "", LocalDate.of(2026, 2, 15), LocalDate.of(2026, 2, 15)));
        assertTrue(RecordFilter.matches(s, null, LocalDate.of(2026, 2, 1), LocalDate.of(2026, 2, 28)));
        assertFalse(RecordFilter.matches(s, null, LocalDate.of(2026, 3, 1), null));
        assertFalse(RecordFilter.matches(s, null, null, LocalDate.of(2026, 2, 14)));
        assertTrue(RecordFilter.matches(s, null, null, null));
    }

    @Test
    void blankKeywordMeansNoKeywordFilter() {
        TrainingSession s = session(LocalDate.of(2026, 2, 15), squat);
        assertTrue(RecordFilter.matches(s, "   ", null, null));
        assertTrue(RecordFilter.matches(s, "", null, null));
    }
}
