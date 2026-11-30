package de.documan.repo;

import java.sql.Array;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Prüfaufträge für schon zugeordnete Dokumente und die Vorschläge der KI dazu.
 *
 * <p>Die Oberfläche fordert die Prüfung an, der Worker trägt die Vorschläge ein. Geändert wird am Dokument erst,
 * wenn jemand einzelne Vorschläge bestätigt. Danach oder beim Verwerfen verschwindet die Zeile.
 */
@Repository
public class ReviewRepository {

    /** Wahr, wenn die geprüfte Zeile r mindestens einen Vorschlag enthält. */
    public static final String HAS_PROPOSALS = "(r.correspondent_id IS NOT NULL OR r.correspondent_name <> '' "
            + "OR r.document_type_id IS NOT NULL OR r.category_id IS NOT NULL OR r.document_date IS NOT NULL "
            + "OR cardinality(r.tag_ids) > 0)";

    /** Die Vorschläge zu einem Dokument. Ein fehlender Wert heißt: keine Änderung vorgeschlagen. */
    public record Proposal(Long correspondentId, String correspondentName, Long typeId, Long categoryId,
            LocalDate date, Set<Long> tagIds) {

        public static final Proposal NONE = new Proposal(null, "", null, null, null, Set.of());

        public boolean isEmpty() {
            return correspondentId == null && correspondentName.isEmpty() && typeId == null && categoryId == null
                    && date == null && tagIds.isEmpty();
        }
    }

    /** Ein Prüfauftrag. {@code checkedAt} fehlt, solange der Worker noch nicht geprüft hat. */
    public record Review(long documentId, Instant requestedAt, String requestedBy, Instant checkedAt,
            Proposal proposal, String note) {

        public boolean checked() {
            return checkedAt != null;
        }
    }

    /** Stand der Prüfung eines Dokuments für die Oberfläche. */
    public enum State {
        /** Keine Prüfung angefordert. */
        NONE,
        /** Angefordert, der Worker ist noch nicht dran. */
        WAITING,
        /** Der Worker prüft gerade. */
        RUNNING,
        /** Geprüft, das Ergebnis liegt vor. */
        CHECKED
    }

    private final JdbcClient jdbc;

    public ReviewRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Fordert die Prüfung an. Nur fertig verarbeitete Dokumente zählen, frühere Vorschläge verfallen. Gibt die Zahl
     * der angeforderten Dokumente zurück.
     */
    public int request(Collection<Long> ids, String user) {
        if (ids.isEmpty()) {
            return 0;
        }
        return jdbc.sql("""
                INSERT INTO document_review (document_id, requested_by)
                SELECT id, ? FROM document WHERE id = ANY(?) AND status = 'done'
                ON CONFLICT (document_id) DO UPDATE SET requested_at = now(), requested_by = EXCLUDED.requested_by,
                    checked_at = NULL, correspondent_id = NULL, correspondent_name = '', document_type_id = NULL,
                    category_id = NULL, document_date = NULL, tag_ids = '{}', note = '', attempts = 0
                """).params(user, ids.toArray(Long[]::new)).update();
    }

    /** Das Sprachmodell ist bei dieser Prüfung ausgefallen. Gibt die Zahl der Fehlversuche zurück. */
    public int failed(long id) {
        return jdbc.sql("UPDATE document_review SET attempts = attempts + 1 WHERE document_id = ? RETURNING attempts")
                .param(id).query(Integer.class).optional().orElse(0);
    }

    /** Das nächste Dokument, das auf seine Prüfung wartet, das am längsten wartende zuerst. */
    public Optional<Long> next() {
        return jdbc.sql("""
                SELECT r.document_id FROM document_review r JOIN document d ON d.id = r.document_id
                WHERE r.checked_at IS NULL AND d.status = 'done'
                ORDER BY r.requested_at, r.document_id LIMIT 1
                """).query(Long.class).optional();
    }

