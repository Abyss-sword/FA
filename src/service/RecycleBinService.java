package service;

import model.BodyMeasurement;
import model.DeletedBodyData;
import model.DeletedDietEntry;
import model.DeletedTrainingSession;
import model.DietEntry;
import model.TrainingPlan;
import model.TrainingSession;
import storage.BodyDataStorage;
import storage.DietStorage;
import storage.RecycleBinStorage;
import storage.TrainingSessionStorage;

import java.util.List;

/**
 * 回收站业务：删除前捕获快照，支持恢复 / 永久删除 / 清空。
 */
public final class RecycleBinService {

    private final RecycleBinStorage storage = new RecycleBinStorage();
    private final TrainingSessionStorage sessionStorage = new TrainingSessionStorage();
    private final BodyDataStorage bodyStorage = new BodyDataStorage();
    private final DietStorage dietStorage = new DietStorage();

    public void captureTrainingSession(TrainingPlan plan, TrainingSession session) {
        if (plan == null || session == null || session.isEmpty()) {
            return;
        }
        storage.add(RecycleBinStorage.TYPE_TRAINING,
                plan.getName() + " · " + session.getDate(),
                new DeletedTrainingSession(plan.getName(), session));
    }

    public void captureBodyMeasurement(BodyMeasurement measurement) {
        if (measurement == null) {
            return;
        }
        storage.add(RecycleBinStorage.TYPE_BODY,
                measurement.getDate() + (measurement.getName() == null ? "" : " · " + measurement.getName()),
                new DeletedBodyData(measurement));
    }

    public void captureDietEntry(DietEntry entry) {
        if (entry == null) {
            return;
        }
        storage.add(RecycleBinStorage.TYPE_DIET, entry.date() + " · " + entry.name(),
                DeletedDietEntry.from(entry));
    }

    public List<RecycleBinStorage.RecycleItem> list() {
        return storage.list();
    }

    public boolean restore(long id, TrainingPlan plan) {
        RecycleBinStorage.RecycleItem item = find(id);
        if (item == null) {
            return false;
        }
        try {
            switch (item.type()) {
                case RecycleBinStorage.TYPE_TRAINING -> {
                    DeletedTrainingSession dto = RecycleBinStorage.decode(item.payload(), DeletedTrainingSession.class);
                    if (dto == null || dto.session() == null) {
                        return false;
                    }
                    TrainingSession snapshot = dto.session();
                    // 按快照自带的会话身份恢复：同一天不同来源各自独立，绝不按日期合并。
                    sessionStorage.restoreSession(plan, snapshot);
                    addRestoredToPlan(plan, snapshot);
                }
                case RecycleBinStorage.TYPE_BODY -> {
                    DeletedBodyData dto = RecycleBinStorage.decode(item.payload(), DeletedBodyData.class);
                    if (dto == null || dto.measurement() == null) {
                        return false;
                    }
                    plan.getBodyDataManager().addMeasurement(dto.measurement());
                    bodyStorage.saveBodyData(dto.measurement());
                }
                case RecycleBinStorage.TYPE_DIET -> {
                    DeletedDietEntry dto = RecycleBinStorage.decode(item.payload(), DeletedDietEntry.class);
                    if (dto == null) {
                        return false;
                    }
                    dietStorage.addEntry(dto.toEntry());
                }
                default -> {
                    return false;
                }
            }
            storage.delete(id);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    public boolean purge(long id) {
        return storage.delete(id);
    }

    public void clear() {
        storage.clear();
    }

    private RecycleBinStorage.RecycleItem find(long id) {
        for (RecycleBinStorage.RecycleItem item : storage.list()) {
            if (item.id() == id) {
                return item;
            }
        }
        return null;
    }

    /**
     * 恢复成功后同步内存：只按快照的稳定身份（持久 uuid / clientId）判断是否已存在，
     * 同一天的其他来源会话保持原样；内存里已有同一身份时不重复添加，绝不按日期合并。
     */
    private void addRestoredToPlan(TrainingPlan plan, TrainingSession restored) {
        if (plan.findSessionByUuid(restored.getUuid()) != null
                || plan.findSessionByClientId(restored.getClientId()) != null) {
            return;
        }
        plan.addSession(restored);
    }
}
