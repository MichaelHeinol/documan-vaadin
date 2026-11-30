package de.documan.service.ai;

import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import de.documan.config.DocuManProperties;
import de.documan.domain.Document;
import de.documan.domain.MasterItem;
import de.documan.domain.MasterKind;
import de.documan.repo.AiRepository;
import de.documan.repo.DocumentRepository;
import de.documan.repo.MasterRepository;
import de.documan.repo.ReviewRepository;
import de.documan.repo.ReviewRepository.Proposal;
import de.documan.service.CategoryPaths;
import de.documan.service.DocumentService;
import de.documan.service.FileNames;
import de.documan.service.FilingService;

/**
 * „Zuordnung prüfen“: Die KI sieht sich ein schon zugeordnetes Dokument noch einmal an, als wäre es leer, und
 * schlägt vor, was sie anders zuordnen würde. Dazu gehört der Ablageort, der sich daraus ergibt.
 *
 * <p>Erst die lernende Zuordnung, danach das Sprachmodell für alles, wozu sie nichts weiß, und für das Datum.
 * Am Dokument ändert sich nur, was jemand einzeln bestätigt. Geprüft wird im Worker, weil das Sprachmodell je
 * Dokument eine Weile braucht.
 */
@Service
public class ReviewService {

    /** Schlüssel der Vorschläge, wie sie die Oberfläche einzeln bestätigt. */
    public static final String CORRESPONDENT = AiRepository.CORRESPONDENT;
    public static final String TYPE = AiRepository.TYPE;
    public static final String CATEGORY = AiRepository.CATEGORY;
    public static final String DATE = AiRepository.DATE;
    /** Diese Vorschläge bestimmen Ordner und Dateinamen, Tags nicht. */
    public static final List<String> LOCATION_FIELDS = List.of(CORRESPONDENT, TYPE, CATEGORY, DATE);

    private static final Logger log = LoggerFactory.getLogger(ReviewService.class);
    /** So oft darf das Sprachmodell bei einer Prüfung ausfallen, danach prüft die lernende Zuordnung allein. */
    static final int MAX_ATTEMPTS = 3;
    private static final String ORIGINALS = "originals/";

    /** Ein Ablageort: die Ordnerstufen von oben nach unten und der Dateiname. */
    public record Location(List<String> folders, String file) {

        public String path() {
            return folders.isEmpty() ? file : String.join("/", folders) + "/" + file;
        }
    }

    /** Eine vorgeschlagene Änderung mit bisherigem und neuem Wert, so wie die Oberfläche sie zeigt. */
    public record Change(String field, String label, String before, String after) {
    }

    /** Ein vorgeschlagener Tag. */
    public record TagChange(MasterItem tag) {
    }

    /**
     * Alles, was die Oberfläche zu einem geprüften Dokument zeigt. {@code locations} nennt den Ablageort für jede
     * Auswahl der Felder in {@link #LOCATION_FIELDS}, als Schlüssel die gewählten Felder kommagetrennt.
     */
    public record Result(List<Change> changes, List<TagChange> tags, Location current, Location unchanged,
            Map<String, Location> locations, String note) {

        public boolean isEmpty() {
            return changes.isEmpty() && tags.isEmpty();
        }

        /** Der Ablageort, wenn alle Vorschläge übernommen werden. */
        public Location all() {
            return locations.get(String.join(",", changes.stream().map(Change::field)
                    .filter(LOCATION_FIELDS::contains).toList()));
        }

        public Location location(Collection<String> fields) {
            return locations.get(key(fields));
        }
    }

    private final AiAssignmentService assignment;
    private final ReviewRepository reviews;
    private final DocumentRepository documents;
    private final MasterRepository master;
    private final AiRepository ai;
    private final FilingService filing;
    private final DocumentService service;
    private final DocuManProperties properties;

    public ReviewService(AiAssignmentService assignment, ReviewRepository reviews, DocumentRepository documents,
            MasterRepository master, AiRepository ai, FilingService filing, DocumentService service,
            DocuManProperties properties) {
        this.assignment = assignment;
        this.reviews = reviews;
        this.documents = documents;
        this.master = master;
        this.ai = ai;
        this.filing = filing;
        this.service = service;
        this.properties = properties;
    }

