package application.cloud.api;

import java.util.List;

/** 备份历史分页。 */
public record CloudBackupPage(List<CloudBackupSummary> items, String nextCursor) {

    public CloudBackupPage {
        items = items == null ? List.of() : List.copyOf(items);
    }
}

