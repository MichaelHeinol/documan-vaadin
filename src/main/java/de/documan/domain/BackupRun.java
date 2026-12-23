package de.documan.domain;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

/** Auftrag an den Worker und zugleich Verlauf. */
public record BackupRun(
        long id,
        RunKind kind,
        String origin,
        RunStatus status,
        String archive,
        boolean safetyBackup,
        Long size,
        Integer documents,
        Integer files,
        String message,
        String error,
        Instant queuedAt,
        Instant startedAt,
        Instant finishedAt) {

    public boolean isActive() {
        return status == RunStatus.QUEUED || status == RunStatus.RUNNING;
    }

    public boolean isQueued() {
        return status == RunStatus.QUEUED;
    }

    public boolean isMigration() {
        return kind == RunKind.EXPORT || kind == RunKind.IMPORT;
    }

    public boolean isFailed() {
        return status == RunStatus.FAILED;
    }

    public Instant shownAt() {
        return finishedAt != null ? finishedAt : queuedAt;
    }

    /**
     * Dauer als Text, leer wenn sie nicht feststeht. Nur für erfolgreiche Läufe: Nach einem Neustart zählt bei
     * unterbrochenen Läufen sonst auch die Zeit mit, in der DocuMan gar nicht lief.
     */
    public String duration() {
        return status == RunStatus.DONE ? durationText(startedAt, finishedAt) : "";
    }

    /**
     * Etwa „45 s“, „12 min 30 s“ oder „1 h 5 min“. Gerechnet wird mit vollen Sekunden, damit die Dauer zu den
     * angezeigten Zeiten passt.
     */
    public static String durationText(Instant from, Instant to) {
        if (from == null || to == null || to.isBefore(from)) {
            return "";
        }
        Duration duration = Duration.between(from.truncatedTo(ChronoUnit.SECONDS), to.truncatedTo(ChronoUnit.SECONDS));
        if (duration.toHours() > 0) {
            return duration.toHours() + " h " + duration.toMinutesPart() + " min";
        }
        if (duration.toMinutes() > 0) {
            return duration.toMinutes() + " min " + duration.toSecondsPart() + " s";
        }
        return duration.toSeconds() > 0 ? duration.toSeconds() + " s" : "unter 1 s";
    }

    public String detail() {
        if (!error.isEmpty()) {
            return error;
        }
        return message.isEmpty() ? archive : archive + " · " + message;
    }
}
