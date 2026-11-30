package de.documan;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.sun.net.httpserver.HttpServer;

import de.documan.domain.Document;
import de.documan.domain.DocumentStatus;
import de.documan.domain.MasterItem;
import de.documan.domain.MasterKind;
import de.documan.repo.AiRepository;
import de.documan.repo.ReviewRepository;
import de.documan.service.Filters;
import de.documan.service.QueryParams;
import de.documan.service.ai.ReviewService;

/** „Zuordnung prüfen“: Die KI schlägt für zugeordnete Dokumente Änderungen vor, übernommen wird nur Bestätigtes. */
class ReviewTests extends IntegrationTest {

    private static final String POWER = "Stadtwerke Musterstadt Stromrechnung Kundennummer 4711815 Verbrauch "
            + "Kilowattstunden Abschlag Zählerstand Netzentgelt Arbeitspreis Grundpreis";
    private static final String XRAY = "Radiologische Praxis Befund Röntgen Thorax Patientin Aufnahme Befundbericht "
            + "Überweisung Strahlenschutz Radiologie Diagnose";

    @Autowired
    ReviewService review;
    @Autowired
    ReviewRepository reviews;
    @Autowired
    AiRepository ai;
    @Autowired
    Filters filters;

    private HttpServer server;

    @BeforeEach
    void enableLearning() {
        properties.setAiLearning(true);
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    private record Known(MasterItem town, MasterItem invoice, MasterItem power, MasterItem practice,
            MasterItem finding) {
    }

    private Known examples() {
        MasterItem town = correspondent("Stadtwerke Musterstadt");
        MasterItem invoice = documentType("Rechnung");
        MasterItem power = tag("Strom", "#d97706");
        MasterItem practice = correspondent("Radiologie Brühl");
        MasterItem finding = documentType("Befund");
        category("Finanzen", invoice);
        category("Gesundheit", finding);
        for (int month = 1; month <= 3; month++) {
            document("Strom " + month).content(POWER + " Monat " + month).correspondent(town).type(invoice).tag(power)
                    .create();
            document("Befund " + month).content(XRAY + " Termin " + month).correspondent(practice).type(finding)
                    .create();
        }
        return new Known(town, invoice, power, practice, finding);
    }

    private void ollama(String json) throws IOException {
        String content = json.replace("\\", "\\\\").replace("\"", "\\\"");
        ollama(200, "{\"message\":{\"role\":\"assistant\",\"content\":\"" + content + "\"},\"done\":true}");
    }

    private void ollama(int status, String answer) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/chat", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] body = answer.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        properties.setOllamaUrl("http://127.0.0.1:" + server.getAddress().getPort());
    }

    @Test
    void suggestsChangesWithoutTouchingTheDocument() {
        Known known = examples();
        Document wrong = document("falsch").content(POWER + " Monat 4 Nachzahlung").correspondent(known.practice())
                .type(known.finding()).date("2026-03-14").filed().create();

        assertThat(review.request(List.of(wrong.id()), "anna")).isEqualTo(1);
        assertThat(review.state(wrong.id())).isEqualTo(ReviewRepository.State.WAITING);
        assertThat(review.checkNext()).isTrue();
        assertThat(review.checkNext()).isFalse();
        assertThat(review.state(wrong.id())).isEqualTo(ReviewRepository.State.CHECKED);

        Document unchanged = reload(wrong);
        assertThat(unchanged.correspondentId()).isEqualTo(known.practice().id());
        assertThat(unchanged.documentTypeId()).isEqualTo(known.finding().id());
        assertThat(unchanged.tags()).isEmpty();

        ReviewService.Result result = review.result(unchanged).orElseThrow();
        assertThat(result.changes()).extracting(ReviewService.Change::field)
                .containsExactly(ReviewService.CORRESPONDENT, ReviewService.TYPE);
        assertThat(result.changes().getFirst().before()).isEqualTo("Radiologie Brühl");
        assertThat(result.changes().getFirst().after()).isEqualTo("Stadtwerke Musterstadt");
        assertThat(result.tags()).extracting(change -> change.tag().name()).containsExactly("Strom");
        assertThat(result.unchanged().folders()).containsExactly("Gesundheit");
        assertThat(result.unchanged().file()).isEqualTo("Radiologie Brühl_Befund_20260314.pdf");
        assertThat(result.all().folders()).containsExactly("Finanzen");
        assertThat(result.all().file()).isEqualTo("Stadtwerke Musterstadt_Rechnung_20260314.pdf");
        assertThat(result.location(Set.of(ReviewService.TYPE)).file()).isEqualTo("Radiologie Brühl_Rechnung_20260314.pdf");
        assertThat(result.locations()).hasSize(4);
        assertThat(review.open(List.of(wrong.id()))).containsExactly(wrong.id());
        assertThat(documents.navigationCounts().review()).isEqualTo(1);
    }

