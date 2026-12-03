package de.documan.repo;

import java.util.Collection;
import java.util.Optional;
import java.util.Set;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Dokumente, deren Seiten die KI selbst liest, weil die Texterkennung gescheitert ist.
 *
 * <p>Solange die KI liest, bleibt das Dokument fehlgeschlagen. Findet sie Text, wird es wie ein verarbeitetes
 * Dokument gespeichert und als „Text von der KI gelesen“ markiert.
 */
@Repository
public class VisionRepository {

    /** Stand für die Oberfläche. {@code ocrProblem} nennt, woran die Texterkennung scheiterte. */
    public record State(boolean pending, boolean running, boolean textByAi, String ocrProblem) {

        public static final State NONE = new State(false, false, false, "");
    }

    private final JdbcClient jdbc;

    public VisionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Nach gescheiterter Texterkennung: Die KI soll lesen. */
    public void requestAfterOcr(long id, String problem) {
        jdbc.sql("UPDATE document SET vision_pending = true, vision_attempts = 0, ocr_problem = ? WHERE id = ?")
                .params(problem, id).update();
    }

    /**
     * Von Hand angefordert, nur für fehlgeschlagene Dokumente ohne Text. Der bisherige Fehler bleibt als Grund
     * stehen. Gibt die Zahl der Dokumente zurück, die jetzt warten.
     */
    public int request(Collection<Long> ids) {
        if (ids.isEmpty()) {
            return 0;
        }
        return jdbc.sql("""
                UPDATE document SET vision_pending = true, vision_attempts = 0,
                    ocr_problem = CASE WHEN ocr_problem = '' THEN error ELSE ocr_problem END
                WHERE id = ANY(?) AND status = 'failed' AND content = ''
                """).param(ids.toArray(Long[]::new)).update();
    }

    /** Das nächste Dokument, dessen Seiten die KI lesen soll. */
    public Optional<Long> next() {
        return jdbc.sql("SELECT id FROM document WHERE vision_pending AND status = 'failed' ORDER BY id LIMIT 1")
                .query(Long.class).optional();
    }

    /** Das Modell ist ausgefallen. Gibt die Zahl der Fehlversuche zurück. */
    public int failed(long id) {
        return jdbc.sql("UPDATE document SET vision_attempts = vision_attempts + 1 WHERE id = ? "
                + "RETURNING vision_attempts")
                .param(id).query(Integer.class).optional().orElse(0);
    }

    /** Die KI kann nicht helfen: Das Dokument bleibt fehlgeschlagen, der Grund kommt zum Fehler dazu. */
    public void giveUp(long id, String reason) {
        jdbc.sql("""
                UPDATE document SET vision_pending = false,
                    error = CASE WHEN error = '' THEN ?
                                 ELSE error || ' Auch die KI konnte den Text nicht lesen: ' || ? END
                WHERE id = ?
                """).params(reason, reason, id).update();
    }

    /** Die KI hat den Text gelesen, das Dokument ist gespeichert. */
    public void finished(long id) {
        jdbc.sql("UPDATE document SET vision_pending = false, text_by_ai = true WHERE id = ?").param(id).update();
    }

    /** Die Texterkennung hat diesmal geklappt, etwa nach erneuter Verarbeitung. */
    public void clear(long id) {
        jdbc.sql("""
                UPDATE document SET vision_pending = false, vision_attempts = 0, text_by_ai = false, ocr_problem = ''
                WHERE id = ? AND (vision_pending OR text_by_ai OR ocr_problem <> '')
                """).param(id).update();
    }

    /** Ohne Sprachmodell wartet kein Dokument mehr darauf. Gibt die Zahl zurück. */
    public int forgetAll() {
        return jdbc.sql("UPDATE document SET vision_pending = false WHERE vision_pending").update();
    }

    public State state(long id) {
        return jdbc.sql("""
                SELECT d.vision_pending AND d.status = 'failed' AS pending,
                       d.vision_pending AND (SELECT current_document_id FROM ai_status WHERE id = 1) = d.id AS running,
                       d.text_by_ai, d.ocr_problem
                FROM document d WHERE d.id = ?
                """).param(id)
                .query((row, index) -> new State(row.getBoolean("pending"), row.getBoolean("running"),
                        row.getBoolean("text_by_ai"), row.getString("ocr_problem")))
                .optional().orElse(State.NONE);
    }

    /** Die Dokumente aus der Auswahl, deren Seiten die KI noch liest. */
    public Set<Long> pending(Collection<Long> ids) {
        if (ids.isEmpty()) {
            return Set.of();
        }
        return Set.copyOf(jdbc.sql("SELECT id FROM document WHERE id = ANY(?) AND vision_pending "
                + "AND status = 'failed'")
                .param(ids.toArray(Long[]::new)).query(Long.class).list());
    }
}
