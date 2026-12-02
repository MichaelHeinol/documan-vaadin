package de.documan.service;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import de.documan.config.LoginListener;
import de.documan.repo.HistoryRepository;

/** Beschriftungen und Auswahlen der Historie, gleich in beiden Oberflächen. */
public final class History {

    /** So viele Einträge zeigt eine Seite der Historie. */
    public static final int PAGE_SIZE = 100;
    /** So viele Einträge zeigt der Verlauf eines Dokuments. */
    public static final int DOCUMENT_ENTRIES = 50;
    public static final String CHANGES = "aenderungen";
    public static final String LOGINS = "anmeldungen";

    /** Zeiträume zur Auswahl, Schlüssel für die Adresse. */
    public static final Map<String, String> PERIODS = periods();
    public static final String DEFAULT_PERIOD = "30";

    /** Bereiche der Änderungen, Schlüssel wie in der Datenbank. */
    public static final Map<String, String> AREAS = Map.of(
            ChangeLog.DOCUMENT, "Dokumente",
            ChangeLog.MASTER, "Stammdaten",
            ChangeLog.USER, "Benutzer",
            ChangeLog.SETTINGS, "Einstellungen");
    /** Reihenfolge der Bereiche in der Auswahl. */
    public static final List<String> AREA_ORDER = List.of(ChangeLog.DOCUMENT, ChangeLog.MASTER, ChangeLog.USER,
            ChangeLog.SETTINGS);

    /** Ergebnisse der Anmeldungen. */
    public static final Map<String, String> OUTCOMES = outcomes();

    private History() {
    }

    private static Map<String, String> periods() {
        Map<String, String> periods = new LinkedHashMap<>();
        periods.put("1", "Heute und gestern");
        periods.put("7", "Letzte 7 Tage");
        periods.put("30", "Letzte 30 Tage");
        periods.put("365", "Letzte 12 Monate");
        return periods;
    }

    private static Map<String, String> outcomes() {
        Map<String, String> outcomes = new LinkedHashMap<>();
        outcomes.put(LoginListener.LOGIN, "Angemeldet");
        outcomes.put(LoginListener.FAILED, "Fehlgeschlagen");
        outcomes.put(LoginListener.LOGOUT, "Abgemeldet");
        return outcomes;
    }

    /** Der Beginn des gewählten Zeitraums. Unbekannte Werte gelten als „letzte 30 Tage“. */
    public static Instant since(String period, Instant now) {
        String key = PERIODS.containsKey(period) ? period : DEFAULT_PERIOD;
        return now.minus(Duration.ofDays(Long.parseLong(key)));
    }

    public static HistoryRepository.Filter filter(String username, String kind, String period, Instant now) {
        return new HistoryRepository.Filter(username == null ? "" : username.strip(), kind == null ? "" : kind,
                since(period, now));
    }

    public static String area(String area) {
        return AREAS.getOrDefault(area, area);
    }

    public static String outcome(String outcome) {
        return OUTCOMES.getOrDefault(outcome, outcome);
    }

    /** Browser und System in Kurzform, etwa „Firefox, Windows“. */
    public static String browser(String agent) {
        if (agent == null || agent.isBlank()) {
            return "";
        }
        String browser = agent.contains("Edg/") ? "Edge"
                : agent.contains("Firefox/") ? "Firefox"
                : agent.contains("Chrome/") ? "Chrome"
                : agent.contains("Safari/") ? "Safari"
                : "Browser";
        String system = agent.contains("Windows") ? "Windows"
                : agent.contains("Android") ? "Android"
                : agent.contains("iPhone") || agent.contains("iPad") ? "iOS"
                : agent.contains("Mac OS") ? "macOS"
                : agent.contains("Linux") ? "Linux"
                : "";
        return system.isEmpty() ? browser : browser + ", " + system;
    }

    /** Eine Änderung als ein Satz, etwa „Kategorie: Gesundheit → Finanzen“. */
    public static String describe(HistoryRepository.ChangeEvent event) {
        if (event.field().isEmpty()) {
            return event.action();
        }
        if (!event.action().equals("geändert")) {
            // Etwa „eingelesen (Hochgeladen): scan.pdf“.
            return event.action() + ": " + shorten(blank(event.after()));
        }
        return event.field() + ": " + shorten(blank(event.before())) + " → " + shorten(blank(event.after()));
    }

    private static String blank(String value) {
        return value == null || value.isEmpty() ? "–" : value;
    }

    private static String shorten(String value) {
        String single = value.replaceAll("\\s+", " ").strip();
        return single.length() > 120 ? single.substring(0, 120) + " …" : single;
    }
}
