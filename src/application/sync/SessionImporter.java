package application.sync;

import application.analysis.core.UnifiedAnalysisService;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import storage.StorageException;
import storage.TrainingSessionStorage;

/**
 * 把服务端拉到的 SESSION 密文解密并导入本地 SQLite（契约 §3.3/§6）。
 *
 * <p>导入规则：</p>
 * <ol>
 *   <li>本地没有该 sessionUuid → 正常导入，保留 sessionUuid、clientId、来源日程
 *       (workoutUuid/sourcePlannedDate/prescriptionRevision) 与全部组级证据；</li>
 *   <li>本地已有且导入收据记录的 payload 哈希相同 → 幂等跳过；</li>
 *   <li>本地已有但哈希不同 → 保留双方：原记录不动，新记录以
 *       {@code UUID.nameUUIDFromBytes("FA-SYNC-CONFLICT|" + sessionUuid + "|" + sha256(payload))}
 *       派生 UUID 导入，并写 {@code sync_conflict} 日志。</li>
 * </ol>
 *
 * <p><strong>冲突副本的本地身份限制：</strong>training_session.client_id / training_set.uuid
 * 在 schema 上有全局唯一索引，因此派生副本无法复用原 clientId/setUuid；副本使用由派生 UUID
 * 确定性派生的本地 clientId/setUuid，重量/次数/RPE/RIR/完成时间/热身/失败/休息秒数等证据值
 * 全部保留，原始记录仍保留原始身份。这是为了“两边都留”且不破坏数据库唯一约束的取舍。</p>
 */
public final class SessionImporter {

    /** 按 keyVersion 提供历史同步密钥（轮换后仍可解开旧记录）。 */
    @FunctionalInterface
    public interface KeyProvider {
        byte[] keyForVersion(int keyVersion);
    }

    /** 单条记录导入结果。 */
    public record ImportResult(boolean imported, boolean skipped, boolean conflict,
                               String sessionUuid, String localUuid) {
    }

    private final TrainingSessionStorage storage;
    private final KeyProvider keyProvider;
    private final SyncConflictStore conflicts;
    private final Clock clock;

    public SessionImporter(TrainingSessionStorage storage, KeyProvider keyProvider,
                           SyncConflictStore conflicts) {
        this(storage, keyProvider, conflicts, Clock.systemUTC());
    }

