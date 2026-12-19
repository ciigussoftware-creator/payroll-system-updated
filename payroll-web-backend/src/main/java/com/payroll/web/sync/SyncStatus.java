package com.payroll.web.sync;

public enum SyncStatus {
    ACCEPTED,
    UPDATED,
    NO_OP,
    /** OT authorization delete applied (or there was nothing left to delete). */
    DELETED,
    REJECTED
}