    /** Prüft das nächste angeforderte Dokument. Gibt false zurück, wenn nichts ansteht. */
    public boolean checkNext() {
        if (assignment.languageModelConfigured() && !assignment.languageModelReady()) {
            // Das Sprachmodell macht nach einem Ausfall Pause. Die Prüfungen warten, statt ohne es abzuschließen.
            return false;
        }
        Optional<Long> next = reviews.next();
        if (next.isEmpty()) {
            return false;
        }
        long id = next.get();
        ai.analysisStarted(id);
        try {
            check(id);
        } catch (RuntimeException error) {
            log.warn("Prüfung von #{} fehlgeschlagen: {}", id, error.toString());
            reviews.store(id, Proposal.NONE, "Die Prüfung ist fehlgeschlagen: " + error.getMessage());
        } finally {
            ai.analysisFinished();
        }
        return true;
    }

    private void check(long id) {
        Optional<Document> found = documents.find(id);
        if (found.isEmpty()) {
            reviews.discard(id);
            return;
        }
        Document document = found.get();
        List<String> notes = new ArrayList<>();
        LearnedModel.Prediction learned = properties.isAiLearning() ? assignment.learnedPrediction(document)
                : new LearnedModel.Prediction(null, null, null, Set.of());
        Long correspondentId = learned.correspondentId();
        String newCorrespondent = "";
        Long typeId = learned.typeId();
        Long categoryId = learned.categoryId();
        Set<Long> tagIds = new LinkedHashSet<>(learned.tagIds());
        LocalDate date = null;

        if (assignment.languageModelReady()) {
            try {
                AiAssignmentService.Suggestion suggestion = assignment.languageModelSuggestion(document);
                assignment.languageModelReachable();
                if (correspondentId == null) {
                    correspondentId = suggestion.correspondentId();
                    newCorrespondent = suggestion.newCorrespondent();
                }
                typeId = typeId != null ? typeId : suggestion.typeId();
                categoryId = categoryId != null ? categoryId : suggestion.categoryId();
                if (tagIds.isEmpty()) {
                    tagIds.addAll(suggestion.tagIds());
                }
                date = suggestion.date();
            } catch (OllamaClient.UnavailableException unavailable) {
                assignment.languageModelUnavailable(unavailable.getMessage());
                if (reviews.failed(id) < MAX_ATTEMPTS) {
                    // Die Prüfung bleibt angefordert und kommt nach der Pause des Sprachmodells wieder dran.
                    return;
                }
                notes.add("Das Sprachmodell ist " + MAX_ATTEMPTS + "-mal ausgefallen, geprüft hat nur die lernende "
                        + "Zuordnung. Zuletzt: " + unavailable.getMessage());
            } catch (IOException | RuntimeException error) {
                log.warn("Sprachmodell konnte #{} nicht prüfen: {}", id, error.toString());
                notes.add("Das Sprachmodell hat keine brauchbare Antwort gegeben, geprüft hat nur die lernende "
                        + "Zuordnung.");
            }
        }
        if (!properties.isAiLearning() && !assignment.languageModelConfigured()) {
            notes.add("Die KI-Zuordnung ist abgeschaltet, deshalb gibt es keine Vorschläge.");
        }

        Long proposedCorrespondent = correspondentId != null && !correspondentId.equals(document.correspondentId())
                ? correspondentId : null;
        String proposedName = correspondentId == null && !newCorrespondent.isEmpty()
                && !normal(newCorrespondent).equals(normal(document.correspondentName())) ? newCorrespondent : "";
        Set<Long> current = new LinkedHashSet<>(document.tags().stream().map(MasterItem::id).toList());
        tagIds.removeAll(current);
        Proposal proposal = new Proposal(proposedCorrespondent, proposedName,
                typeId != null && !typeId.equals(document.documentTypeId()) ? typeId : null,
                categoryId != null && !categoryId.equals(document.categoryId()) ? categoryId : null,
                date != null && !date.equals(document.documentDate()) ? date : null, tagIds);
        reviews.store(id, proposal, String.join(" ", notes));
    }

    private static String normal(String text) {
        return text == null ? "" : text.toLowerCase(Locale.GERMAN).replaceAll("\\s+", " ").strip();
    }

    /** Fordert die Prüfung an und gibt die Zahl der Dokumente zurück, die jetzt darauf warten. */
    public int request(Collection<Long> ids, String user) {
        return reviews.request(ids, user);
    }

