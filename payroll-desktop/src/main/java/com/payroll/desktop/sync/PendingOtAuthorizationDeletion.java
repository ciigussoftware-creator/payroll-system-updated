package com.payroll.desktop.sync;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;
import java.time.LocalDate;

/**
 * A per-employee OT row that was deleted locally and still has to be deleted in the cloud (OT-03).
 * The cloud sync only upserts the rows it is sent, so a delete has to be sent explicitly. The
 * entry is removed once the cloud confirms the delete, or when the row is written again before
 * the next sync. Desktop only: not part of the shared core entities.
 */
@Entity
@Table(name = "pending_ot_authorization_deletions",
       uniqueConstraints = @UniqueConstraint(columnNames = {"employee_id", "auth_date"}))
public class PendingOtAuthorizationDeletion {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "employee_id", nullable = false)
    private Long employeeId;

    @Column(name = "auth_date", nullable = false)
    private LocalDate date;

    @Column(name = "deleted_by", nullable = false)
    private String deletedBy;

    @Column(name = "deleted_at", nullable = false)
    private Instant deletedAt;

    public PendingOtAuthorizationDeletion() {}

    public PendingOtAuthorizationDeletion(Long employeeId, LocalDate date, String deletedBy, Instant deletedAt) {
        this.employeeId = employeeId;
        this.date = date;
        this.deletedBy = deletedBy;
        this.deletedAt = deletedAt;
    }

    public Long getId() { return id; }
    public Long getEmployeeId() { return employeeId; }
    public LocalDate getDate() { return date; }
    public String getDeletedBy() { return deletedBy; }
    public Instant getDeletedAt() { return deletedAt; }
}
