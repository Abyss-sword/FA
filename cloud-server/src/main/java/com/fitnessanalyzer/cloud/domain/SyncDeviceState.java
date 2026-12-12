package com.fitnessanalyzer.cloud.domain;

import java.time.Instant;
import java.util.UUID;

/** Last successfully applied pull cursor for one device in one workspace. */
public record SyncDeviceState(
        UUID workspaceId,
        UUID deviceId,
        long lastAckSeq,
        Instant lastSyncAt) {
}
