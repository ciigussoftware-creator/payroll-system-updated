package com.payroll.desktop.sync;

import com.payroll.core.entity.Employee;
import com.payroll.core.entity.EmployeeCategory;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * An employee deleted on the desktop who still has to be deactivated in the cloud (NV-03).
 *
 * <p>The employee sync is a full push of the employees that exist locally, so a deleted employee
 * is simply never sent again and stays active, and paid, on the web. This row keeps a snapshot of
 * the employee so the next sync can send them once more with {@code isActive=false}. The cloud
 * updates every field it is sent, so the snapshot keeps the details unchanged; only the RFID card
 * is cleared, so the card can be given to another employee. The row is removed once the cloud
 * confirms the employee code. Desktop only: not part of the shared core entities.
 */
@Entity
@Table(name = "pending_employee_deactivations")
public class PendingEmployeeDeactivation {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "employee_code", nullable = false, unique = true)
    private String employeeCode;

    @Column(nullable = false)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private EmployeeCategory category;

    @Column(name = "gross_daily_salary", nullable = false, precision = 19, scale = 4)
    private BigDecimal grossDailySalary;

    @Column(name = "epf_employee_rate", nullable = false, precision = 5, scale = 4)
    private BigDecimal epfEmployeeRate;

    @Column(name = "epf_employer_rate", nullable = false, precision = 5, scale = 4)
    private BigDecimal epfEmployerRate;

    @Column(name = "etf_rate", nullable = false, precision = 5, scale = 4)
    private BigDecimal etfRate;

    @Column(name = "deleted_by", nullable = false)
    private String deletedBy;

    @Column(name = "deleted_at", nullable = false)
    private Instant deletedAt;

    public PendingEmployeeDeactivation() {}

    public static PendingEmployeeDeactivation of(Employee employee, String deletedBy, Instant deletedAt) {
        PendingEmployeeDeactivation p = new PendingEmployeeDeactivation();
        p.employeeCode = employee.getEmployeeCode();
        p.name = employee.getName();
        p.category = employee.getCategory();
        p.grossDailySalary = employee.getGrossDailySalary();
        p.epfEmployeeRate = employee.getEpfEmployeeRate();
        p.epfEmployerRate = employee.getEpfEmployerRate();
        p.etfRate = employee.getEtfRate();
        p.deletedBy = deletedBy;
        p.deletedAt = deletedAt;
        return p;
    }

    /** The employee as the cloud should store them: inactive, with no RFID card. Not persisted. */
    public Employee toInactiveEmployee() {
        Employee e = new Employee();
        e.setEmployeeCode(employeeCode);
        e.setName(name);
        e.setRfidCardId(null);
        e.setCategory(category);
        e.setGrossDailySalary(grossDailySalary);
        e.setEpfEmployeeRate(epfEmployeeRate);
        e.setEpfEmployerRate(epfEmployerRate);
        e.setEtfRate(etfRate);
        e.setActive(false);
        return e;
    }

    public Long getId() { return id; }
    public String getEmployeeCode() { return employeeCode; }
    public String getName() { return name; }
    public String getDeletedBy() { return deletedBy; }
    public Instant getDeletedAt() { return deletedAt; }
}
