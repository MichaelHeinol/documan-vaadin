package de.documan.repo;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Anmelde- und Änderungslog für die Historie. */
@Repository
public class HistoryRepository {

    /** Eine Anmeldung, ein Fehlversuch oder eine Abmeldung. */
    public record LoginEvent(long id, Instant at, String username, String outcome, String detail, String address,
            String agent) {
    }

    /** Eine Änderung. Bei Dokumenten nennt {@code field} das Feld, sonst ist es leer. */
    public record ChangeEvent(long id, Instant at, String username, String area, String action, Long objectId,
            String objectLabel, String field, String before, String after) {
    }

    /**
     * Auswahl für die Historie. Leere Texte heißen „alle“, {@code since} null „ohne Grenze“. {@code kind} ist bei
     * Anmeldungen das Ergebnis, bei Änderungen der Bereich.
     */
    public record Filter(String username, String kind, Instant since) {

        public static final Filter ALL = new Filter("", "", null);
    }

    private record Where(String sql, List<Object> params) {
    }

    private final JdbcClient jdbc;

    public HistoryRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void recordLogin(String username, String outcome, String detail, String address, String agent) {
        jdbc.sql("INSERT INTO login_event (username, outcome, detail, address, agent) VALUES (?, ?, ?, ?, ?)")
                .params(cut(username, 150), outcome, cut(detail, 200), cut(address, 64), cut(agent, 300)).update();
    }

    public void recordChange(String username, String area, String action, Long objectId, String objectLabel,
            String field, String before, String after) {
        jdbc.sql("""
                INSERT INTO change_event (username, area, action, object_id, object_label, field, before, after)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """)
                .params(cut(username, 150), area, cut(action, 40), objectId, cut(objectLabel, 400), cut(field, 60),
                        before, after)
                .update();
    }

    private static String cut(String text, int length) {
        String value = text == null ? "" : text;
        return value.length() > length ? value.substring(0, length) : value;
    }

    private static Where where(Filter filter, String kindColumn) {
        List<String> parts = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        if (!filter.username().isEmpty()) {
            parts.add("username = ?");
            params.add(filter.username());
        }
        if (!filter.kind().isEmpty()) {
            parts.add(kindColumn + " = ?");
            params.add(filter.kind());
        }
        if (filter.since() != null) {
            parts.add("at >= ?");
            params.add(Timestamp.from(filter.since()));
        }
        return new Where(parts.isEmpty() ? "" : " WHERE " + String.join(" AND ", parts), params);
    }

    public List<LoginEvent> logins(Filter filter, int limit, int offset) {
        Where where = where(filter, "outcome");
        List<Object> params = new ArrayList<>(where.params());
        params.add(limit);
        params.add(offset);
        return jdbc.sql("SELECT * FROM login_event" + where.sql() + " ORDER BY at DESC, id DESC LIMIT ? OFFSET ?")
                .params(params)
                .query((row, index) -> new LoginEvent(row.getLong("id"), Rows.instant(row, "at"),
                        row.getString("username"), row.getString("outcome"), row.getString("detail"),
                        row.getString("address"), row.getString("agent")))
                .list();
    }

    public long loginCount(Filter filter) {
        Where where = where(filter, "outcome");
        return jdbc.sql("SELECT count(*) FROM login_event" + where.sql()).params(where.params()).query(Long.class)
                .single();
    }

    public List<ChangeEvent> changes(Filter filter, int limit, int offset) {
        Where where = where(filter, "area");
        List<Object> params = new ArrayList<>(where.params());
        params.add(limit);
        params.add(offset);
        return jdbc.sql("SELECT * FROM change_event" + where.sql() + " ORDER BY at DESC, id DESC LIMIT ? OFFSET ?")
                .params(params).query(HistoryRepository::change).list();
    }

    private static ChangeEvent change(java.sql.ResultSet row, int index) throws java.sql.SQLException {
        return new ChangeEvent(row.getLong("id"), Rows.instant(row, "at"), row.getString("username"),
                row.getString("area"), row.getString("action"), Rows.nullableLong(row, "object_id"),
                row.getString("object_label"), row.getString("field"), row.getString("before"),
                row.getString("after"));
    }

    public long changeCount(Filter filter) {
        Where where = where(filter, "area");
        return jdbc.sql("SELECT count(*) FROM change_event" + where.sql()).params(where.params()).query(Long.class)
                .single();
    }

    /** Der Verlauf eines Objekts, das Neueste zuerst. */
    public List<ChangeEvent> changesOf(String area, long objectId, int limit) {
        return jdbc.sql("""
                SELECT * FROM change_event WHERE area = ? AND object_id = ? ORDER BY at DESC, id DESC LIMIT ?
                """).params(area, objectId, limit).query(HistoryRepository::change).list();
    }

    /** Alle Benutzernamen, die in der Historie vorkommen, für die Auswahl. */
    public List<String> usernames() {
        return jdbc.sql("""
                SELECT username FROM login_event UNION SELECT username FROM change_event ORDER BY 1
                """).query(String.class).list();
    }

    /** Löscht Einträge vor diesem Zeitpunkt und gibt ihre Zahl zurück. */
    public int purge(Instant before) {
        Timestamp limit = Timestamp.from(before);
        return jdbc.sql("DELETE FROM login_event WHERE at < ?").param(limit).update()
                + jdbc.sql("DELETE FROM change_event WHERE at < ?").param(limit).update();
    }
}
