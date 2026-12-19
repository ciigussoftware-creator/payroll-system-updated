package com.payroll.desktop.sync;

import java.util.List;

/**
 * Outcome of pushing the full employee batch to POST /api/sync/employees.
 * {@code syncedCodes} lists the employee codes the cloud accepted or updated, so a queued
 * deactivation can be cleared once the cloud has confirmed it (NV-03).
 */
public record EmployeeSyncPushResult(int accepted, int updated, int rejected, List<String> rejectedReasons,
                                     List<String> syncedCodes) {

    public EmployeeSyncPushResult(int accepted, int updated, int rejected, List<String> rejectedReasons) {
        this(accepted, updated, rejected, rejectedReasons, List.of());
    }

    public int synced() {
        return accepted + updated;
    }
}
