package de.documan.repo;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import de.documan.domain.AppUser;
import de.documan.service.ChangeLog;

/** Benutzerkonten. Anlegen, Ändern und Löschen landen im Änderungslog, Passwörter nur als Vorgang. */
@Repository
public class UserRepository {

    private final JdbcClient jdbc;
    private final ChangeLog changes;

    public UserRepository(JdbcClient jdbc, ChangeLog changes) {
        this.jdbc = jdbc;
        this.changes = changes;
    }

    private static String label(String username) {
        return "Benutzer „" + username + "“";
    }

    private static String yesNo(boolean value) {
        return value ? "ja" : "nein";
    }

    private static String text(String value) {
        return value == null ? "" : value;
    }

    private static AppUser map(ResultSet row) throws SQLException {
        return new AppUser(row.getLong("id"), row.getString("username"), row.getString("email"),
                row.getString("password_hash"), row.getBoolean("superuser"), row.getBoolean("active"),
                Rows.instant(row, "created"), Rows.instant(row, "last_login"), row.getString("first_name"),
                row.getString("last_name"), Rows.instant(row, "pending_since"));
    }

    public List<AppUser> all() {
        return jdbc.sql("SELECT * FROM app_user ORDER BY username").query((row, index) -> map(row)).list();
    }

    public Optional<AppUser> find(long id) {
        return jdbc.sql("SELECT * FROM app_user WHERE id = ?").param(id).query((row, index) -> map(row)).optional();
    }

    public Optional<AppUser> findByUsername(String username) {
        return jdbc.sql("SELECT * FROM app_user WHERE username = ?")
                .param(username).query((row, index) -> map(row)).optional();
    }

    public boolean isEmpty() {
        return jdbc.sql("SELECT count(*) FROM app_user").query(Long.class).single() == 0;
    }

    public long countActiveAdminsExcept(long id) {
        return jdbc.sql("SELECT count(*) FROM app_user WHERE superuser AND active AND id <> ?")
                .param(id).query(Long.class).single();
    }

    public long insert(String username, String passwordHash, boolean superuser, boolean active, String email) {
        long id = jdbc.sql("""
                INSERT INTO app_user (username, password_hash, superuser, active, email) VALUES (?, ?, ?, ?, ?) RETURNING id
                """)
                .params(username, passwordHash, superuser, active, email)
                .query(Long.class).single();
        changes.record(ChangeLog.USER, superuser ? "als Administrator angelegt" : "angelegt", id, label(username));
        return id;
    }

    /** Noch inaktiv: Erst der Link aus der Bestätigungsmail schaltet das Konto frei. */
    public long insertPending(String username, String passwordHash, String email, String firstName, String lastName) {
        long id = jdbc.sql("""
                INSERT INTO app_user (username, password_hash, superuser, active, email, first_name, last_name, pending_since)
                VALUES (?, ?, false, false, ?, ?, ?, now()) RETURNING id
                """)
                .params(username, passwordHash, email, firstName, lastName)
                .query(Long.class).single();
        changes.recordBy(username, ChangeLog.USER, "registriert", id, label(username));
        return id;
    }

    /** Aktive Konten zu einer Adresse. Wartende Registrierungen haben noch kein Passwort. */
    public List<AppUser> activeByEmail(String email) {
        return jdbc.sql("SELECT * FROM app_user WHERE lower(email) = lower(?) AND active AND pending_since IS NULL")
                .param(email.strip()).query((row, index) -> map(row)).list();
    }

    public boolean emailInUse(String email) {
        return jdbc.sql("SELECT count(*) FROM app_user WHERE lower(email) = lower(?)")
                .param(email).query(Long.class).single() > 0;
    }

    public void confirmPending(long id) {
        jdbc.sql("UPDATE app_user SET active = true, pending_since = NULL WHERE id = ?").param(id).update();
        find(id).ifPresent(user -> changes.recordBy(user.username(), ChangeLog.USER, "Registrierung bestätigt", id,
                label(user.username())));
    }