    @Test
    void appliesOnlyWhatWasConfirmed() {
        Known known = examples();
        Document wrong = document("falsch").content(POWER + " Monat 4 Nachzahlung").correspondent(known.practice())
                .type(known.finding()).date("2026-03-14").filed().create();
        review.request(List.of(wrong.id()), "anna");
        review.checkNext();

        int applied = review.apply(wrong.id(), List.of(ReviewService.TYPE),
                List.of(known.power().id(), known.town().id()));

        assertThat(applied).isEqualTo(2);
        Document changed = reload(wrong);
        assertThat(changed.correspondentId()).isEqualTo(known.practice().id());
        assertThat(changed.documentTypeId()).isEqualTo(known.invoice().id());
        assertThat(changed.categoryName()).isEqualTo("Finanzen");
        assertThat(changed.tags()).extracting(MasterItem::name).containsExactly("Strom");
        assertThat(changed.title()).isEqualTo("Radiologie Brühl_Rechnung_20260314");
        assertThat(ai.aiFields(wrong.id())).isEmpty();
        assertThat(ai.aiTagIds(wrong.id())).isEmpty();
        assertThat(reviews.find(wrong.id())).isEmpty();
        assertThat(jdbc.sql("SELECT file_sync_pending FROM document WHERE id = ?").param(wrong.id())
                .query(Boolean.class).single()).isTrue();
    }

    @Test
    void discardingKeepsEverything() {
        Known known = examples();
        Document wrong = document("falsch").content(POWER).correspondent(known.practice()).filed().create();
        review.request(List.of(wrong.id()), "anna");
        review.checkNext();
        review.discard(wrong.id());
        assertThat(reload(wrong).correspondentId()).isEqualTo(known.practice().id());
        assertThat(review.state(wrong.id())).isEqualTo(ReviewRepository.State.NONE);
        assertThat(review.apply(wrong.id(), List.of(ReviewService.CORRESPONDENT), List.of())).isZero();
    }

    @Test
    void aFittingAssignmentNeedsNoChange() {
        Known known = examples();
        Document right = document("richtig").content(POWER + " Monat 4").correspondent(known.town())
                .type(known.invoice()).tag(known.power()).filed().create();
        review.request(List.of(right.id()), "anna");
        review.checkNext();
        ReviewService.Result result = review.result(reload(right)).orElseThrow();
        assertThat(result.isEmpty()).isTrue();
        assertThat(review.open(List.of(right.id()))).isEmpty();
        assertThat(documents.navigationCounts().review()).isZero();
    }

    @Test
    void onlyProcessedDocumentsAreChecked() {
        Document waiting = document("wartet").status(DocumentStatus.PENDING).create();
        Document failed = document("kaputt").status(DocumentStatus.FAILED).create();
        assertThat(review.request(List.of(waiting.id(), failed.id()), "anna")).isZero();
        assertThat(review.checkNext()).isFalse();
    }

