package de.documan.service.ai;

import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import tools.jackson.databind.JsonNode;

import de.documan.config.DocuManProperties;
import de.documan.domain.Document;
import de.documan.domain.MasterItem;
import de.documan.domain.MasterKind;
import de.documan.repo.AiRepository;
import de.documan.repo.DocumentRepository;
import de.documan.repo.MasterRepository;
import de.documan.service.CategoryPaths;
import de.documan.service.Reindexer;

/**
 * KI-Zuordnung: Nach der Verarbeitung füllt sie leere Felder eines Dokuments.
 *
 * <p>Zuerst die lernende Zuordnung aus den eigenen Dokumenten, schnell und ohne zusätzlichen Dienst. Ist
 * Ollama eingerichtet, sieht sich danach ein Sprachmodell an, was noch fehlt, auch neue Absendernamen und das
 * Dokumentdatum. Die Regeln der Stammdaten gehen immer vor, Gesetztes wird nie überschrieben. Alles, was die KI
 * setzt, bleibt markiert, bis jemand das Dokument speichert.
 *
 * <p>Läuft nur im Worker.
 */
@Service
public class AiAssignmentService {

    private static final Logger log = LoggerFactory.getLogger(AiAssignmentService.class);
    /** Neu gelernt wird höchstens so oft, solange sich etwas geändert hat. */
    private static final long RELEARN_NANOS = 10L * 60 * 1_000_000_000L;
    /** Nach einem Fehler des Sprachmodells wird so lange gewartet. */
    private static final long RETRY_NANOS = 5L * 60 * 1_000_000_000L;
    private static final int PROMPT_TEXT = 6000;
    private static final int PROMPT_NAMES = 300;
    private static final int MAX_TAGS = 5;
    private static final int MAX_NEW_NAME = 100;
    /** So viele ähnliche, schon abgelegte Dokumente bekommt das Sprachmodell als Beispiel. */
    private static final int EXAMPLES = 3;
    private static final int EXAMPLE_TEXT = 700;

    private final DocuManProperties properties;
    private final AiRepository ai;
    private final DocumentRepository documents;
    private final MasterRepository master;
    private final Reindexer reindexer;
    private final OllamaClient ollama;
    private LearnedModel model;
    private String modelStamp = "";
    private long learnedAt;
    // null: kein Fehler, sonst der Zeitpunkt (System.nanoTime) des nächsten Versuchs.
    private Long retryAfter;
    private boolean pendingForgotten;

    public AiAssignmentService(DocuManProperties properties, AiRepository ai, DocumentRepository documents,
            MasterRepository master, Reindexer reindexer, OllamaClient ollama) {
        this.properties = properties;
        this.ai = ai;
        this.documents = documents;
        this.master = master;
        this.reindexer = reindexer;
        this.ollama = ollama;
    }

    /** Lernt neu, wenn noch kein Modell da ist oder sich die Beispiele geändert haben, höchstens alle 10 Minuten. */
    synchronized LearnedModel model() {
        long now = System.nanoTime();
        if (model != null && now - learnedAt < RELEARN_NANOS) {
            return model;
        }
        String stamp = ai.trainingStamp();
        if (model == null || !stamp.equals(modelStamp)) {
            model = LearnedModel.train(ai.trainingRows());
            modelStamp = stamp;
            ai.learned(model.size());
            log.info("KI-Zuordnung hat aus {} Dokumenten gelernt", model.size());
        }
        learnedAt = now;
        return model;
    }

    /** Verwirft das gelernte Modell, etwa in Tests nach neuen Beispielen. */
    public synchronized void forget() {
        model = null;
        modelStamp = "";
        retryAfter = null;
        pendingForgotten = false;
    }

    /** Direkt nach der Verarbeitung: lernende Zuordnung, danach bei Bedarf das Sprachmodell vormerken. */
    public void afterProcessing(long id) {
        Optional<Document> found = documents.find(id);
        if (found.isEmpty()) {
            return;
        }
        if (properties.isAiLearning()) {
            try {
                applyLearned(found.get());
            } catch (RuntimeException error) {
                log.warn("KI-Zuordnung für #{} fehlgeschlagen: {}", id, error.toString());
            }
        }
        if (ollama.configured() && stillMissing(documents.find(id).orElse(found.get()))) {
            ai.requestLanguageModel(id);
        }
    }