    /** Trägt das Ergebnis ein. Wurde die Prüfung inzwischen verworfen, bleibt es dabei. */
    public void store(long id, Proposal proposal, String note) {
        jdbc.sql("""
                UPDATE document_review SET checked_at = now(), correspondent_id = ?, correspondent_name = ?,
                    document_type_id = ?, category_id = ?, document_date = ?, tag_ids = ?, note = ?
                WHERE document_id = ?
                """)
                .params(proposal.correspondentId(), proposal.correspondentName(), proposal.typeId(),
                        proposal.categoryId(), proposal.date(), proposal.tagIds().toArray(Long[]::new),
                        note.length() > 1000 ? note.substring(0, 1000) : note, id)
                .update();
    }

    public Optional<Review> find(long id) {
        return jdbc.sql("SELECT * FROM document_review WHERE document_id = ?").param(id)
                .query((row, index) -> new Review(row.getLong("document_id"),
                        row.getTimestamp("requested_at").toInstant(), row.getString("requested_by"),
                        row.getTimestamp("checked_at") == null ? null : row.getTimestamp("checked_at").toInstant(),
                        new Proposal(Rows.nullableLong(row, "correspondent_id"), row.getString("correspondent_name"),
                                Rows.nullableLong(row, "document_type_id"), Rows.nullableLong(row, "category_id"),
                                row.getObject("document_date", LocalDate.class), ids(row.getArray("tag_ids"))),
                        row.getString("note")))
                .optional();
    }

    private static Set<Long> ids(Array array) throws SQLException {
        Set<Long> ids = new LinkedHashSet<>();
        if (array != null) {
            Arrays.stream((Object[]) array.getArray()).map(value -> ((Number) value).longValue()).forEach(ids::add);
        }
        return ids;
    }

    public State state(long id) {
        return jdbc.sql("""
                SELECT CASE WHEN r.checked_at IS NOT NULL THEN 'CHECKED'
                            WHEN (SELECT current_document_id FROM ai_status WHERE id = 1) = r.document_id THEN 'RUNNING'
                            ELSE 'WAITING' END
                FROM document_review r WHERE r.document_id = ?
                """).param(id).query(String.class).optional().map(State::valueOf).orElse(State.NONE);
    }

    /** Die Dokumente aus der Auswahl, deren Prüfung noch aussteht oder deren Vorschläge offen sind. */
    public Set<Long> open(Collection<Long> ids) {
        if (ids.isEmpty()) {
            return Set.of();
        }
        return Set.copyOf(jdbc.sql("SELECT r.document_id FROM document_review r WHERE r.document_id = ANY(?) AND "
                + "(r.checked_at IS NULL OR " + HAS_PROPOSALS + ")")
                .param(ids.toArray(Long[]::new)).query(Long.class).list());
    }

    /** Wie viele Dokumente auf ihre Prüfung warten. */
    public long waiting() {
        return jdbc.sql("""
                SELECT count(*) FROM document_review r JOIN document d ON d.id = r.document_id
                WHERE r.checked_at IS NULL AND d.status = 'done'
                """).query(Long.class).single();
    }

    /** Wie viele geprüfte Dokumente offene Vorschläge haben. */
    public long withProposals() {
        return jdbc.sql("SELECT count(*) FROM document_review r WHERE r.checked_at IS NOT NULL AND " + HAS_PROPOSALS)
                .query(Long.class).single();
    }

    /** Das nächste geprüfte Dokument mit offenen Vorschlägen, ausgenommen das angegebene. */
    public Optional<Long> nextWithProposals(long exceptId) {
        return jdbc.sql("SELECT r.document_id FROM document_review r WHERE r.checked_at IS NOT NULL AND "
                + HAS_PROPOSALS + " AND r.document_id <> ? ORDER BY r.checked_at, r.document_id LIMIT 1")
                .param(exceptId).query(Long.class).optional();
    }

    /** Verwirft die Prüfung samt ihren Vorschlägen. */
    public void discard(Collection<Long> ids) {
        if (!ids.isEmpty()) {
            jdbc.sql("DELETE FROM document_review WHERE document_id = ANY(?)").param(ids.toArray(Long[]::new))
                    .update();
        }
    }

    public void discard(long id) {
        discard(List.of(id));
    }
}