    @Test
    void theLanguageModelAddsDateNewSenderAndCategory() throws IOException {
        properties.setAiLearning(false);
        MasterItem invoice = documentType("Rechnung");
        MasterItem bank = subcategory(category("Finanzen"), "Bank");
        MasterItem other = correspondent("Alte Firma");
        ollama("{\"absender\":\"Neue Firma GmbH\",\"dokumenttyp\":\"Rechnung\",\"kategorie\":\"Finanzen / Bank\","
                + "\"tags\":[],\"datum\":\"2026-03-14\"}");
        Document wrong = document("scan").content("Rechnung der Neue Firma GmbH vom 14.03.2026").correspondent(other)
                .type(invoice).filed().create();

        review.request(List.of(wrong.id()), "anna");
        assertThat(review.checkNext()).isTrue();
        ReviewService.Result result = review.result(reload(wrong)).orElseThrow();
        assertThat(result.changes()).extracting(ReviewService.Change::field)
                .containsExactly(ReviewService.CORRESPONDENT, ReviewService.CATEGORY, ReviewService.DATE);
        assertThat(result.changes().getFirst().after()).isEqualTo("Neue Firma GmbH (neu)");
        assertThat(result.all().folders()).containsExactly("Finanzen", "Bank");
        assertThat(result.all().file()).isEqualTo("Neue Firma GmbH_Rechnung_20260314.pdf");
        assertThat(master.all(MasterKind.CORRESPONDENT)).extracting(MasterItem::name).doesNotContain("Neue Firma GmbH");

        review.apply(wrong.id(), List.of(ReviewService.CORRESPONDENT, ReviewService.CATEGORY, ReviewService.DATE),
                List.of());
        Document changed = reload(wrong);
        assertThat(changed.correspondentName()).isEqualTo("Neue Firma GmbH");
        assertThat(changed.ownCategoryId()).isEqualTo(bank.id());
        assertThat(changed.documentDate()).isEqualTo(LocalDate.of(2026, 3, 14));
        assertThat(ai.status().modelOkAt()).isNotNull();
    }

    @Test
    void aFailingLanguageModelMakesTheReviewWait() throws IOException {
        properties.setAiLearning(false);
        ollama(500, "{\"error\":\"model runner has unexpectedly stopped\"}");
        Document document = document("scan").content(POWER).filed().create();
        review.request(List.of(document.id()), "anna");
        assertThat(review.languageModelProblem()).isEmpty();

        for (int attempt = 1; attempt < 3; attempt++) {
            assertThat(review.checkNext()).isTrue();
            assertThat(review.state(document.id())).isEqualTo(ReviewRepository.State.WAITING);
            assertThat(review.languageModelProblem()).hasValueSatisfying(problem -> assertThat(problem)
                    .contains("500").contains("unexpectedly stopped"));
            // Während der Pause des Sprachmodells wartet die Prüfung.
            assertThat(review.checkNext()).isFalse();
            aiAssignment.forget();
        }
        assertThat(review.checkNext()).isTrue();
        assertThat(review.state(document.id())).isEqualTo(ReviewRepository.State.CHECKED);
        assertThat(review.result(reload(document)).orElseThrow().note()).contains("3-mal ausgefallen")
                .contains("unexpectedly stopped");

        review.request(List.of(document.id()), "anna");
        assertThat(review.checkNext()).isFalse();
        aiAssignment.forget();
        assertThat(review.checkNext()).isTrue();
        assertThat(review.state(document.id())).isEqualTo(ReviewRepository.State.WAITING);
    }

    @Test
    void withoutLanguageModelTheNoteSaysSo() {
        properties.setAiLearning(false);
        Document document = document("scan").content(POWER).filed().create();
        review.request(List.of(document.id()), "anna");
        review.checkNext();
        ReviewService.Result result = review.result(reload(document)).orElseThrow();
        assertThat(result.isEmpty()).isTrue();
        assertThat(result.note()).contains("abgeschaltet");
    }

    @Test
    void theListShowsOpenReviews() {
        Known known = examples();
        Document wrong = document("falsch").content(POWER + " Monat 4").correspondent(known.practice()).filed()
                .create();
        Document waiting = document("wartet").content(XRAY).filed().create();
        review.request(List.of(wrong.id()), "anna");
        review.checkNext();
        review.request(List.of(waiting.id()), "anna");
        var selection = filters.apply(new QueryParams(java.util.Map.of("view", new String[] {"review"})))
                .selection();
        assertThat(documents.ids(selection)).containsExactlyInAnyOrder(wrong.id(), waiting.id());
        assertThat(review.nextWithProposals(waiting.id())).contains(wrong.id());
        assertThat(review.nextWithProposals(wrong.id())).isEmpty();
    }
}