    private static boolean stillMissing(Document document) {
        return document.correspondentId() == null || document.documentTypeId() == null || document.categoryId() == null
                || document.documentDate() == null || document.tags().isEmpty();
    }

    private void applyLearned(Document document) {
        LearnedModel.Prediction prediction = model().predict(ai.content(document.id()), document.id());
        int assigned = 0;
        if (prediction.correspondentId() != null && ai.assignCorrespondent(document.id(), prediction.correspondentId())) {
            assigned++;
        }
        if (prediction.typeId() != null && ai.assignType(document.id(), prediction.typeId())) {
            assigned++;
        }
        if (prediction.categoryId() != null && ai.assignCategory(document.id(), prediction.categoryId())) {
            assigned++;
        }
        if (document.tags().isEmpty()) {
            assigned += ai.assignTags(document.id(), prediction.tagIds());
        }
        changed(document.id(), assigned);
    }

    private void changed(long id, int assigned) {
        if (assigned > 0) {
            ai.countAssigned(assigned);
            documents.requestFileSync(new Long[] {id});
            documents.composeTitles(List.of(id), properties.getTimeZone());
            reindexer.reindex(id);
        }
    }

    /**
     * Gibt das nächste vorgemerkte Dokument an das Sprachmodell. Gibt false zurück, wenn nichts ansteht,
     * Ollama fehlt oder nach einem Fehler noch gewartet wird.
     */
    public boolean languageModelNext() {
        if (!ollama.configured()) {
            if (!pendingForgotten) {
                // Ollama wurde abgeschaltet: Vorgemerkte Dokumente zeigten sonst für immer „Wartet auf die KI-Analyse“.
                int forgotten = ai.forgetLanguageModel();
                if (forgotten > 0) {
                    log.info("Kein Sprachmodell eingerichtet, {} vorgemerkte Dokumente warten nicht mehr", forgotten);
                }
                pendingForgotten = true;
            }
            return false;
        }
        pendingForgotten = false;
        if (retryAfter != null && System.nanoTime() - retryAfter < 0) {
            return false;
        }
        Optional<Long> next = ai.nextForLanguageModel();
        if (next.isEmpty()) {
            return false;
        }
        long id = next.get();
        ai.analysisStarted(id);
        try {
            Optional<Document> document = documents.find(id);
            if (document.isPresent()) {
                askLanguageModel(document.get());
            }
            ai.modelReachable();
            ai.languageModelDone(id);
        } catch (OllamaClient.UnavailableException unavailable) {
            ai.modelFailed(unavailable.getMessage());
            log.warn("Sprachmodell nicht verfügbar, nächster Versuch in 5 Minuten: {}", unavailable.getMessage());
            retryAfter = System.nanoTime() + RETRY_NANOS;
            return false;
        } catch (IOException | RuntimeException error) {
            // Eine unbrauchbare Antwort wird nicht wiederholt, sonst hinge die Warteschlange an diesem Dokument.
            ai.modelFailed("#" + id + ": " + error.getMessage());
            log.warn("Sprachmodell konnte #{} nicht zuordnen: {}", id, error.toString());
            ai.languageModelDone(id);
        } finally {
            ai.analysisFinished();
        }
        return true;
    }

    /**
     * Was das Sprachmodell zu einem Dokument vorschlägt. Einen Absender, den es noch nicht gibt, nennt
     * {@code newCorrespondent}. Fehlt ein Wert, war sich das Modell nicht sicher.
     */
    public record Suggestion(Long correspondentId, String newCorrespondent, Long typeId, Long categoryId,
            Set<Long> tagIds, LocalDate date) {
    }

    /** Was die lernende Zuordnung für das Dokument vorschlägt, ohne es selbst als Beispiel zu zählen. */
    public LearnedModel.Prediction learnedPrediction(Document document) {
        return model().predict(ai.content(document.id()), document.id());
    }

    public boolean languageModelConfigured() {
        return ollama.configured();
    }

    /** Eingerichtet und nicht gerade in der Pause nach einem Fehler. */
    public synchronized boolean languageModelReady() {
        return ollama.configured() && (retryAfter == null || System.nanoTime() - retryAfter >= 0);
    }

    /** Das Sprachmodell war nicht erreichbar: Es folgt dieselbe Pause wie bei der automatischen Zuordnung. */
    public synchronized void languageModelUnavailable(String message) {
        ai.modelFailed(message);
        log.warn("Sprachmodell nicht verfügbar, nächster Versuch in 5 Minuten: {}", message);
        retryAfter = System.nanoTime() + RETRY_NANOS;
    }

