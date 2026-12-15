package de.documan.service.ai;

import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import tools.jackson.databind.JsonNode;

import de.documan.config.DocuManProperties;
import de.documan.repo.QuestionRepository;
import de.documan.repo.QuestionRepository.Excerpt;
import de.documan.repo.QuestionRepository.Question;

/**
 * Beantwortet Fragen zu den Dokumenten mit dem Sprachmodell.
 *
 * <p>Die Volltextsuche wählt die passendsten Dokumente aus, das Modell bekommt ihre Angaben und die passenden
 * Textstellen und antwortet nur daraus. Es nennt die Dokumente, auf die es sich stützt. Nachfragen sehen die
 * letzten Fragen und Antworten derselben Unterhaltung.
 *
 * <p>Die Antwort schreibt der Worker, vor der Dokumentverarbeitung, weil jemand darauf wartet.
 */
@Service
public class QuestionService {

    /** So viele Dokumente bekommt das Modell höchstens zu sehen. */
    public static final int MAX_SOURCES = 6;
    /** So viele Fragen darf ein Benutzer gleichzeitig offen haben. */
    public static final int MAX_OPEN = 3;
    public static final int MAX_LENGTH = 1000;
    /** So lange bleiben Fragen gespeichert. */
    public static final int RETENTION_DAYS = 90;
    /** So viele frühere Fragen und Antworten der Unterhaltung sieht das Modell. */
    static final int HISTORY = 3;
    /** Kürzere Texte bekommt das Modell ganz, von längeren den Anfang und die passenden Stellen. */
    static final int FULL_TEXT = 1800;
    private static final int BEGINNING = 600;
    private static final int PREVIOUS_SOURCES = 3;

    public static final String NOTHING_FOUND = "Dazu habe ich in den Dokumenten nichts gefunden. Versuchen Sie "
            + "es mit anderen Wörtern, etwa dem Namen des Absenders oder der Art des Dokuments.";
    public static final String UNAVAILABLE = "Das Sprachmodell ist gerade nicht erreichbar. Versuchen Sie es in "
            + "ein paar Minuten noch einmal.";
    public static final String NOT_CONFIGURED = "Für Fragen an die Dokumente ist kein Sprachmodell eingerichtet.";

    static final String SYSTEM = """
            Du beantwortest Fragen zu den Dokumenten eines privaten Haushalts, etwa Rechnungen, Verträgen, \
            Bescheiden und Briefen. Du bekommst Auszüge aus den Dokumenten, die zur Frage passen könnten.

            Regeln:
            - Antworte nur mit dem, was in den Auszügen steht. Erfinde nichts und rate nicht.
            - Steht die Antwort nicht in den Auszügen, sag das ehrlich in einem Satz.
            - Antworte auf Deutsch und sprich den Fragenden mit „Sie“ an.
            - Antworte kurz und konkret. Nenne Daten, Beträge, Nummern und Fristen genau so, wie sie \
            im Dokument stehen.
            - Rechne nur, wenn es einfach ist, und nenne dann die einzelnen Werte.
            - Widersprechen sich Dokumente, nenne das neueste und sag, dass es ältere Angaben gibt.
            - Schreib einfachen Text ohne Markdown. Aufzählungen mit „- “ am Zeilenanfang sind erlaubt.
            - In „quellen“ stehen die Nummern der Dokumente, auf die sich deine Antwort stützt, sonst nichts. Im \
            Antworttext nennst du keine Dokumentnummern, die Quellen erscheinen darunter als Links.
            """;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy");

    private static final Logger log = LoggerFactory.getLogger(QuestionService.class);

    /** Die Frage wurde nicht angenommen. Die Meldung ist für den Benutzer bestimmt. */
    public static class RejectedException extends Exception {
        public RejectedException(String message) {
            super(message);
        }
    }

    private final QuestionRepository questions;
    private final OllamaClient ollama;
    private final AiAssignmentService assignment;
    private final DocuManProperties properties;

    public QuestionService(QuestionRepository questions, OllamaClient ollama, AiAssignmentService assignment,
            DocuManProperties properties) {
        this.questions = questions;
        this.ollama = ollama;
        this.assignment = assignment;
        this.properties = properties;
    }

    public boolean available() {
        return ollama.configured();
    }