    public SessionImporter(TrainingSessionStorage storage, KeyProvider keyProvider,
                           SyncConflictStore conflicts, Clock clock) {
        if (storage == null || keyProvider == null || conflicts == null) {
            throw new SyncException(SyncException.Code.INVALID_ARGUMENT, "导入器依赖不能为空");
        }
        this.storage = storage;
        this.keyProvider = keyProvider;
        this.conflicts = conflicts;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    /**
     * 导入一条 SESSION 记录。
     *
     * @param workspaceId 云端工作区 UUID（冲突日志作用域）
     * @param serverSeq   服务端 server_seq（冲突/审计指针）
     * @param entityType  服务端 entity_type
     * @param entityId    服务端 entity_id（SESSION 时必须等于明文 sessionUuid）
     * @param revision    服务端记录 revision
     * @param deleted     墓碑标记；SESSION 在 Lite 内不可变，墓碑直接跳过
     * @param payload     服务端 opaque payload
     * @param sha256      服务端 content_sha256；为空时按 payload 计算
     */
    public ImportResult importSession(String workspaceId, long serverSeq, String entityType,
                                      String entityId, int revision, boolean deleted,
                                      String payload, String sha256) {
        if (!SyncScheduleRecord.ENTITY_TYPE_SESSION.equals(entityType)) {
            return new ImportResult(false, true, false, entityId, null);
        }
        if (deleted) {
            return new ImportResult(false, true, false, entityId, null);
        }
        int keyVersion = SyncEnvelopeCodec.keyVersionOf(payload);
        byte[] syncKey = keyProvider.keyForVersion(keyVersion);
        if (syncKey == null || syncKey.length != 32) {
            throw new SyncException(SyncException.Code.KEY_UNAVAILABLE,
                    "缺少同步密钥版本 v" + keyVersion);
        }
        byte[] plaintext;
        try {
            plaintext = SyncEnvelopeCodec.openRecord(payload, syncKey, workspaceId, entityType,
                    entityId, revision);
        } finally {
            SyncKeyDerivation.wipe(syncKey);
        }
        SyncSessionRecord record;
        String remoteSha;
        try {
            record = SyncSessionRecord.fromPlaintextJson(new String(plaintext,
                    StandardCharsets.UTF_8));
            remoteSha = sha256 == null || sha256.isBlank()
                    ? SyncEnvelopeCodec.sha256Hex(payload) : sha256.trim();
        } finally {
            SyncKeyDerivation.wipe(plaintext);
        }
        if (!entityId.equals(record.sessionUuid())) {
            throw new SyncException(SyncException.Code.INVALID_RECORD,
                    "SESSION entityId 与明文 sessionUuid 不一致");
        }

        TrainingSessionStorage.SyncReceipt receipt = storage.findSyncReceipt(entityId, revision);
        if (receipt != null) {
            if (sameHash(receipt.payloadHash(), remoteSha)) {
                return new ImportResult(false, true, false, entityId, null);
            }
            return importConflict(workspaceId, serverSeq, record, remoteSha, receipt.payloadHash());
        }
        if (storage.findSessionIdByUuid(entityId) > 0) {
            return importConflict(workspaceId, serverSeq, record, remoteSha, null);
        }
        return importNormal(workspaceId, record, remoteSha);
    }

    private ImportResult importNormal(String workspaceId, SyncSessionRecord record,
                                      String remoteSha) {
        TrainingPlan plan = new TrainingPlan(record.planName());
        TrainingSession session = toSession(record, record.sessionUuid(), record.clientId(),
                false);
        TrainingSessionStorage.StrictWriteResult written;
        try {
            written = storage.saveSessionStrict(plan, session);
        } catch (StorageException e) {
            // 并发/唯一索引冲突：若本地已有同 UUID，按冲突处理；否则保留原始错误。
            if (storage.findSessionIdByUuid(record.sessionUuid()) > 0) {
                return importConflict(workspaceId, 0, record, remoteSha, null);
            }
            throw new SyncException(SyncException.Code.INTERNAL, "导入训练会话失败", e);
        }
        storage.saveReceiptIfAbsent(new TrainingSessionStorage.SyncReceipt(
                record.sessionUuid(), 1, remoteSha, written.sessionId(), record.planName(),
                Instant.now(clock).toString()));
        UnifiedAnalysisService.invalidateCache();
        return new ImportResult(true, false, false, record.sessionUuid(), record.sessionUuid());
    }

    private ImportResult importConflict(String workspaceId, long serverSeq, SyncSessionRecord record,
                                        String remoteSha, String existingSha) {
        String derived = UUID.nameUUIDFromBytes(("FA-SYNC-CONFLICT|" + record.sessionUuid()
                + "|" + remoteSha).getBytes(StandardCharsets.UTF_8)).toString();
        boolean created = false;
        if (storage.findSessionIdByUuid(derived) <= 0) {
            TrainingPlan plan = new TrainingPlan(record.planName());
            TrainingSession copy = toSession(record, derived, derived, true);
            try {
                storage.saveSessionStrict(plan, copy);
                created = true;
            } catch (StorageException e) {
                if (storage.findSessionIdByUuid(derived) <= 0) {
                    throw new SyncException(SyncException.Code.INTERNAL, "导入同步冲突副本失败", e);
                }
            }
        }
        conflicts.record(workspaceId == null || workspaceId.isBlank() ? "" : workspaceId,
                SyncConflictStore.ENTITY_SESSION, record.sessionUuid(), derived,
                serverSeq <= 0 ? null : serverSeq, remoteSha, existingSha,
                existingSha == null ? SyncConflictStore.REASON_LOCAL_EXISTS_WITHOUT_RECEIPT
                        : SyncConflictStore.REASON_SESSION_CONTENT_MISMATCH,
                Instant.now(clock).toString());
        UnifiedAnalysisService.invalidateCache();
        return new ImportResult(created, false, true, record.sessionUuid(), derived);
    }

    private TrainingSession toSession(SyncSessionRecord record, String sessionUuid,
                                      String clientId, boolean conflictCopy) {
        TrainingSession session = new TrainingSession(record.sessionDate(),
                record.title() == null ? "" : record.title());
        session.setUuid(sessionUuid);
        session.setClientId(clientId == null || clientId.isBlank() ? sessionUuid : clientId);
        session.setStatus(TrainingSession.STATUS_COMPLETED);
        session.setLocalStartedAt(record.startedAt());
        session.setEndedAt(record.endedAt());
        session.setZoneId(record.zoneId());
        session.setRevision(1);
        session.setSourceWorkoutUuid(record.workoutUuid());
        session.setSourcePrescriptionRevision(record.prescriptionRevision());
        session.setSourcePlannedDate(record.sourcePlannedDate());
        int exerciseIndex = 0;
        for (SyncSessionRecord.Exercise exercise : record.exercises()) {
            List<TrainingSet> sets = new ArrayList<>();
            int setIndex = 0;
            for (SyncSessionRecord.Set set : exercise.sets()) {
                setIndex++;
                if (set.reps() <= 0) {
                    continue;
                }
                TrainingSet local = new TrainingSet(set.weightKg(), set.reps());
                if (conflictCopy) {
                    local.setUuid(deterministicUuid("FA-SYNC-CONFLICT-SET|" + sessionUuid + "|"
                            + exerciseIndex + "|" + setIndex));
                    local.setClientId("conflict:" + sessionUuid + ":" + exerciseIndex + ":"
                            + setIndex + (set.clientId() == null ? "" : ":" + set.clientId()));
                } else {
                    local.setUuid(set.setUuid());
                    local.setClientId(set.clientId());
                }
                local.setRevision(set.revision());
                local.setCompletedAt(set.completedAt());
                local.setRpe(set.rpe());
                local.setRir(set.rir());
                local.setWarmup(set.warmup());
                local.setFailed(set.failed());
                local.setRestSeconds(set.restSeconds());
                local.setState(set.completed() ? TrainingSet.STATE_COMPLETED
                        : TrainingSet.STATE_PLANNED);
                sets.add(local);
            }
            exerciseIndex++;
            if (sets.isEmpty()) {
                continue;
            }
            Exercise exerciseModel = new Exercise(exercise.name(), MuscleGroup.OTHERS,
                    ExerciseType.BODYWEIGHT);
            TrainingRecord trainingRecord = new TrainingRecord(exerciseModel, sets, 0.0, 0.0);
            if (conflictCopy) {
                trainingRecord.setUuid(deterministicUuid("FA-SYNC-CONFLICT-RECORD|" + sessionUuid
                        + "|" + exerciseIndex));
            }
            session.addRecord(trainingRecord);
        }
        return session;
    }

    private static String deterministicUuid(String seed) {
        return UUID.nameUUIDFromBytes(seed.getBytes(StandardCharsets.UTF_8)).toString();
    }

    private static boolean sameHash(String left, String right) {
        return left != null && right != null && left.equalsIgnoreCase(right);
    }

    /** 供测试/诊断：本地某 UUID 是否存在。 */
    public boolean localExists(String sessionUuid) {
        return storage.findSessionIdByUuid(sessionUuid) > 0;
    }

    static LocalDate parseDateOrNull(String value) {
        try {
            return value == null || value.isBlank() ? null : LocalDate.parse(value);
        } catch (RuntimeException e) {
            return null;
        }
    }
}