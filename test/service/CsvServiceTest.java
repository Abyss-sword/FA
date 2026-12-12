package service;

import model.BodyMeasurement;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CsvServiceTest {

    @Test
    void bodyCsvExportsAndParsesRoundTrip() throws Exception {
        TrainingPlan plan = new TrainingPlan("CSV测试");
        BodyMeasurement first = new BodyMeasurement(LocalDate.of(2026, 1, 1));
        first.setWeight(80.0);
        first.setBodyFatPercentage(20.0);
        first.setWaistCircumference(90.0);
        BodyMeasurement second = new BodyMeasurement(LocalDate.of(2026, 2, 1));
        second.setWeight(78.5);
        plan.getBodyDataManager().addMeasurement(first);
        plan.getBodyDataManager().addMeasurement(second);

        File csv = File.createTempFile("body", ".csv");
        csv.deleteOnExit();
        CsvService.exportBodyCsv(plan, csv);

        CsvService.ParsedBody parsed = CsvService.parseBodyCsv(csv);
        assertEquals(2, parsed.measurements().size());
        assertEquals(LocalDate.of(2026, 1, 1), parsed.measurements().get(0).getDate());
        assertEquals(80.0, parsed.measurements().get(0).getWeight(), 1e-9);
        assertEquals(78.5, parsed.measurements().get(1).getWeight(), 1e-9);
        assertEquals(90.0, parsed.measurements().get(0).getWaistCircumference(), 1e-9);
    }

    @Test
    void bodyCsvSkipsMalformedRows() throws Exception {
        File csv = File.createTempFile("body-bad", ".csv");
        csv.deleteOnExit();
        Files.writeString(csv.toPath(), "date,weight\n2026-01-01,80\nbad-date,70\n2026-01-02,not-a-number\n");

        CsvService.ParsedBody parsed = CsvService.parseBodyCsv(csv);
        assertEquals(1, parsed.measurements().size());
        assertTrue(parsed.skipped() >= 1);
    }

    @Test
    void trainingCsvContainsOneRowPerSet() throws Exception {
        TrainingPlan plan = new TrainingPlan("CSV训练");
        Exercise squat = new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED);
        TrainingSession session = new TrainingSession(LocalDate.of(2026, 1, 1));
        session.addRecord(new TrainingRecord(squat,
                List.of(new TrainingSet(100, 5), new TrainingSet(100, 5)), 8, 90));
        plan.addSession(session);

        File csv = File.createTempFile("training", ".csv");
        csv.deleteOnExit();
        CsvService.exportTrainingCsv(plan, csv);

        List<String> lines = Files.readAllLines(csv.toPath());
        assertEquals(3, lines.size(), "表头 + 2 组");
        assertTrue(lines.get(0).startsWith("date,exercise,set,weight,reps,rpe"));
        assertTrue(lines.get(1).contains("深蹲"));
        assertTrue(lines.get(1).contains("100"));
    }
}