    /**
     * Stellt eine Frage, in einer bestehenden Unterhaltung oder einer neuen. Gibt die Frage zurück, ihre
     * Antwort kommt später vom Worker.
     */
    public Question ask(String username, Long conversationId, String text) throws RejectedException {
        String question = text == null ? "" : text.strip();
        if (!available()) {
            throw new RejectedException(NOT_CONFIGURED);
        }
        if (question.isEmpty()) {
            throw new RejectedException("Bitte eine Frage eingeben.");
        }
        if (question.length() > MAX_LENGTH) {
            throw new RejectedException("Die Frage ist zu lang, höchstens " + MAX_LENGTH + " Zeichen.");
        }
        if (questions.openCount(username) >= MAX_OPEN) {
            throw new RejectedException("Es warten noch " + MAX_OPEN + " Fragen auf eine Antwort. Bitte erst diese "
                    + "abwarten.");
        }
        long id = questions.ask(username, conversationId, question);
        return questions.find(username, id).orElseThrow();
    }

    /** Beantwortet die nächste wartende Frage. Gibt false zurück, wenn keine wartet. */
    public boolean answerNext() {
        if (!available()) {
            int failed = questions.failOpen(NOT_CONFIGURED);
            if (failed > 0) {
                log.info("Kein Sprachmodell eingerichtet, {} Frage(n) bleiben unbeantwortet", failed);
            }
            return false;
        }
        Optional<Question> next = questions.claimNext();
        if (next.isEmpty()) {
            return false;
        }
        Question question = next.get();
        try {
            answer(question);
        } catch (OllamaClient.UnavailableException unavailable) {
            // Auch in der Pause nach einem Ausfall wird gefragt, weil jemand wartet. Klappt es nicht, gilt die
            // Pause wieder für die Arbeit im Hintergrund.
            assignment.languageModelUnavailable(unavailable.getMessage());
            questions.failed(question.id(), UNAVAILABLE);
        } catch (IOException | RuntimeException error) {
            log.warn("Frage {} ließ sich nicht beantworten: {}", question.id(), error.toString());
            questions.failed(question.id(), "Die Antwort ließ sich nicht erzeugen: "
                    + (error.getMessage() == null ? error.toString() : error.getMessage()));
        }
        return true;
    }

    private void answer(Question question) throws IOException {
        List<Question> history = questions.previous(question, HISTORY);
        List<Long> ids = candidates(question, history);
        if (ids.isEmpty()) {
            questions.answered(question.id(), NOTHING_FOUND, List.of());
            return;
        }
        String searchText = history.isEmpty() ? question.text() : question.text() + " " + history.getLast().text();
        List<Excerpt> excerpts = questions.excerpts(ids, searchText, FULL_TEXT);
        String prompt = prompt(question.text(), history, excerpts, LocalDate.now(properties.getTimeZone()));
        long started = System.nanoTime();
        JsonNode reply = ollama.ask(SYSTEM, prompt, schema());
        assignment.languageModelReachable();
        String answer = reply.path("antwort").asString("").strip();
        if (answer.isEmpty()) {
            throw new IOException("Das Sprachmodell hat keine Antwort gegeben.");
        }
        Set<Long> offered = new LinkedHashSet<>(ids);
        Set<Long> sources = new LinkedHashSet<>();
        for (JsonNode source : reply.path("quellen")) {
            long id = source.asLong(0);
            if (offered.contains(id)) {
                sources.add(id);
            }
        }
        questions.answered(question.id(), answer, sources);
        log.info("Frage {} beantwortet in {} s, {} Dokument(e) gezeigt, {} als Quelle", question.id(),
                (System.nanoTime() - started) / 1_000_000_000L, ids.size(), sources.size());
    }

    /**
     * Die Dokumente für das Modell: zuerst die besten Treffer zur Frage. Bei Nachfragen kommen die Quellen der
     * letzten Antwort dazu und Treffer zur vorigen Frage, denn „Und wann wurde sie abgeschlossen?“ nennt das
     * Dokument nicht mehr.
     */
    private List<Long> candidates(Question question, List<Question> history) {
        Set<Long> ids = new LinkedHashSet<>(questions.search(question.text(), MAX_SOURCES));
        if (ids.size() < MAX_SOURCES) {
            // Die Suche zerlegt keine zusammengesetzten Wörter: „Steuererstattung“ findet „Erstattung“ und
            // „Einkommensteuer“ erst über die Wortteile.
            List<String> parts = compoundParts(questions.stems(question.text()));
            ids.addAll(questions.searchPrefixes(parts, MAX_SOURCES - ids.size()));
        }
        if (!history.isEmpty()) {
            Question last = history.getLast();
            List<Long> previous = new ArrayList<>(last.sources());
            previous.addAll(questions.search(last.text(), PREVIOUS_SOURCES));
            for (Long id : previous) {
                if (ids.size() >= MAX_SOURCES + PREVIOUS_SOURCES) {
                    break;
                }
                ids.add(id);
            }
        }
        return ids.stream().limit(MAX_SOURCES + (history.isEmpty() ? 0 : PREVIOUS_SOURCES)).toList();
    }

