package de.documan.repo;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Fragen an die Dokumente und die Suche nach passenden Textstellen.
 *
 * <p>Jeder Benutzer sieht nur seine eigenen Fragen. Die Antwort schreibt der Worker.
 */
@Repository
public class QuestionRepository {

    public static final String QUEUED = "queued";
    public static final String RUNNING = "running";
    public static final String DONE = "done";
    public static final String FAILED = "failed";

    /** Eine Frage mit Antwort. {@code sources} sind die Dokumente, auf die sich die Antwort stützt. */
    public record Question(long id, long conversationId, String username, String text, String answer,
            List<Long> sources, String status, String error, Instant askedAt, Instant answeredAt) {

        public boolean open() {
            return QUEUED.equals(status) || RUNNING.equals(status);
        }

        public boolean running() {
            return RUNNING.equals(status);
        }

        public boolean failed() {
            return FAILED.equals(status);
        }

        /** So lange hat die Antwort gedauert, in Sekunden. */
        public long seconds() {
            return answeredAt == null ? 0 : Math.max(0, answeredAt.getEpochSecond() - askedAt.getEpochSecond());
        }
    }

    /** Eine Unterhaltung in der Liste: ihre erste Frage und wann zuletzt gefragt wurde. */
    public record Conversation(long id, String title, Instant lastAsked, int questions) {
    }

    /** Ein Dokument, auf das sich eine Antwort stützt, für die Anzeige. */
    public record Source(long id, String title, String correspondent, LocalDate date) {

        /** Absender und Datum, soweit bekannt. */
        public String detail() {
            String day = date == null ? "" : java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy").format(date);
            return java.util.stream.Stream.of(correspondent, day).filter(part -> !part.isBlank())
                    .collect(Collectors.joining(" · "));
        }
    }

    /** Was das Sprachmodell von einem Dokument zu sehen bekommt. */
    public record Excerpt(long id, String title, String correspondent, String documentType, String category,
            LocalDate date, String tags, String beginning, String passages, int length) {
    }

    // Zerlegt den Text in Stammformen und verknüpft sie mit ODER. Das Präfix findet auch zusammengesetzte Wörter,
    // die damit beginnen: „strom“ findet „Stromrechnung“. Stammformen aus Satzzeichen oder Ziffernfolgen mit
    // Sonderzeichen bleiben draußen, sie wären in tsquery Syntax.
    private static final String TERMS = """
            terms AS (
                SELECT string_agg(quote_literal(word) || ':*', ' | ') AS q
                FROM unnest(tsvector_to_array(to_tsvector('german', ?))) AS word
                WHERE char_length(word) >= 3 AND word ~ '^[[:alnum:]]+$')
            """;
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");
    private static final String MARK = "\u0001";
    private static final String HEADLINE_OPTIONS = "StartSel=" + MARK + ", StopSel=" + MARK
            + ", MaxWords=45, MinWords=15, MaxFragments=4, FragmentDelimiter=\" … \"";
    // ts_headline ist bei sehr langen Texten teuer, der Anfang genügt dann.
    private static final int HEADLINE_LIMIT = 200_000;

    private final JdbcClient jdbc;

    public QuestionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static Question question(ResultSet row, int index) throws SQLException {
        return new Question(row.getLong("id"), row.getLong("conversation_id"), row.getString("username"),
                row.getString("text"), row.getString("answer"), ids(row.getArray("sources")), row.getString("status"),
                row.getString("error"), row.getTimestamp("asked_at").toInstant(),
                Optional.ofNullable(row.getTimestamp("answered_at")).map(Timestamp::toInstant).orElse(null));
    }

    private static List<Long> ids(Array array) throws SQLException {
        if (array == null) {
            return List.of();
        }
        List<Long> ids = new ArrayList<>();
        for (Object value : (Object[]) array.getArray()) {
            ids.add(((Number) value).longValue());
        }
        return List.copyOf(ids);
    }

    /**
     * Stellt eine Frage. Ohne bestehende Unterhaltung des Benutzers beginnt eine neue. Gibt die id der Frage
     * zurück.
     */
    public long ask(String username, Long conversationId, String text) {
        boolean continues = conversationId != null && jdbc.sql(
                "SELECT count(*) FROM question WHERE username = ? AND conversation_id = ?")
                .params(username, conversationId).query(Long.class).single() > 0;
        long id = jdbc.sql("INSERT INTO question (conversation_id, username, text) VALUES (?, ?, ?) RETURNING id")
                .params(continues ? conversationId : 0L, username, text).query(Long.class).single();
        if (!continues) {
            jdbc.sql("UPDATE question SET conversation_id = id WHERE id = ?").param(id).update();
        }
        return id;
    }

    public Optional<Question> find(String username, long id) {
        return jdbc.sql("SELECT * FROM question WHERE username = ? AND id = ?").params(username, id)
                .query(QuestionRepository::question).optional();
    }