    /**
     * Die Vorschläge für die Oberfläche. Was inzwischen ohnehin so am Dokument steht, fällt weg. Leer, solange
     * nicht geprüft ist.
     */
    public Optional<Result> result(Document document) {
        Optional<ReviewRepository.Review> review = reviews.find(document.id()).filter(ReviewRepository.Review::checked);
        if (review.isEmpty()) {
            return Optional.empty();
        }
        Proposal proposal = review.get().proposal();
        CategoryPaths paths = new CategoryPaths(master.categories());
        List<Change> changes = new ArrayList<>();
        String sender = proposedCorrespondentName(proposal);
        if (!sender.isEmpty() && !sender.equals(document.correspondentName())) {
            changes.add(new Change(CORRESPONDENT, "Absendername", text(document.correspondentName()),
                    proposal.correspondentId() == null ? sender + " (neu)" : sender));
        }
        String type = name(MasterKind.DOCUMENT_TYPE, proposal.typeId());
        if (!type.isEmpty() && !Objects.equals(proposal.typeId(), document.documentTypeId())) {
            changes.add(new Change(TYPE, "Dokumenttyp", text(document.documentTypeName()), type));
        }
        if (proposal.categoryId() != null && paths.contains(proposal.categoryId())
                && !proposal.categoryId().equals(document.categoryId())) {
            changes.add(new Change(CATEGORY, "Kategorie", text(paths.label(document.categoryId())),
                    paths.label(proposal.categoryId())));
        }
        if (proposal.date() != null && !proposal.date().equals(document.documentDate())) {
            changes.add(new Change(DATE, "Dokumentdatum", document.documentDate() == null ? "–"
                    : format(document.documentDate()), format(proposal.date())));
        }
        Set<Long> own = new LinkedHashSet<>(document.tags().stream().map(MasterItem::id).toList());
        List<TagChange> tags = proposal.tagIds().stream().filter(tag -> !own.contains(tag))
                .map(tag -> master.find(MasterKind.TAG, tag)).flatMap(Optional::stream).map(TagChange::new).toList();

        List<String> changed = changes.stream().map(Change::field).filter(LOCATION_FIELDS::contains).toList();
        Map<String, Location> locations = new LinkedHashMap<>();
        for (int mask = 0; mask < 1 << changed.size(); mask++) {
            List<String> chosen = new ArrayList<>();
            for (int bit = 0; bit < changed.size(); bit++) {
                if ((mask & 1 << bit) != 0) {
                    chosen.add(changed.get(bit));
                }
            }
            locations.put(key(chosen), planned(document, proposal, chosen, paths));
        }
        return Optional.of(new Result(changes, tags, location(document), planned(document, proposal, List.of(), paths),
                locations, review.get().note()));
    }

    private static String format(LocalDate date) {
        return date.format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy"));
    }

    private static String text(String value) {
        return value == null || value.isEmpty() ? "–" : value;
    }

    /** Die gewählten Felder in fester Reihenfolge, kommagetrennt. */
    public static String key(Collection<String> fields) {
        return String.join(",", LOCATION_FIELDS.stream().filter(fields::contains).toList());
    }

    private String proposedCorrespondentName(Proposal proposal) {
        return proposal.correspondentId() != null ? name(MasterKind.CORRESPONDENT, proposal.correspondentId())
                : proposal.correspondentName();
    }

    private String name(MasterKind kind, Long id) {
        return id == null ? "" : master.find(kind, id).map(MasterItem::name).orElse("");
    }

    /** Wo die Dateien des Dokuments jetzt liegen. */
    public static Location location(Document document) {
        String original = document.original().replace('\\', '/');
        String relative = original.startsWith(ORIGINALS) ? original.substring(ORIGINALS.length()) : original;
        List<String> parts = new ArrayList<>(Arrays.asList(relative.split("/")));
        String file = parts.removeLast();
        return new Location(List.copyOf(parts), file);
    }

