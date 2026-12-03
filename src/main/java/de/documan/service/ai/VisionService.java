package de.documan.service.ai;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import de.documan.config.DocuManProperties;
import de.documan.domain.Document;
import de.documan.repo.AiRepository;
import de.documan.repo.DocumentRepository;
import de.documan.repo.DocumentRepository.Processed;
import de.documan.repo.VisionRepository;
import de.documan.service.ChangeLog;
import de.documan.service.DateFinder;
import de.documan.service.MediaStore;
import de.documan.service.PipelineService;
import de.documan.service.ProcessingException;
import de.documan.service.Reindexer;

/**
 * Liest die Seiten eines Dokuments mit dem Sprachmodell, wenn die Texterkennung gescheitert ist.
 *
 * <p>Das Modell muss Bilder verstehen, etwa qwen3.5. Gelesen werden die ersten Seiten, dort stehen Absender,
 * Betreff und Datum. Mit dem gelesenen Text läuft alles weiter wie nach einer gelungenen Texterkennung:
 * Regeln, Dokumentdatum, lernende Zuordnung und Sprachmodell. Eine durchsuchbare PDF-Fassung entsteht nicht.
 *
 * <p>Läuft im Worker nach den neuen Dokumenten, eine Seite dauert ohne Grafikkarte einige Minuten.
 */
@Service
public class VisionService {

    /** So viele Seiten liest die KI höchstens. */
    public static final int MAX_PAGES = 3;
    /** So oft darf das Modell bei einem Dokument ausfallen, dann bleibt es fehlgeschlagen. */
    static final int MAX_ATTEMPTS = 3;
    /** Längere Seite des Bilds in Pixeln: genug für normale Schrift, ohne das Modell zu überfordern. */
    private static final int IMAGE_SIZE = 1600;
    static final String PROMPT = """
            Lies den gesamten Text auf diesem Bild einer Dokumentseite ab, Wort für Wort und in Lesereihenfolge.
            Gib nur den Text aus, ohne Erklärung, ohne Markdown und ohne Übersetzung. Tabellen gib zeilenweise wieder.
            Ist auf der Seite kein Text, antworte mit nichts.
            """;

    private static final Logger log = LoggerFactory.getLogger(VisionService.class);

    private final VisionRepository vision;
    private final DocumentRepository documents;
    private final AiRepository ai;
    private final AiAssignmentService assignment;
    private final OllamaClient ollama;
    private final PipelineService pipeline;
    private final MediaStore media;
    private final Reindexer reindexer;
    private final ChangeLog changes;
    private final DocuManProperties properties;
    private boolean pendingForgotten;

    public VisionService(VisionRepository vision, DocumentRepository documents, AiRepository ai,
            AiAssignmentService assignment, OllamaClient ollama, PipelineService pipeline, MediaStore media,
            Reindexer reindexer, ChangeLog changes, DocuManProperties properties) {
        this.vision = vision;
        this.documents = documents;
        this.ai = ai;
        this.assignment = assignment;
        this.ollama = ollama;
        this.pipeline = pipeline;
        this.media = media;
        this.reindexer = reindexer;
        this.changes = changes;
        this.properties = properties;
    }

    /** Liest die Seiten des nächsten wartenden Dokuments. Gibt false zurück, wenn nichts ansteht. */
    public boolean readNext() {
        if (!assignment.languageModelConfigured()) {
            if (!pendingForgotten && vision.forgetAll() > 0) {
                log.info("Kein Sprachmodell eingerichtet, kein Dokument wartet mehr darauf, dass die KI es liest");
            }
            pendingForgotten = true;
            return false;
        }
        pendingForgotten = false;
        if (!assignment.languageModelReady()) {
            return false;
        }
        Optional<Long> next = vision.next();
        if (next.isEmpty()) {
            return false;
        }
        long id = next.get();
        ai.analysisStarted(id);
        try {
            read(id);
        } catch (IOException | RuntimeException error) {
            log.warn("KI konnte #{} nicht lesen: {}", id, error.toString());
            vision.giveUp(id, error.getMessage() == null ? error.toString() : error.getMessage());
        } finally {
            ai.analysisFinished();
        }
        return true;
    }

