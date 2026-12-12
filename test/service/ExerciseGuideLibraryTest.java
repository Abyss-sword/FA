package service;

import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import org.junit.jupiter.api.Test;
import util.LanguageManager;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 动作要领库：收录判断、Markdown 结构与未收录动作的兜底。 */
class ExerciseGuideLibraryTest {

    private final LanguageManager lang = LanguageManager.getInstance();

    @Test
    void knownExerciseHasGuide() {
        assertTrue(ExerciseGuideLibrary.hasGuide(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED)));
    }

    @Test
    void unknownExerciseHasNoGuideButStillGetsAdvice() {
        Exercise custom = new Exercise("我的自制动作", MuscleGroup.CHEST, ExerciseType.WEIGHTED);
        assertFalse(ExerciseGuideLibrary.hasGuide(custom));

        String md = ExerciseGuideLibrary.toMarkdown(custom);
        assertNotNull(md);
        assertTrue(md.contains(lang.getString("guide.section.muscles")));
        assertTrue(md.contains(lang.getString("guide.fallback.intro")));
    }

    @Test
    void knownExerciseGuideHasSynergistAndCues() {
        Exercise bench = new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED);
        String md = ExerciseGuideLibrary.toMarkdown(bench);

        assertTrue(md.contains(lang.getString("guide.section.cues")));
        assertTrue(md.contains(lang.getString("guide.target")));
        assertTrue(md.contains(lang.getString("guide.synergist")));
        assertFalse(md.contains(lang.getString("guide.fallback.intro")));
    }

    @Test
    void nullExerciseReturnsEmptyString() {
        assertTrue(ExerciseGuideLibrary.toMarkdown(null).isEmpty());
        assertFalse(ExerciseGuideLibrary.hasGuide(null));
    }
}