    /** Wo die Dateien mit den gewählten Vorschlägen liegen würden. Eine Nummer gegen Doppelte kann dazukommen. */
    private Location planned(Document document, Proposal proposal, Collection<String> fields, CategoryPaths paths) {
        Long correspondentId = document.correspondentId();
        String correspondentName = document.correspondentName();
        if (fields.contains(CORRESPONDENT)) {
            correspondentId = proposal.correspondentId();
            correspondentName = proposedCorrespondentName(proposal);
        }
        Long typeId = document.documentTypeId();
        String typeName = document.documentTypeName();
        if (fields.contains(TYPE)) {
            typeId = proposal.typeId();
            typeName = name(MasterKind.DOCUMENT_TYPE, typeId);
        }
        Long categoryId;
        if (fields.contains(CATEGORY)) {
            categoryId = proposal.categoryId();
        } else if (document.ownCategoryId() != null) {
            categoryId = document.ownCategoryId();
        } else {
            categoryId = typeId == null ? null : master.categoryOf(typeId).orElse(null);
        }
        LocalDate date = fields.contains(DATE) ? proposal.date() : document.documentDate();
        Document planned = document.withAssignment(correspondentId, correspondentName, typeId, typeName, categoryId,
                date);
        String folder = FilingService.categoryFolder(paths.path(categoryId), planned);
        return new Location(List.of(folder.split("/")),
                filing.fileStem(planned) + FileNames.suffix(document.original()));
    }

    /**
     * Übernimmt die bestätigten Vorschläge und verwirft die übrigen. Gibt die Zahl der übernommenen Änderungen
     * zurück. Übernommen wird nur, was die Prüfung tatsächlich vorgeschlagen hat.
     */
    public int apply(long id, Collection<String> fields, Collection<Long> tagIds) {
        Optional<ReviewRepository.Review> review = reviews.find(id).filter(ReviewRepository.Review::checked);
        Optional<Document> found = documents.find(id);
        if (review.isEmpty() || found.isEmpty()) {
            return 0;
        }
        Proposal proposal = review.get().proposal();
        List<Long> ids = List.of(id);
        int applied = 0;
        String sender = proposedCorrespondentName(proposal);
        if (fields.contains(CORRESPONDENT) && !sender.isEmpty()) {
            service.setCorrespondent(ids, sender);
            applied++;
        }
        String type = name(MasterKind.DOCUMENT_TYPE, proposal.typeId());
        if (fields.contains(TYPE) && !type.isEmpty()) {
            service.setDocumentType(ids, type);
            applied++;
        }
        if (fields.contains(CATEGORY) && proposal.categoryId() != null) {
            // Passt die Kategorie zum Dokumenttyp, gilt wieder dessen Kategorie, sonst eine eigene.
            Long typeId = documents.find(id).map(Document::documentTypeId).orElse(null);
            Long typeCategory = typeId == null ? null : master.categoryOf(typeId).orElse(null);
            service.setCategory(new Long[] {id},
                    proposal.categoryId().equals(typeCategory) ? null : proposal.categoryId());
            applied++;
        }
        if (fields.contains(DATE) && proposal.date() != null) {
            service.setDocumentDate(ids, proposal.date());
            applied++;
        }
        List<Long> tags = tagIds.stream().filter(proposal.tagIds()::contains).distinct().toList();
        if (!tags.isEmpty()) {
            service.addTags(id, tags);
            applied += tags.size();
        }
        reviews.discard(id);
        return applied;
    }

    /** Verwirft alle Vorschläge der Prüfung, das Dokument bleibt, wie es ist. */
    public void discard(long id) {
        reviews.discard(id);
    }

    public ReviewRepository.State state(long id) {
        return reviews.state(id);
    }

    /**
     * Der letzte Fehler des Sprachmodells, wenn es eingerichtet ist und seitdem nicht wieder geantwortet hat. Die
     * Detailseite nennt ihn, solange eine Prüfung darauf wartet.
     */
    public Optional<String> languageModelProblem() {
        if (!assignment.languageModelConfigured()) {
            return Optional.empty();
        }
        AiRepository.Status status = ai.status();
        boolean failing = status.modelErrorAt() != null
                && (status.modelOkAt() == null || status.modelErrorAt().isAfter(status.modelOkAt()));
        return failing && !status.modelError().isEmpty() ? Optional.of(status.modelError()) : Optional.empty();
    }

    /** Das nächste Dokument mit offenen Vorschlägen, um eines nach dem anderen durchzugehen. */
    public Optional<Long> nextWithProposals(long exceptId) {
        return reviews.nextWithProposals(exceptId);
    }

    public long withProposals() {
        return reviews.withProposals();
    }

    public long waiting() {
        return reviews.waiting();
    }

    public Set<Long> open(Collection<Long> ids) {
        return reviews.open(ids);
    }
}
