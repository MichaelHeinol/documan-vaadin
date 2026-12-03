package de.documan;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.sun.net.httpserver.HttpServer;

import de.documan.domain.Document;
import de.documan.domain.DocumentStatus;
import de.documan.repo.HistoryRepository;
import de.documan.repo.VisionRepository;
import de.documan.service.ChangeLog;
import de.documan.service.History;
import de.documan.service.PipelineService;
import de.documan.service.ai.VisionService;

/** Scheitert die Texterkennung, liest das Sprachmodell die Seiten selbst. */
class VisionTests extends IntegrationTest {

    private static final String READ = "Stadtwerke Musterstadt\nStromrechnung vom 14.03.2026\nBetrag 120,00 EUR";

    @Autowired
    PipelineService pipeline;
    @Autowired
    VisionService visionService;
    @Autowired
    VisionRepository vision;
    @Autowired
    HistoryRepository history;

    private HttpServer server;
    private final AtomicReference<String> request = new AtomicReference<>("");
    private final AtomicInteger calls = new AtomicInteger();

    @BeforeEach
    void failingOcr() {
        // Eine unbekannte Sprache lässt OCRmyPDF sofort scheitern, wie ein Fehler in Ghostscript.
        properties.setOcrLanguages("xyz");
    }

    @AfterEach
    void stopServer() {
        properties.setOcrLanguages("deu+eng");
        if (server != null) {
            server.stop(0);
        }
    }

    private void ollama(int status, String answer) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/chat", exchange -> {
            request.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            calls.incrementAndGet();
            byte[] body = answer.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        properties.setOllamaUrl("http://127.0.0.1:" + server.getAddress().getPort());
    }

    private void readingModel(String text) throws IOException {
        String content = text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
        ollama(200, "{\"message\":{\"role\":\"assistant\",\"content\":\"" + content + "\"},\"done\":true}");
    }

    private Document failedScan() throws Exception {
        Document document = add(Samples.imageOnlyPdf(workspace, "Stadtwerke Musterstadt", "Stromrechnung"),
                "scan.pdf");
        assertThat(pipeline.processNext()).isTrue();
        Document failed = reload(document);
        assertThat(failed.status()).isEqualTo(DocumentStatus.FAILED);
        assertThat(failed.error()).startsWith("OCR fehlgeschlagen");
        return failed;
    }

    @Test
    void theModelReadsThePagesWhenOcrFails() throws Exception {
        readingModel(READ);
        Document failed = failedScan();
        VisionRepository.State waiting = vision.state(failed.id());
        assertThat(waiting.pending()).isTrue();
        assertThat(waiting.ocrProblem()).isNotEmpty();
        assertThat(vision.pending(List.of(failed.id()))).containsExactly(failed.id());

        assertThat(visionService.readNext()).isTrue();

        Document read = reload(failed);
        assertThat(read.status()).isEqualTo(DocumentStatus.DONE);
        assertThat(read.error()).isEmpty();
        assertThat(read.content()).contains("Stromrechnung vom 14.03.2026");
        assertThat(read.documentDate()).isEqualTo(LocalDate.of(2026, 3, 14));
        assertThat(read.pageCount()).isEqualTo(1);
        assertThat(read.hasThumbnail()).isTrue();
        assertThat(mediaRoot.resolve(read.thumbnail())).exists();
        VisionRepository.State done = vision.state(read.id());
        assertThat(done.pending()).isFalse();
        assertThat(done.textByAi()).isTrue();
        assertThat(request.get()).contains("\"images\":[\"").contains("Lies den gesamten Text");
        assertThat(history.changesOf(ChangeLog.DOCUMENT, read.id(), 10)).extracting(History::describe)
                .contains("Text von der KI gelesen: 1 Seite");
        assertThat(visionService.readNext()).isFalse();
    }

    @Test
    void withoutLanguageModelTheDocumentStaysFailed() throws Exception {
        Document failed = failedScan();
        assertThat(vision.state(failed.id()).pending()).isFalse();
        assertThat(visionService.readNext()).isFalse();
    }

    @Test
    void aModelWithoutVisionGivesUpAtOnce() throws Exception {
        ollama(500, "{\"error\":\"model does not support images\"}");
        Document failed = failedScan();
        assertThat(visionService.readNext()).isTrue();
        Document still = reload(failed);
        assertThat(still.status()).isEqualTo(DocumentStatus.FAILED);
        assertThat(still.error()).contains("Auch die KI konnte den Text nicht lesen").contains("keine Bilder");
        assertThat(vision.state(failed.id()).pending()).isFalse();
    }

    @Test
    void anUnreachableModelIsTriedThreeTimes() throws Exception {
        ollama(500, "{\"error\":\"model runner has unexpectedly stopped\"}");
        Document failed = failedScan();
        for (int attempt = 1; attempt < 3; attempt++) {
            assertThat(visionService.readNext()).isTrue();
            assertThat(vision.state(failed.id()).pending()).isTrue();
            // Pause nach dem Ausfall.
            assertThat(visionService.readNext()).isFalse();
            aiAssignment.forget();
        }
        assertThat(visionService.readNext()).isTrue();
        assertThat(vision.state(failed.id()).pending()).isFalse();
        assertThat(reload(failed).error()).contains("3-mal ausgefallen");
    }

    @Test
    void anEmptyPageIsNoText() throws Exception {
        readingModel("");
        Document failed = failedScan();
        visionService.readNext();
        assertThat(reload(failed).status()).isEqualTo(DocumentStatus.FAILED);
        assertThat(reload(failed).error()).contains("keinen Text gefunden");
    }

    @Test
    void readingCanBeRequestedForFailedDocumentsWithoutText() throws Exception {
        Document failed = failedScan();
        Document done = document("fertig").content("Text").create();
        assertThat(vision.request(List.of(failed.id(), done.id()))).isEqualTo(1);
        VisionRepository.State state = vision.state(failed.id());
        assertThat(state.pending()).isTrue();
        assertThat(state.ocrProblem()).startsWith("OCR fehlgeschlagen");
    }

    @Test
    void aSuccessfulReprocessingForgetsTheReading() throws Exception {
        readingModel(READ);
        Document failed = failedScan();
        visionService.readNext();
        assertThat(vision.state(failed.id()).textByAi()).isTrue();

        properties.setOcrLanguages("deu+eng");
        documents.requeue(new Long[] {failed.id()});
        assertThat(pipeline.processNext()).isTrue();
        assertThat(reload(failed).status()).isEqualTo(DocumentStatus.DONE);
        assertThat(vision.state(failed.id())).isEqualTo(VisionRepository.State.NONE);
        assertThat(calls.get()).isEqualTo(1);
    }
}