    /** Macht Name und Adresse nicht bestätigter Registrierungen wieder frei. */
    public void deleteExpiredPending(Instant before) {
        jdbc.sql("DELETE FROM app_user WHERE pending_since < ? AND NOT active").param(Timestamp.from(before)).update();
    }

    /** Schaltet ein Superuser ein wartendes Konto frei, ist die Bestätigung erledigt. */
    public void update(long id, String username, boolean superuser, boolean active, String email) {
        Optional<AppUser> before = find(id);
        jdbc.sql("""
                UPDATE app_user SET username = ?, superuser = ?, active = ?, email = ?,
                    pending_since = CASE WHEN ? THEN NULL ELSE pending_since END
                WHERE id = ?
                """)
                .params(username, superuser, active, email, active, id).update();
        // Fragen an die Dokumente hängen am Benutzernamen.
        before.ifPresent(old -> jdbc.sql("UPDATE question SET username = ? WHERE username = ?")
                .params(username, old.username()).update());
        before.ifPresent(old -> {
            String label = label(username);
            changes.record(ChangeLog.USER, "geändert", id, label, "Benutzername", old.username(), username);
            changes.record(ChangeLog.USER, "geändert", id, label, "Administrator", yesNo(old.superuser()),
                    yesNo(superuser));
            changes.record(ChangeLog.USER, "geändert", id, label, "Aktiv", yesNo(old.active()), yesNo(active));
            changes.record(ChangeLog.USER, "geändert", id, label, "E-Mail", text(old.email()), text(email));
        });
    }

    /** Wie DocuMan für einen Benutzer aussieht. */
    public record Appearance(String look, String mode) {

        public static final Appearance DEFAULT = new Appearance("standard", "auto");
    }

    public Appearance appearance(String username) {
        return jdbc.sql("SELECT look, mode FROM app_user WHERE username = ?").param(username)
                .query((row, index) -> new Appearance(row.getString("look"), row.getString("mode")))
                .optional().orElse(Appearance.DEFAULT);
    }

    public void setAppearance(long id, String look, String mode) {
        jdbc.sql("UPDATE app_user SET look = ?, mode = ? WHERE id = ?").params(look, mode, id).update();
    }

    public void setNames(long id, String firstName, String lastName) {
        Optional<AppUser> before = find(id);
        jdbc.sql("UPDATE app_user SET first_name = ?, last_name = ? WHERE id = ?")
                .params(firstName, lastName, id).update();
        before.ifPresent(old -> {
            changes.record(ChangeLog.USER, "geändert", id, label(old.username()), "Vorname", text(old.firstName()),
                    text(firstName));
            changes.record(ChangeLog.USER, "geändert", id, label(old.username()), "Nachname", text(old.lastName()),
                    text(lastName));
        });
    }

    public void setEmail(long id, String email) {
        Optional<AppUser> before = find(id);
        jdbc.sql("UPDATE app_user SET email = ? WHERE id = ?").params(email, id).update();
        before.ifPresent(old -> changes.recordBy(old.username(), ChangeLog.USER, "geändert", id,
                label(old.username()), "E-Mail", text(old.email()), text(email)));
    }

    /** Das Passwort selbst kommt nie ins Log, nur dass es geändert wurde. */
    public void setPassword(long id, String passwordHash) {
        jdbc.sql("UPDATE app_user SET password_hash = ? WHERE id = ?").params(passwordHash, id).update();
        find(id).ifPresent(user -> changes.recordBy(user.username(), ChangeLog.USER, "Passwort geändert", id,
                label(user.username())));
    }

    public void touchLogin(String username) {
        jdbc.sql("UPDATE app_user SET last_login = now() WHERE username = ?").param(username).update();
    }

    public void delete(long id) {
        Optional<AppUser> before = find(id);
        jdbc.sql("DELETE FROM app_user WHERE id = ?").param(id).update();
        before.ifPresent(old -> jdbc.sql("DELETE FROM question WHERE username = ?").param(old.username()).update());
        before.ifPresent(old -> changes.record(ChangeLog.USER, "gelöscht", id, label(old.username())));
    }
}
