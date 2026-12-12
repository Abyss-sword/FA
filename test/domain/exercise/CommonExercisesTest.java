package domain.exercise;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import service.ExerciseCatalog;
import service.ExerciseGuideLibrary;

/** 常用 100 动作数据：英文名/别名/教学映射的真实性校验（不伪造教学文本）。 */
class CommonExercisesTest {

    private static List<String> catalogNames() {
        return ExerciseCatalog.displayList(new TrainingPlan("常用动作测试"))
                .stream().map(Exercise::getName).toList();
    }

    private static boolean guideExists(String guideKey) {
        return guideKey != null && ExerciseGuideLibrary.hasGuide(
                new Exercise(guideKey, MuscleGroup.OTHERS, ExerciseType.BODYWEIGHT));
    }

    @Test
    @DisplayName("常用 100：数量/唯一性/目录存在性/英文名/教学映射全部自检通过")
    void commonExercisesAreValid() {
        List<String> catalog = catalogNames();
        List<String> problems = CommonExercises.validate(catalog, CommonExercisesTest::guideExists);
        assertTrue(problems.isEmpty(), () -> "常用动作数据自检应通过：" + problems);
        assertEquals(100, CommonExercises.all().size());
        assertTrue(catalog.size() > 1000, "内置目录应包含全部 1154 个动作");
    }

    @Test
    @DisplayName("常用 100 动作全部存在于内置目录，名称唯一")
    void namesExistInCatalogAndAreUnique() {
        Set<String> catalog = new HashSet<>(catalogNames());
        Set<String> names = new LinkedHashSet<>();
        for (CommonExercises.CommonExercise entry : CommonExercises.all()) {
            assertTrue(catalog.contains(entry.nameZh()), "不在目录中：" + entry.nameZh());
            assertTrue(names.add(entry.nameZh()), "重复：" + entry.nameZh());
            assertNotNull(entry.nameEn(), "缺少英文名：" + entry.nameZh());
        }
        assertEquals(100, names.size());
    }

    @Test
    @DisplayName("教学映射：EXACT/REUSED 必须指向真实要领；TODO 必须无 guideKey 并被如实计数")
    void teachingMappingsAreHonest() {
        long exact = CommonExercises.all().stream()
                .filter(e -> e.guideMatchType() == GuideMatchType.EXACT).count();
        long reused = CommonExercises.all().stream()
                .filter(e -> e.guideMatchType() == GuideMatchType.REUSED).count();
        long todo = CommonExercises.todoCount();
        assertEquals(100, exact + reused + todo);
        assertEquals(17, exact, "精确教学命中数以当前 ExerciseGuideLibrary 为准");
        assertTrue(reused > 0);
        assertTrue(todo > 0, "未收录教学必须显式 TODO，而不是假装有");
        List<String> todoNames = new ArrayList<>();
        for (CommonExercises.CommonExercise entry : CommonExercises.all()) {
            if (entry.guideMatchType() == GuideMatchType.TODO) {
                todoNames.add(entry.nameZh());
                assertNull(entry.guideKey(), "TODO 不得带 guideKey：" + entry.nameZh());
            } else {
                assertTrue(guideExists(entry.guideKey()),
                        "映射键不存在于 ExerciseGuideLibrary：" + entry.nameZh());
            }
        }
        assertEquals(todo, todoNames.size());
    }
}
