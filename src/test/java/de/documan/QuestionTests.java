package de.documan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.sun.net.httpserver.HttpServer;

import de.documan.domain.Document;
import de.documan.repo.QuestionRepository;
import de.documan.repo.QuestionRepository.Question;
import de.documan.repo.UserRepository;
import de.documan.service.ai.QuestionService;

/** Fragen an die Dokumente: Suche, Auszüge für das Sprachmodell, Antwort mit Quellen und Unterhaltungen. */
class QuestionTests extends IntegrationTest {

    @Autowired
    QuestionService service;
    @Autowired
    QuestionRepository questions;
    @Autowired
    UserRepository users;

    private HttpServer server;
    private final AtomicReference<String> request = new AtomicReference<>("");
    private final AtomicInteger calls = new AtomicInteger();

    @AfterEach
    void stopServer() {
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

    /** Das Modell antwortet mit diesem JSON-Objekt. */
    private void answering(String json) throws IOException {
        String content = json.replace("\\", "\\\\").replace("\"", "\\\"");
        ollama(200, "{\"message\":{\"role\":\"assistant\",\"content\":\"" + content + "\"},\"done\":true}");
    }

    private Document insurance() {
        return document("Versicherungsschein Kfz").correspondent(correspondent("Muster Versicherung AG"))
                .date(LocalDate.of(2026, 1, 15))
                .content("Ihre Kfz-Versicherung für das Fahrzeug M-AB 123. Vertragsbeginn 01.01.2026, "
                        + "Ablauf 31.12.2027. Jahresbeitrag 420,00 Euro.")
                .create();
    }

    private Question asked(String username, Long conversation, String text) throws Exception {
        return service.ask(username, conversation, text);
    }

    private Question reloaded(Question question) {
        return questions.find(question.username(), question.id()).orElseThrow();
    }

    @Test
    void answersFromTheMatchingDocumentsAndNamesItsSources() throws Exception {
        Document insurance = insurance();
        Document electricity = document("Stromrechnung").content("Stadtwerke Musterstadt Strom 120,00 Euro").create();
        answering("{\"antwort\":\"Die Kfz-Versicherung läuft bis 31.12.2027.\",\"quellen\":["
                + insurance.id() + ",999]}");

        Question question = asked("anna", null, "Wann läuft meine Kfz-Versicherung ab?");
        assertThat(question.open()).isTrue();
        assertThat(question.conversationId()).isEqualTo(question.id());
        assertThat(service.answerNext()).isTrue();

        Question answered = reloaded(question);
        assertThat(answered.status()).isEqualTo(QuestionRepository.DONE);
        assertThat(answered.answer()).isEqualTo("Die Kfz-Versicherung läuft bis 31.12.2027.");
        // Nur Dokumente, die das Modell auch gesehen hat, gelten als Quelle.
        assertThat(answered.sources()).containsExactly(insurance.id());
        assertThat(answered.answeredAt()).isNotNull();
        assertThat(request.get()).contains("### Dokument " + insurance.id()).contains("Ablauf 31.12.2027")
                .contains("Absender: Muster Versicherung AG").contains("Datum: 15.01.2026")
                .contains("Frage: Wann läuft meine Kfz-Versicherung ab?").contains("\"antwort\"")
                .doesNotContain("### Dokument " + electricity.id());
        assertThat(questions.sources(answered.sources())).extracting(QuestionRepository.Source::detail)
                .containsExactly("Muster Versicherung AG · 15.01.2026");
        assertThat(service.answerNext()).isFalse();
    }

    @Test
    void withoutMatchingDocumentsTheModelIsNotAsked() throws Exception {
        insurance();
        answering("{\"antwort\":\"egal\",\"quellen\":[]}");
        Question question = asked("anna", null, "Wo ist das Zebra?");
        assertThat(service.answerNext()).isTrue();
        assertThat(reloaded(question).answer()).isEqualTo(QuestionService.NOTHING_FOUND);
        assertThat(calls.get()).isZero();
    }

    @Test
    void compoundWordsAreSplitWhenTheSearchFindsTooLittle() throws Exception {
        Document notice = document("Bescheid für 2024").correspondent(correspondent("Finanzamt Brühl"))
                .content("Festgesetzte Einkommensteuer 8.412,00 Euro. Erstattung 888,00 Euro.").create();
        answering("{\"antwort\":\"888,00 Euro.\",\"quellen\":[" + notice.id() + "]}");
        Question question = asked("anna", null, "Wie hoch ist die Steuererstattung?");
        assertThat(service.answerNext()).isTrue();
        assertThat(reloaded(question).sources()).containsExactly(notice.id());
        assertThat(request.get()).contains("### Dokument " + notice.id());
        assertThat(QuestionService.compoundParts(List.of("steuererstatt", "rent"))).contains("steuer", "erstatt")
                .doesNotContain("rent").allMatch(part -> part.length() >= 5);
    }

    @Test
    void longDocumentsShowTheBeginningAndTheMatchingPassages() throws Exception {
        String filler = "Allgemeine Bedingungen ohne Bezug zur Frage. ".repeat(120);
        Document contract = document("Mobilfunkvertrag").content("Mobilfunkvertrag Tarif Basis. " + filler
                + "Die Kündigungsfrist beträgt drei Monate zum Ende der Laufzeit. " + filler).create();
        answering("{\"antwort\":\"Drei Monate.\",\"quellen\":[" + contract.id() + "]}");
        asked("anna", null, "Welche Kündigungsfrist hat der Mobilfunkvertrag?");
        assertThat(service.answerNext()).isTrue();
        String prompt = request.get();
        assertThat(prompt).contains("Mobilfunkvertrag Tarif Basis").contains("Kündigungsfrist beträgt drei Monate")
                .contains("[…]");
        assertThat(prompt.length()).isLessThan(8000);
    }

    @Test
    void followUpsSeeTheConversationAndItsSources() throws Exception {
        Document insurance = insurance();
        answering("{\"antwort\":\"Bis 31.12.2027.\",\"quellen\":[" + insurance.id() + "]}");
        Question first = asked("anna", null, "Wann läuft meine Kfz-Versicherung ab?");
        service.answerNext();

        answering("{\"antwort\":\"420,00 Euro im Jahr.\",\"quellen\":[" + insurance.id() + "]}");
        Question second = asked("anna", first.conversationId(), "Und was kostet sie?");
        assertThat(second.conversationId()).isEqualTo(first.conversationId());
        service.answerNext();

        assertThat(reloaded(second).answer()).isEqualTo("420,00 Euro im Jahr.");
        assertThat(request.get()).contains("Bisheriges Gespräch").contains("Antwort: Bis 31.12.2027.")
                .contains("### Dokument " + insurance.id()).contains("Frage: Und was kostet sie?");
        assertThat(questions.conversation("anna", first.conversationId())).hasSize(2);
        assertThat(questions.conversations("anna", 10)).singleElement()
                .satisfies(conversation -> {
                    assertThat(conversation.title()).isEqualTo("Wann läuft meine Kfz-Versicherung ab?");
                    assertThat(conversation.questions()).isEqualTo(2);
                });
    }

    @Test
    void everyoneSeesOnlyTheirOwnQuestions() throws Exception {
        insurance();
        answering("{\"antwort\":\"Bis 31.12.2027.\",\"quellen\":[]}");
        Question anna = asked("anna", null, "Wann läuft die Kfz-Versicherung ab?");
        assertThat(questions.find("bert", anna.id())).isEmpty();
        assertThat(questions.conversation("bert", anna.conversationId())).isEmpty();
        assertThat(questions.conversations("bert", 10)).isEmpty();
        // Eine fremde Unterhaltung lässt sich nicht fortsetzen, es beginnt eine neue.
        Question bert = asked("bert", anna.conversationId(), "Und was kostet sie?");
        assertThat(bert.conversationId()).isEqualTo(bert.id());
        assertThat(questions.deleteConversation("bert", anna.conversationId())).isZero();
        assertThat(questions.deleteConversation("anna", anna.conversationId())).isEqualTo(1);
    }

    @Test
    void anUnreachableModelFailsTheQuestionAndPausesTheBackgroundWork() throws Exception {
        insurance();
        ollama(500, "{\"error\":\"model runner has unexpectedly stopped\"}");
        Question question = asked("anna", null, "Wann läuft die Kfz-Versicherung ab?");
        assertThat(service.answerNext()).isTrue();
        Question failed = reloaded(question);
        assertThat(failed.failed()).isTrue();
        assertThat(failed.error()).isEqualTo(QuestionService.UNAVAILABLE);
        assertThat(aiAssignment.languageModelReady()).isFalse();

        // Wer wartet, wird trotz der Pause bedient.
        answering("{\"antwort\":\"Bis 31.12.2027.\",\"quellen\":[]}");
        Question again = asked("anna", question.conversationId(), "Wann läuft die Kfz-Versicherung ab?");
        assertThat(service.answerNext()).isTrue();
        assertThat(reloaded(again).answer()).isEqualTo("Bis 31.12.2027.");
        assertThat(aiAssignment.languageModelReady()).isTrue();
    }

    @Test
    void questionsAreChecked() throws Exception {
        assertThatThrownBy(() -> asked("anna", null, "Frage")).hasMessage(QuestionService.NOT_CONFIGURED);
        answering("{\"antwort\":\"\",\"quellen\":[]}");
        assertThatThrownBy(() -> asked("anna", null, "   ")).hasMessageContaining("Bitte eine Frage");
        assertThatThrownBy(() -> asked("anna", null, "x".repeat(QuestionService.MAX_LENGTH + 1)))
                .hasMessageContaining("zu lang");
        for (int index = 0; index < QuestionService.MAX_OPEN; index++) {
            asked("anna", null, "Frage " + index);
        }
        assertThatThrownBy(() -> asked("anna", null, "Noch eine")).hasMessageContaining("warten noch");
        asked("bert", null, "Andere Person");
    }

    @Test
    void anEmptyAnswerFailsTheQuestion() throws Exception {
        insurance();
        answering("{\"antwort\":\" \",\"quellen\":[]}");
        Question question = asked("anna", null, "Wann läuft die Kfz-Versicherung ab?");
        service.answerNext();
        assertThat(reloaded(question).error()).contains("keine Antwort");
    }

    @Test
    void withoutLanguageModelOpenQuestionsFail() throws Exception {
        answering("{\"antwort\":\"\",\"quellen\":[]}");
        Question question = asked("anna", null, "Wann läuft die Kfz-Versicherung ab?");
        properties.setOllamaUrl("");
        assertThat(service.answerNext()).isFalse();
        assertThat(reloaded(question).error()).isEqualTo(QuestionService.NOT_CONFIGURED);
    }

    @Test
    void interruptedQuestionsReturnAndOldOnesAreDeleted() throws Exception {
        answering("{\"antwort\":\"\",\"quellen\":[]}");
        Question question = asked("anna", null, "Wann läuft die Kfz-Versicherung ab?");
        assertThat(questions.claimNext()).isPresent();
        assertThat(reloaded(question).running()).isTrue();
        assertThat(service.recover()).isEqualTo(1);
        assertThat(reloaded(question).status()).isEqualTo(QuestionRepository.QUEUED);
        assertThat(questions.waitingBefore(question.id())).isZero();

        Instant now = Instant.now();
        assertThat(service.purge(now)).isZero();
        assertThat(service.purge(now.plus(QuestionService.RETENTION_DAYS + 1, ChronoUnit.DAYS))).isEqualTo(1);
        assertThat(questions.find("anna", question.id())).isEmpty();
    }

    @Test
    void questionsFollowRenamedUsersAndGoWithDeletedOnes() throws Exception {
        answering("{\"antwort\":\"\",\"quellen\":[]}");
        long id = users.insert("anna", "x", false, true, "anna@example.org");
        Question question = asked("anna", null, "Wann läuft die Kfz-Versicherung ab?");
        users.update(id, "anna.m", false, true, "anna@example.org");
        assertThat(questions.find("anna.m", question.id())).isPresent();
        users.delete(id);
        assertThat(questions.conversations("anna.m", 10)).isEmpty();
    }

    @Test
    void searchPrefersTitleAndSenderAndFindsCompounds() {
        Document bill = document("Stromrechnung Oktober").content("Verbrauch 420 kWh").create();
        Document mention = document("Brief").content("Zur Stromrechnung kommt nichts dazu").create();
        document("Kontoauszug").content("Gutschrift").create();
        List<Long> found = questions.search("Wie hoch war die Stromrechnung?", 5);
        assertThat(found).startsWith(bill.id()).contains(mention.id()).hasSize(2);
        assertThat(questions.search("Strom", 5)).contains(bill.id(), mention.id());
        assertThat(questions.search("wie war die", 5)).isEmpty();
        assertThat(questions.search("C:\\ 'x' & | !", 5)).isEmpty();
    }
}