    /** Kürzere Wörter zerlegt DocuMan nicht. */
    static final int COMPOUND_LENGTH = 10;
    private static final int PART_LENGTH = 5;

    /**
     * Mögliche Teile zusammengesetzter Wörter: jeder Anfang und jedes Ende ab fünf Zeichen. Unsinnige Teile wie
     * „rerstatt“ finden kaum etwas, die richtigen wie „steuer“ und „erstatt“ ihre Dokumente.
     */
    public static List<String> compoundParts(List<String> stems) {
        Set<String> parts = new LinkedHashSet<>();
        for (String stem : stems) {
            if (stem.length() < COMPOUND_LENGTH) {
                continue;
            }
            for (int split = PART_LENGTH; split <= stem.length() - PART_LENGTH; split++) {
                parts.add(stem.substring(0, split));
                parts.add(stem.substring(split));
            }
        }
        return List.copyOf(parts);
    }

    static String prompt(String question, List<Question> history, List<Excerpt> excerpts, LocalDate today) {
        StringBuilder text = new StringBuilder("Heute ist der ").append(DATE.format(today)).append(".\n\n");
        text.append("Auszüge aus den Dokumenten:\n");
        for (Excerpt excerpt : excerpts) {
            text.append("\n### Dokument ").append(excerpt.id()).append('\n');
            line(text, "Titel", excerpt.title());
            line(text, "Absender", excerpt.correspondent());
            line(text, "Dokumenttyp", excerpt.documentType());
            line(text, "Kategorie", excerpt.category());
            line(text, "Datum", excerpt.date() == null ? "" : DATE.format(excerpt.date()));
            line(text, "Tags", excerpt.tags());
            text.append("Text:\n").append(content(excerpt)).append('\n');
        }
        if (!history.isEmpty()) {
            text.append("\nBisheriges Gespräch:\n");
            for (Question earlier : history) {
                text.append("Frage: ").append(earlier.text()).append('\n');
                text.append("Antwort: ").append(earlier.answer()).append('\n');
            }
        }
        text.append("\nFrage: ").append(question).append('\n');
        // Am Ende hält sich das Modell eher daran als im Systemtext.
        text.append("\nAntworte nur aus den Auszügen und schreib keine Dokumentnummern in den Antworttext.\n");
        return text.toString();
    }

    private static void line(StringBuilder text, String label, String value) {
        if (value != null && !value.isBlank()) {
            text.append(label).append(": ").append(value.strip()).append('\n');
        }
    }

    /** Kurze Texte ganz, sonst der Anfang und die Stellen, die zur Frage passen. */
    static String content(Excerpt excerpt) {
        String beginning = excerpt.beginning().strip();
        if (excerpt.length() <= FULL_TEXT) {
            return beginning.isEmpty() ? "(kein Text)" : beginning;
        }
        String start = beginning.length() > BEGINNING ? beginning.substring(0, BEGINNING) + " …" : beginning;
        String passages = excerpt.passages().strip();
        return passages.isEmpty() ? start : start + "\n[…]\n" + passages + " …";
    }

    private static Map<String, Object> schema() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("antwort", Map.of("type", "string"));
        properties.put("quellen", Map.of("type", "array", "items", Map.of("type", "integer")));
        return Map.of("type", "object", "properties", properties, "required", List.of("antwort", "quellen"));
    }

    /** Für den Worker nach einem Neustart. */
    public int recover() {
        return questions.recover();
    }

    /** Löscht Fragen, die älter als {@link #RETENTION_DAYS} Tage sind. */
    public int purge(Instant now) {
        return questions.purge(now.minus(RETENTION_DAYS, ChronoUnit.DAYS));
    }
}
