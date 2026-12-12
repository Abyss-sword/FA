package com.fitnessanalyzer.cloud.backup;

import java.io.InputStream;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 密文备份对象存储抽象。
 *
 * <p>调用方只提供服务端已解析出的 {@code workspaceId}/{@code backupId}/{@code chunkIndex}，
 * 不接受任何客户端路径。对象 key 由实现生成并入库，读取/删除时必须重新校验格式。</p>
 *
 * <p>3.5-A 只提供 {@link LocalFileBackupObjectStore}；后续可增加 S3 兼容实现
 * （bucket 内使用相同的 {@code <workspace>/<backup>/chunk-XXXXXX.bin} 前缀），
 * 服务层和 REST 契约无需变化。当前不引入 AWS SDK，也不采购对象存储服务。</p>
 */
public interface BackupObjectStore {

    /**
     * 流式写入一个分块，返回服务端生成的相对对象 key。
     *
     * @param maxBytes 最多允许写入的字节数，超出时抛出 {@link BackupStorageException} 且不留下对象
     */
    String put(UUID workspaceId, UUID backupId, int chunkIndex, InputStream source, long maxBytes);

    InputStream open(UUID workspaceId, UUID backupId, int chunkIndex);

    long size(UUID workspaceId, UUID backupId, int chunkIndex);

    boolean exists(UUID workspaceId, UUID backupId, int chunkIndex);

    void delete(UUID workspaceId, UUID backupId, int chunkIndex);

    /** 删除仅由服务端持久化的相对 key；非法格式直接拒绝。 */
    void deleteByKey(String objectKey);

    boolean existsByKey(String objectKey);

    /** 列出早于 cutoff 的候选对象（含遗留临时文件），用于孤立对象清理。 */
    List<StoredObject> listOlderThan(Instant cutoff);

    /** 删除根目录下合法的空 workspace/backup 目录，返回删除数量。 */
    int deleteEmptyDirectories();

    /** 服务端对象 key：{@code <workspaceUuid>/<backupUuid>/chunk-XXXXXX.bin}。 */
    String key(UUID workspaceId, UUID backupId, int chunkIndex);

    record StoredObject(String key, Instant lastModified, long size) {
    }
}
