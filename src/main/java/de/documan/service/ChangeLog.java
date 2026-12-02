package de.documan.service;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import de.documan.repo.HistoryRepository;

/**
 * Schreibt das Änderungslog. Wer geändert hat, kommt aus der Anmeldung. Ohne angemeldeten Benutzer, etwa im
 * Worker beim Einlesen, steht „System“ da.
 *
 * <p>Ein Fehler beim Protokollieren darf die eigentliche Änderung nie verhindern.
 */
@Service
public class ChangeLog {

    public static final String DOCUMENT = "document";
    public static final String MASTER = "master";
    public static final String USER = "user";
    public static final String SETTINGS = "settings";
    public static final String SYSTEM = "System";
    /** So lange bleiben Anmeldungen und Änderungen in der Historie. */
    public static final Duration RETENTION = Duration.ofDays(365);

    private static final Logger log = LoggerFactory.getLogger(ChangeLog.class);

    private final HistoryRepository history;

    public ChangeLog(HistoryRepository history) {
        this.history = history;
    }

    /** Der angemeldete Benutzer oder „System“. */
    public static String actor() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || authentication instanceof AnonymousAuthenticationToken) {
            return SYSTEM;
        }
        return authentication.getName();
    }

    /** Eine Aktion ohne einzelne Felder, etwa „Tag angelegt“. */
    public void record(String area, String action, Long objectId, String label) {
        record(area, action, objectId, label, "", "", "");
    }

    /** Eine Änderung eines Felds. Bleibt der Wert gleich, wird nichts geschrieben. */
    public void record(String area, String action, Long objectId, String label, String field, String before,
            String after) {
        write(actor(), area, action, objectId, label, field, before, after);
    }

    /**
     * Wie record, aber ohne Anmeldung zählt {@code username} als Urheber, etwa wer sein Passwort über einen Link
     * neu setzt oder sich registriert.
     */
    public void recordBy(String username, String area, String action, Long objectId, String label) {
        recordBy(username, area, action, objectId, label, "", "", "");
    }

    public void recordBy(String username, String area, String action, Long objectId, String label, String field,
            String before, String after) {
        String actor = actor();
        write(actor.equals(SYSTEM) ? username : actor, area, action, objectId, label, field, before, after);
    }

    private void write(String actor, String area, String action, Long objectId, String label, String field,
            String before, String after) {
        if (!field.isEmpty() && Objects.equals(before, after)) {
            return;
        }
        try {
            history.recordChange(actor, area, action, objectId, label, field, before == null ? "" : before,
                    after == null ? "" : after);
        } catch (RuntimeException error) {
            log.warn("Änderung ließ sich nicht protokollieren: {}", error.toString());
        }
    }

    public void login(String username, String outcome, String detail, String address, String agent) {
        try {
            history.recordLogin(username, outcome, detail, address, agent);
        } catch (RuntimeException error) {
            log.warn("Anmeldung ließ sich nicht protokollieren: {}", error.toString());
        }
    }

    /** Löscht, was älter als 12 Monate ist. Läuft im Worker. */
    public int purge(Instant now) {
        return history.purge(now.minus(RETENTION));
    }
}
