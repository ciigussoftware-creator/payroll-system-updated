package com.payroll.desktop.sync;

import java.time.LocalDate;
import java.util.List;

/**
 * Outcome of pushing the full OT authorization batch to POST /api/sync/ot-authorizations.
 * {@code deletedKeys} lists the deletes the cloud confirmed (OT-03), so the desktop can clear
 * them from its pending-deletion list.
 */
public record OtAuthorizationSyncPushResult(int accepted, int updated, int deleted, int rejected,
                                            List<String> rejectedReasons, List<DeletedKey> deletedKeys) {

    /** One confirmed cloud delete. */
    public record DeletedKey(String employeeCode, LocalDate authDate) {}

    public OtAuthorizationSyncPushResult(int accepted, int updated, int rejected, List<String> rejectedReasons) {
        this(accepted, updated, 0, rejected, rejectedReasons, List.of());
    }

    public int synced() {
        return accepted + updated + deleted;
    }
}
