package application.backup;

/** 备份/恢复进度回调；实现方不得在回调里做长时间阻塞。 */
public interface BackupProgressListener {

    BackupProgressListener NOOP = new BackupProgressListener() {
        @Override
        public void onStage(BackupStage stage, String detail) {
        }

        @Override
        public void onProgress(long completed, long total) {
        }
    };

    void onStage(BackupStage stage, String detail);

    void onProgress(long completed, long total);
}