    /** Alle Fragen einer Unterhaltung des Benutzers, älteste zuerst. */
    public List<Question> conversation(String username, long conversationId) {
        return jdbc.sql("SELECT * FROM question WHERE username = ? AND conversation_id = ? ORDER BY id")
                .params(username, conversationId).query(QuestionRepository::question).list();
    }

    /** Die Unterhaltungen des Benutzers, die zuletzt geführte zuerst. */
    public List<Conversation> conversations(String username, int limit) {
        return jdbc.sql("""
                SELECT conversation_id AS id,
                       (array_agg(text ORDER BY id))[1] AS title,
                       max(asked_at) AS last_asked, count(*) AS questions
                FROM question WHERE username = ?
                GROUP BY conversation_id ORDER BY max(asked_at) DESC, conversation_id DESC LIMIT ?
                """).params(username, limit)
                .query((row, index) -> new Conversation(row.getLong("id"), row.getString("title"),
                        row.getTimestamp("last_asked").toInstant(), row.getInt("questions")))
                .list();
    }

    /** Die noch offenen Fragen des Benutzers. */
    public int openCount(String username) {
        return jdbc.sql("SELECT count(*) FROM question WHERE username = ? AND status IN ('queued', 'running')")
                .param(username).query(Integer.class).single();
    }

    /** Wie viele Fragen vor dieser noch auf eine Antwort warten. */
    public int waitingBefore(long id) {
        return jdbc.sql("SELECT count(*) FROM question WHERE id < ? AND status IN ('queued', 'running')")
                .param(id).query(Integer.class).single();
    }

    /** Nimmt die älteste wartende Frage in Arbeit. */
    public Optional<Question> claimNext() {
        return jdbc.sql("""
                UPDATE question SET status = 'running'
                WHERE id = (SELECT id FROM question WHERE status = 'queued' ORDER BY id LIMIT 1 FOR UPDATE SKIP LOCKED)
                RETURNING *
                """).query(QuestionRepository::question).optional();
    }

    /** Die beantworteten Fragen vor dieser in derselben Unterhaltung, älteste zuerst. */
    public List<Question> previous(Question question, int limit) {
        List<Question> latest = jdbc.sql("""
                SELECT * FROM question WHERE conversation_id = ? AND username = ? AND id < ? AND status = 'done'
                ORDER BY id DESC LIMIT ?
                """).params(question.conversationId(), question.username(), question.id(), limit)
                .query(QuestionRepository::question).list();
        return latest.reversed();
    }

    public void answered(long id, String answer, Collection<Long> sources) {
        jdbc.sql("UPDATE question SET status = 'done', answer = ?, sources = ?, error = '', answered_at = now() "
                + "WHERE id = ?").params(answer, sources.toArray(Long[]::new), id).update();
    }

    public void failed(long id, String error) {
        jdbc.sql("UPDATE question SET status = 'failed', error = ?, answered_at = now() WHERE id = ?")
                .params(error, id).update();
    }

    /** Alle offenen Fragen scheitern mit diesem Grund. Gibt ihre Zahl zurück. */
    public int failOpen(String error) {
        return jdbc.sql("UPDATE question SET status = 'failed', error = ?, answered_at = now() "
                + "WHERE status IN ('queued', 'running')").param(error).update();
    }

    /** Nach einem Neustart des Workers: Was in Arbeit war, kommt zurück in die Warteschlange. */
    public int recover() {
        return jdbc.sql("UPDATE question SET status = 'queued' WHERE status = 'running'").update();
    }

    public int deleteConversation(String username, long conversationId) {
        return jdbc.sql("DELETE FROM question WHERE username = ? AND conversation_id = ?")
                .params(username, conversationId).update();
    }

    /** Löscht Fragen, die vor dem Zeitpunkt gestellt wurden. Gibt ihre Zahl zurück. */
    public int purge(Instant before) {
        return jdbc.sql("DELETE FROM question WHERE asked_at < ?").param(Timestamp.from(before)).update();
    }

    /** Ein Benutzer wurde umbenannt: Seine Fragen gehören weiter ihm. */
    public void rename(String before, String after) {
        if (!before.equals(after)) {
            jdbc.sql("UPDATE question SET username = ? WHERE username = ?").params(after, before).update();
        }
    }

    public void deleteUser(String username) {
        jdbc.sql("DELETE FROM question WHERE username = ?").param(username).update();
    }

    /** Die Dokumente, die am besten zum Text passen, das beste zuerst. Titel und Absender zählen mehr. */
    public List<Long> search(String text, int limit) {
        return jdbc.sql("WITH " + TERMS + """
                SELECT d.id FROM document d, terms
                WHERE terms.q IS NOT NULL AND d.search_vector @@ to_tsquery('simple', terms.q)
                ORDER BY ts_rank_cd(d.search_vector, to_tsquery('simple', terms.q)) DESC,
                         d.document_date DESC NULLS LAST, d.id DESC
                LIMIT ?
                """).params(text, limit).query(Long.class).list();
    }