    public synchronized void languageModelReachable() {
        ai.modelReachable();
        retryAfter = null;
    }

    /** Fragt das Sprachmodell nach allen Angaben, unabhängig davon, was das Dokument schon trägt. */
    public Suggestion languageModelSuggestion(Document document) throws IOException {
        List<MasterItem> correspondents = master.all(MasterKind.CORRESPONDENT);
        List<MasterItem> types = master.all(MasterKind.DOCUMENT_TYPE);
        List<MasterItem> tags = master.all(MasterKind.TAG);
        CategoryPaths paths = new CategoryPaths(master.categories());
        List<String> categoryLabels = paths.ordered().stream().map(Map.Entry::getValue).toList();

        String system = """
                Du ordnest Dokumente eines Privathaushalts für ein Dokumentenarchiv. Antworte ausschließlich mit dem
                verlangten JSON. Lass ein Feld leer, wenn du dir nicht sicher bist.
                absender: Firma, Behörde oder Person, die das Dokument ausgestellt hat. Nimm genau einen Namen aus
                der Liste der bekannten Absender, wenn er passt, sonst den Namen, wie er im Dokument steht.
                dokumenttyp: genau einer aus der Liste der Dokumenttypen oder leer.
                kategorie: genau einer der Pfade aus der Liste der Kategorien oder leer.
                tags: höchstens %d aus der Liste der Tags, keine neuen.
                datum: das Belegdatum des Dokuments als JJJJ-MM-TT, kein Fälligkeits- oder Druckdatum, sonst leer.
                Stehen Beispiele dabei, sind das ähnliche Dokumente, die in diesem Archiv schon abgelegt sind. Ordne
                ein Dokument derselben Art und desselben Absenders genauso zu. Passt kein Beispiel, entscheide allein.
                """.formatted(MAX_TAGS);
        String content = ai.content(document.id());
        String user = "Bekannte Absender: " + names(correspondents) + "\n"
                + "Dokumenttypen: " + names(types) + "\n"
                + "Kategorien: " + String.join("; ", categoryLabels.stream().limit(PROMPT_NAMES).toList()) + "\n"
                + "Tags: " + names(tags) + "\n\n"
                + examples(document.id(), content, correspondents, types, tags, paths)
                + "Dateiname: " + document.originalFilename() + "\n"
                + "Text des Dokuments:\n" + cut(content, PROMPT_TEXT);
        JsonNode answer = ollama.ask(system, user, schema());

        String sender = answer.path("absender").asString("").strip();
        Long correspondentId = null;
        String newCorrespondent = "";
        if (!sender.isEmpty() && sender.length() <= MAX_NEW_NAME) {
            correspondentId = find(correspondents, sender).orElse(null);
            newCorrespondent = correspondentId == null ? sender : "";
        }
        String category = normal(answer.path("kategorie").asString(""));
        Long categoryId = category.isEmpty() ? null : paths.ordered().stream()
                .filter(entry -> normal(entry.getValue()).equals(category)).map(Map.Entry::getKey).findFirst()
                .orElse(null);
        Set<Long> chosen = new LinkedHashSet<>();
        for (JsonNode tag : answer.path("tags")) {
            find(tags, tag.asString("")).ifPresent(chosen::add);
        }
        return new Suggestion(correspondentId, newCorrespondent,
                find(types, answer.path("dokumenttyp").asString("")).orElse(null), categoryId,
                chosen.stream().limit(MAX_TAGS).collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new)),
                date(answer.path("datum").asString("")));
    }

    private void askLanguageModel(Document document) throws IOException {
        if (!stillMissing(document)) {
            return;
        }
        Suggestion suggestion = languageModelSuggestion(document);
        if (!ai.stillWaiting(document.id())) {
            // Inzwischen gespeichert: Die Angaben gelten als bestätigt, die KI ergänzt nichts mehr.
            return;
        }
        document = documents.find(document.id()).orElse(document);

        int assigned = 0;
        if (document.correspondentId() == null) {
            Long id = suggestion.correspondentId() != null ? suggestion.correspondentId()
                    : suggestion.newCorrespondent().isEmpty() ? null
                    : master.getOrCreate(MasterKind.CORRESPONDENT, suggestion.newCorrespondent()).map(MasterItem::id)
                            .orElse(null);
            if (id != null && ai.assignCorrespondent(document.id(), id)) {
                assigned++;
            }
        }
        if (document.documentTypeId() == null && suggestion.typeId() != null
                && ai.assignType(document.id(), suggestion.typeId())) {
            assigned++;
        }
        if (document.categoryId() == null && suggestion.categoryId() != null
                && ai.assignCategory(document.id(), suggestion.categoryId())) {
            assigned++;
        }
        if (document.tags().isEmpty()) {
            assigned += ai.assignTags(document.id(), suggestion.tagIds());
        }
        if (document.documentDate() == null && suggestion.date() != null
                && ai.assignDate(document.id(), suggestion.date())) {
            assigned++;
        }
        changed(document.id(), assigned);
    }

    /**
     * Die ähnlichsten schon abgelegten Dokumente mit ihrer bestätigten Zuordnung. So lernt das Sprachmodell, wie
     * in diesem Archiv abgelegt wird, statt nur zu raten. Nur mit eingeschalteter lernender Zuordnung.
     */
    private String examples(long id, String content, List<MasterItem> correspondents, List<MasterItem> types,
            List<MasterItem> tags, CategoryPaths paths) {
        if (!properties.isAiLearning()) {
            return "";
        }
        List<AiRepository.Example> examples = ai.examples(model().similar(content, id, EXAMPLES), EXAMPLE_TEXT);
        if (examples.isEmpty()) {
            return "";
        }
        Map<Long, String> categories = new LinkedHashMap<>();
        paths.ordered().forEach(entry -> categories.put(entry.getKey(), entry.getValue()));
        StringBuilder text = new StringBuilder("Beispiele, so sind ähnliche Dokumente in diesem Archiv abgelegt:\n");
        int number = 0;
        for (AiRepository.Example example : examples) {
            List<String> tagNames = example.tagIds().stream().map(tag -> name(tags, tag))
                    .filter(name -> !name.isEmpty()).toList();
            text.append("--- Beispiel ").append(++number).append(" ---\n")
                    .append("Dateiname: ").append(example.filename()).append('\n')
                    .append("Textanfang: ").append(example.excerpt().replaceAll("\\s+", " ").strip()).append('\n')
                    .append("Zuordnung: absender=").append(name(correspondents, example.correspondentId()))
                    .append("; dokumenttyp=").append(name(types, example.typeId()))
                    .append("; kategorie=").append(categories.getOrDefault(example.categoryId(), ""))
                    .append("; tags=").append(String.join(", ", tagNames)).append('\n');
        }
        return text.append("--- Ende der Beispiele ---\n\n").toString();
    }

    private static String name(List<MasterItem> items, Long id) {
        return id == null ? "" : items.stream().filter(item -> item.id() == id).map(MasterItem::name).findFirst()
                .orElse("");
    }

    private static Map<String, Object> schema() {
        Map<String, Object> text = Map.of("type", "string");
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("absender", text);
        properties.put("dokumenttyp", text);
        properties.put("kategorie", text);
        properties.put("tags", Map.of("type", "array", "items", text));
        properties.put("datum", text);
        return Map.of("type", "object", "properties", properties, "required", new ArrayList<>(properties.keySet()));
    }

    private static String names(List<MasterItem> items) {
        return String.join("; ", items.stream().limit(PROMPT_NAMES).map(MasterItem::name).toList());
    }

    private static String normal(String text) {
        return text.toLowerCase(Locale.GERMAN).replaceAll("\\s*/\\s*", "/").replaceAll("\\s+", " ").strip();
    }

    private static Optional<Long> find(List<MasterItem> items, String name) {
        String wanted = normal(name);
        if (wanted.isEmpty()) {
            return Optional.empty();
        }
        return items.stream().filter(item -> normal(item.name()).equals(wanted)).map(MasterItem::id).findFirst();
    }

    /** Ein plausibles Belegdatum, nicht vor 1900 und höchstens ein Jahr in der Zukunft. */
    static LocalDate date(String value) {
        try {
            LocalDate date = LocalDate.parse(value.strip());
            return date.getYear() >= 1900 && date.isBefore(LocalDate.now().plusYears(1)) ? date : null;
        } catch (DateTimeParseException invalid) {
            return null;
        }
    }

    private static String cut(String text, int length) {
        return text.length() > length ? text.substring(0, length) : text;
    }
}
