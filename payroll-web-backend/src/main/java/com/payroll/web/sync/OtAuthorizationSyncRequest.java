package com.payroll.web.sync;

import java.time.Instant;
import java.time.LocalDate;

/**
 * One OT employee authorization pushed by the desktop. {@code deleted = true} asks the cloud to
 * remove the (employeeCode, authDate) row: since OT-03 the desktop deletes a row when an employee
 * is set back to the day's default. Desktops older than OT-03 never send the field, which then
 * reads as false.
 */
public record OtAuthorizationSyncRequest(
        String employeeCode,
        LocalDate authDate,
        boolean authorized,
        String setBy,
        Instant setAt,
        boolean deleted
) {
    public OtAuthorizationSyncRequest(String employeeCode, LocalDate authDate, boolean authorized,
                                      String setBy, Instant setAt) {
        this(employeeCode, authDate, authorized, setBy, setAt, false);
    }
}