    /** Die Stammformen eines Texts, wie die Suche sie verwendet. */
    public List<String> stems(String text) {
        return jdbc.sql("""
                SELECT word FROM unnest(tsvector_to_array(to_tsvector('german', ?))) AS word
                WHERE char_length(word) >= 3 AND word ~ '^[[:alnum:]]+$'
                """).param(text).query(String.class).list();
    }

    /** Wie {@link #search}, aber mit fertigen Suchwörtern, die als Wortanfang zählen. */
    public List<Long> searchPrefixes(Collection<String> prefixes, int limit) {
        List<String> words = prefixes.stream().filter(word -> WORD.matcher(word).matches()).distinct().toList();
        if (words.isEmpty() || limit <= 0) {
            return List.of();
        }
        String query = words.stream().map(word -> "'" + word + "':*").collect(Collectors.joining(" | "));
        return jdbc.sql("""
                SELECT d.id FROM document d
                WHERE d.search_vector @@ to_tsquery('simple', ?)
                ORDER BY ts_rank_cd(d.search_vector, to_tsquery('simple', ?)) DESC,
                         d.document_date DESC NULLS LAST, d.id DESC
                LIMIT ?
                """).params(query, query, limit).query(Long.class).list();
    }

    /**
     * Angaben und Text der Dokumente für das Sprachmodell, in der Reihenfolge der ids. {@code beginning} ist der
     * Anfang des Texts, {@code passages} sind die Stellen, die am besten zum Suchtext passen.
     */
    public List<Excerpt> excerpts(List<Long> ids, String text, int beginning) {
        if (ids.isEmpty()) {
            return List.of();
        }
        List<Excerpt> found = jdbc.sql("WITH " + TERMS + """
                SELECT d.id, d.title, d.document_date, char_length(d.content) AS length,
                       coalesce(c.name, '') AS correspondent, coalesce(t.name, '') AS document_type,
                       coalesce(cat.name, '') AS category,
                       coalesce((SELECT string_agg(g.name, ', ' ORDER BY g.name) FROM document_tag link
                                 JOIN tag g ON g.id = link.tag_id WHERE link.document_id = d.id), '') AS tags,
                       left(d.content, ?) AS beginning,
                       CASE WHEN terms.q IS NULL OR char_length(d.content) <= ? THEN ''
                            ELSE ts_headline('german', left(d.content, ?), to_tsquery('simple', terms.q), ?)
                       END AS passages
                FROM document d CROSS JOIN terms
                LEFT JOIN correspondent c ON c.id = d.correspondent_id
                LEFT JOIN document_type t ON t.id = d.document_type_id
                LEFT JOIN category cat ON cat.id = coalesce(d.category_id, t.category_id)
                WHERE d.id = ANY(?)
                """).params(text, beginning, beginning, HEADLINE_LIMIT, HEADLINE_OPTIONS, ids.toArray(Long[]::new))
                .query((row, index) -> new Excerpt(row.getLong("id"), row.getString("title"),
                        row.getString("correspondent"), row.getString("document_type"), row.getString("category"),
                        Optional.ofNullable(row.getDate("document_date")).map(java.sql.Date::toLocalDate)
                                .orElse(null),
                        row.getString("tags"), row.getString("beginning"),
                        row.getString("passages").replace(MARK, ""), row.getInt("length")))
                .list();
        return ordered(ids, found, Excerpt::id);
    }

    /** Die Dokumente für die Anzeige der Quellen, in der Reihenfolge der ids. Gelöschte fehlen. */
    public List<Source> sources(Collection<Long> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        List<Source> found = jdbc.sql("""
                SELECT d.id, d.title, d.document_date, coalesce(c.name, '') AS correspondent
                FROM document d LEFT JOIN correspondent c ON c.id = d.correspondent_id WHERE d.id = ANY(?)
                """).param(ids.toArray(Long[]::new))
                .query((row, index) -> new Source(row.getLong("id"), row.getString("title"),
                        row.getString("correspondent"),
                        Optional.ofNullable(row.getDate("document_date")).map(java.sql.Date::toLocalDate)
                                .orElse(null)))
                .list();
        return ordered(List.copyOf(ids), found, Source::id);
    }

    private static <T> List<T> ordered(List<Long> ids, List<T> found, Function<T, Long> id) {
        Map<Long, Integer> position = new java.util.HashMap<>();
        for (int index = 0; index < ids.size(); index++) {
            position.putIfAbsent(ids.get(index), index);
        }
        return found.stream().sorted(Comparator.comparing(item -> position.getOrDefault(id.apply(item), 0)))
                .collect(Collectors.toList());
    }
}
