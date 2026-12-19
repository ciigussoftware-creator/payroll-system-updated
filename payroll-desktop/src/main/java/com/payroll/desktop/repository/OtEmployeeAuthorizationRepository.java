package com.payroll.desktop.repository;

import com.payroll.core.entity.OtEmployeeAuthorization;
import com.payroll.desktop.sync.PendingOtAuthorizationDeletion;
import org.hibernate.Session;
import org.hibernate.SessionFactory;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public class OtEmployeeAuthorizationRepository {

    private final SessionFactory sessionFactory;

    public OtEmployeeAuthorizationRepository(SessionFactory sessionFactory) {
        this.sessionFactory = sessionFactory;
    }

    public OtEmployeeAuthorization save(OtEmployeeAuthorization auth) {
        try (Session session = sessionFactory.openSession()) {
            session.beginTransaction();
            session.persist(auth);
            session.getTransaction().commit();
            return auth;
        }
    }

    public OtEmployeeAuthorization update(OtEmployeeAuthorization auth) {
        try (Session session = sessionFactory.openSession()) {
            session.beginTransaction();
            OtEmployeeAuthorization merged = session.merge(auth);
            session.getTransaction().commit();
            return merged;
        }
    }

    public Optional<OtEmployeeAuthorization> findByEmployeeAndDate(Long employeeId, LocalDate date) {
        try (Session session = sessionFactory.openSession()) {
            return session.createQuery(
                            "FROM OtEmployeeAuthorization WHERE employeeId = :eid AND date = :date",
                            OtEmployeeAuthorization.class)
                    .setParameter("eid", employeeId)
                    .setParameter("date", date)
                    .uniqueResultOptional();
        }
    }

    public List<OtEmployeeAuthorization> findAll() {
        try (Session session = sessionFactory.openSession()) {
            return session.createQuery("FROM OtEmployeeAuthorization", OtEmployeeAuthorization.class).list();
        }
    }

    public List<OtEmployeeAuthorization> findByDate(LocalDate date) {
        try (Session session = sessionFactory.openSession()) {
            return session.createQuery(
                            "FROM OtEmployeeAuthorization WHERE date = :date",
                            OtEmployeeAuthorization.class)
                    .setParameter("date", date)
                    .list();
        }
    }

    /**
     * Deletes the employee's row for the date (OT-03: the employee is back on the day's default)
     * and records a pending deletion, so the next sync deletes the cloud row too. No-op if there
     * is no row.
     *
     * @return true if a row was deleted
     */
    public boolean deleteAndQueueCloudDeletion(Long employeeId, LocalDate date, String deletedBy) {
        try (Session session = sessionFactory.openSession()) {
            session.beginTransaction();
            var row = session.createQuery(
                            "FROM OtEmployeeAuthorization WHERE employeeId = :eid AND date = :date",
                            OtEmployeeAuthorization.class)
                    .setParameter("eid", employeeId)
                    .setParameter("date", date)
                    .uniqueResultOptional();
            if (row.isEmpty()) {
                session.getTransaction().rollback();
                return false;
            }
            session.remove(row.get());
            boolean alreadyQueued = findPendingDeletion(session, employeeId, date).isPresent();
            if (!alreadyQueued) {
                session.persist(new PendingOtAuthorizationDeletion(employeeId, date, deletedBy, Instant.now()));
            }
            session.getTransaction().commit();
            return true;
        }
    }

    public List<PendingOtAuthorizationDeletion> findPendingDeletions() {
        try (Session session = sessionFactory.openSession()) {
            return session.createQuery("FROM PendingOtAuthorizationDeletion", PendingOtAuthorizationDeletion.class)
                    .list();
        }
    }

    /** Removes the pending deletion for (employee, date), if any: the cloud confirmed it, or the row was re-written. */
    public void clearPendingDeletion(Long employeeId, LocalDate date) {
        try (Session session = sessionFactory.openSession()) {
            session.beginTransaction();
            findPendingDeletion(session, employeeId, date).ifPresent(session::remove);
            session.getTransaction().commit();
        }
    }

    private static Optional<PendingOtAuthorizationDeletion> findPendingDeletion(Session session, Long employeeId,
                                                                               LocalDate date) {
        return session.createQuery(
                        "FROM PendingOtAuthorizationDeletion WHERE employeeId = :eid AND date = :date",
                        PendingOtAuthorizationDeletion.class)
                .setParameter("eid", employeeId)
                .setParameter("date", date)
                .uniqueResultOptional();
    }

    /** Writes the row; a pending cloud deletion for the same (employee, date) is cancelled. */
    public OtEmployeeAuthorization upsert(Long employeeId, LocalDate date,
                                          boolean authorized, String setBy) {
        clearPendingDeletion(employeeId, date);
        var existing = findByEmployeeAndDate(employeeId, date);
        if (existing.isPresent()) {
            OtEmployeeAuthorization auth = existing.get();
            auth.setAuthorized(authorized);
            auth.setSetBy(setBy);
            auth.setSetAt(Instant.now());
            return update(auth);
        } else {
            OtEmployeeAuthorization auth = new OtEmployeeAuthorization();
            auth.setEmployeeId(employeeId);
            auth.setDate(date);
            auth.setAuthorized(authorized);
            auth.setSetBy(setBy);
            auth.setSetAt(Instant.now());
            return save(auth);
        }
    }
}
