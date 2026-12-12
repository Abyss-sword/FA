package service;

import model.BodyMeasurement;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import storage.BodyDataStorage;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * CSV 导出 / 导入：训练记录、身体数据。
 */
public final class CsvService {

    public record ImportResult(int imported, int skipped) {
    }

    private CsvService() {
    }

    public static void exportTrainingCsv(TrainingPlan plan, File file) throws IOException {
        StringBuilder sb = new StringBuilder("date,exercise,set,weight,reps,rpe\n");
        List<TrainingSession> sessions = new ArrayList<>(plan.getSessions());
        sessions.removeIf(session -> session == null || session.isEmpty());
        sessions.sort(Comparator.comparing(TrainingSession::getDate));
        for (TrainingSession session : sessions) {
            for (TrainingRecord record : session.getRecords()) {
                int index = 1;
                for (TrainingSet set : record.getSets()) {
                    sb.append(session.getDate()).append(',')
                            .append(escape(record.getExercise().getName())).append(',')
                            .append(index++).append(',')
                            .append(set.getWeight()).append(',')
                            .append(set.getReps()).append(',')
                            .append(String.format("%.1f", record.getRpe())).append('\n');
                }
            }
        }
        Files.writeString(file.toPath(), sb.toString(), StandardCharsets.UTF_8);
    }

    public static void exportBodyCsv(TrainingPlan plan, File file) throws IOException {
        StringBuilder sb = new StringBuilder(
                "date,weight,bodyFat,height,arm,chest,waist,forearm,hip,thigh,calf,neck\n");
        List<BodyMeasurement> measurements = new ArrayList<>(plan.getBodyDataManager().getAllMeasurements());
        measurements.sort(Comparator.comparing(BodyMeasurement::getDate));
        for (BodyMeasurement m : measurements) {
            sb.append(m.getDate()).append(',')
                    .append(value(m.getWeight())).append(',')
                    .append(value(m.getBodyFatPercentage())).append(',')
                    .append(value(m.getHeight())).append(',')
                    .append(value(m.getArmCircumference())).append(',')
                    .append(value(m.getChestCircumference())).append(',')
                    .append(value(m.getWaistCircumference())).append(',')
                    .append(value(m.getForearmCircumference())).append(',')
                    .append(value(m.getHipCircumference())).append(',')
                    .append(value(m.getThighCircumference())).append(',')
                    .append(value(m.getCalfCircumference())).append(',')
                    .append(value(m.getNeckCircumference())).append('\n');
        }
        Files.writeString(file.toPath(), sb.toString(), StandardCharsets.UTF_8);
    }

    /** 导入身体数据 CSV（首行为表头）。 */
    public static ImportResult importBodyCsv(TrainingPlan plan, File file) throws IOException {
        ParsedBody parsed = parseBodyCsv(file);
        BodyDataStorage storage = new BodyDataStorage();
        for (BodyMeasurement measurement : parsed.measurements()) {
            plan.getBodyDataManager().addMeasurement(measurement);
            storage.saveBodyData(measurement);
        }
        return new ImportResult(parsed.measurements().size(), parsed.skipped());
    }

    /** 解析身体数据 CSV（不写数据库，便于测试）。 */
    static ParsedBody parseBodyCsv(File file) throws IOException {
        List<BodyMeasurement> measurements = new ArrayList<>();
        int skipped = 0;
        try (BufferedReader reader = Files.newBufferedReader(file.toPath(), StandardCharsets.UTF_8)) {
            String header = reader.readLine();
            if (header == null || !header.toLowerCase().contains("date")) {
                throw new IOException("invalid csv header");
            }
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                String[] parts = line.split(",", -1);
                try {
                    BodyMeasurement measurement = new BodyMeasurement(LocalDate.parse(parts[0].trim()));
                    if (parts.length > 1 && !parts[1].isBlank()) {
                        measurement.setWeight(Double.parseDouble(parts[1].trim()));
                    }
                    if (parts.length > 2 && !parts[2].isBlank()) {
                        measurement.setBodyFatPercentage(Double.parseDouble(parts[2].trim()));
                    }
                    if (parts.length > 3 && !parts[3].isBlank()) {
                        measurement.setHeight(Double.parseDouble(parts[3].trim()));
                    }
                    if (parts.length > 4 && !parts[4].isBlank()) {
                        measurement.setArmCircumference(Double.parseDouble(parts[4].trim()));
                    }
                    if (parts.length > 5 && !parts[5].isBlank()) {
                        measurement.setChestCircumference(Double.parseDouble(parts[5].trim()));
                    }
                    if (parts.length > 6 && !parts[6].isBlank()) {
                        measurement.setWaistCircumference(Double.parseDouble(parts[6].trim()));
                    }
                    if (parts.length > 7 && !parts[7].isBlank()) {
                        measurement.setForearmCircumference(Double.parseDouble(parts[7].trim()));
                    }
                    if (parts.length > 8 && !parts[8].isBlank()) {
                        measurement.setHipCircumference(Double.parseDouble(parts[8].trim()));
                    }
                    if (parts.length > 9 && !parts[9].isBlank()) {
                        measurement.setThighCircumference(Double.parseDouble(parts[9].trim()));
                    }
                    if (parts.length > 10 && !parts[10].isBlank()) {
                        measurement.setCalfCircumference(Double.parseDouble(parts[10].trim()));
                    }
                    if (parts.length > 11 && !parts[11].isBlank()) {
                        measurement.setNeckCircumference(Double.parseDouble(parts[11].trim()));
                    }
                    if (measurement.hasAnyData()) {
                        measurements.add(measurement);
                    } else {
                        skipped++;
                    }
                } catch (RuntimeException ex) {
                    skipped++;
                }
            }
        } catch (DateTimeParseException ex) {
            throw new IOException("invalid date format in csv", ex);
        }
        return new ParsedBody(measurements, skipped);
    }

    /** 解析结果（不写数据库）。 */
    record ParsedBody(List<BodyMeasurement> measurements, int skipped) {
    }

    private static String escape(String value) {
        if (value == null) {
            return "";
        }
        if (value.contains(",") || value.contains("\"") || value.contains("\n")) {
            return "\"" + value.replace("\"", "\"\"") + "\"";
        }
        return value;
    }

    private static String value(Double value) {
        return value == null ? "" : String.valueOf(value);
    }
}
