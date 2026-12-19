package com.payroll.desktop.sync;

import java.time.Instant;
import java.time.LocalDate;

/**
 * An {@link com.payroll.core.entity.OtEmployeeAuthorization} with its employeeId already
 * resolved to the cloud-facing employeeCode, so {@link CloudSyncClient} implementations
 * never need repository access of their own. {@code deleted = true} asks the cloud to remove
 * the row (OT-03); {@code authorized} is then ignored.
 */
public record OtAuthorizationRecord(
        String employeeCode,
        LocalDate authDate,
        boolean authorized,
        String setBy,
        Instant setAt,
        boolean deleted
) {
    public OtAuthorizationRecord(String employeeCode, LocalDate authDate, boolean authorized,
                                 String setBy, Instant setAt) {
        this(employeeCode, authDate, authorized, setBy, setAt, false);
    }

    public static OtAuthorizationRecord deletion(String employeeCode, LocalDate authDate,
                                                 String deletedBy, Instant deletedAt) {
        return new OtAuthorizationRecord(employeeCode, authDate, false, deletedBy, deletedAt, true);
    }
}