    private void read(long id) throws IOException {
        Optional<Document> found = documents.find(id);
        if (found.isEmpty()) {
            return;
        }
        Document document = found.get();
        Path workspace = Files.createTempDirectory("documan-ki-");
        try {
            Path pdf;
            try {
                pdf = pipeline.preparePdf(document, media.resolve(document.original()), workspace);
            } catch (ProcessingException unreadable) {
                vision.giveUp(id, unreadable.getMessage());
                return;
            }
            List<Path> pages = pipeline.renderPages(pdf, workspace, MAX_PAGES, IMAGE_SIZE);
            if (pages.isEmpty()) {
                vision.giveUp(id, "Aus der Datei ließen sich keine Seitenbilder erzeugen.");
                return;
            }
            List<String> texts = new ArrayList<>();
            try {
                for (Path page : pages) {
                    texts.add(ollama.readImage(PROMPT, Files.readAllBytes(page)));
                }
            } catch (OllamaClient.NoVisionException noVision) {
                vision.giveUp(id, noVision.getMessage() + " Ein Modell mit Bildverständnis wie qwen3.5 kann es.");
                return;
            } catch (OllamaClient.UnavailableException unavailable) {
                assignment.languageModelUnavailable(unavailable.getMessage());
                if (vision.failed(id) >= MAX_ATTEMPTS) {
                    vision.giveUp(id, "Das Sprachmodell ist " + MAX_ATTEMPTS + "-mal ausgefallen. Zuletzt: "
                            + unavailable.getMessage());
                }
                // Sonst bleibt das Dokument vorgemerkt und kommt nach der Pause des Sprachmodells wieder dran.
                return;
            }
            assignment.languageModelReachable();
            String content = PipelineService.cleanText(String.join("\n\n", texts));
            if (content.isEmpty()) {
                vision.giveUp(id, "Die KI hat auf den Seiten keinen Text gefunden.");
                return;
            }
            save(document, pdf, workspace, content, pages.size());
        } finally {
            deleteTree(workspace);
        }
    }

    private void save(Document document, Path pdf, Path workspace, String content, int readPages) throws IOException {
        long id = document.id();
        List<String> allPages = pipeline.extractPdfPages(pdf);
        Integer pageCount = allPages == null ? document.pageCount() : Integer.valueOf(allPages.size());
        String thumbnail = pipeline.storeThumbnail(document, pdf, workspace);
        LocalDate date = document.documentDate() != null ? null
                : DateFinder.find(content, LocalDate.now(properties.getTimeZone()));
        PipelineService.Assignment rules = pipeline.assign(document, content);
        documents.addTags(id, rules.tagIds());
        documents.saveProcessed(id, new Processed(content, pageCount, document.archive(), thumbnail, date,
                rules.correspondentId(), rules.documentTypeId()));
        vision.finished(id);
        documents.composeTitles(List.of(id), properties.getTimeZone());
        reindexer.reindex(id);
        String pagesRead = pageCount != null && pageCount > readPages
                ? readPages + " von " + pageCount + " Seiten" : readPages == 1 ? "1 Seite" : readPages + " Seiten";
        changes.record(ChangeLog.DOCUMENT, "Text von der KI gelesen", id, document.title(), "Seiten", "",
                pagesRead);
        log.info("#{}: Text von der KI gelesen, {}", id, pagesRead);
        // Danach wie nach jeder Verarbeitung: lernende Zuordnung und bei Bedarf das Sprachmodell.
        assignment.afterProcessing(id);
    }

    private static void deleteTree(Path root) {
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        } catch (IOException ignored) {
            log.debug("Arbeitsordner {} bleibt liegen", root);
        }
    }
}
