package de.documan;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.authentication.event.AuthenticationFailureBadCredentialsEvent;
import org.springframework.security.authentication.event.AuthenticationSuccessEvent;
import org.springframework.security.authentication.event.LogoutSuccessEvent;
import org.springframework.security.core.context.SecurityContextHolder;

import de.documan.domain.Algorithm;
import de.documan.domain.Document;
import de.documan.domain.MasterItem;
import de.documan.domain.MasterKind;
import de.documan.repo.HistoryRepository;
import de.documan.repo.HistoryRepository.ChangeEvent;
import de.documan.repo.HistoryRepository.Filter;
import de.documan.repo.UserRepository;
import de.documan.service.ChangeLog;
import de.documan.service.DocumentService;
import de.documan.service.History;

/** Anmelde- und Änderungslog: was festgehalten wird, von wem, und wie lange. */
class HistoryTests extends IntegrationTest {

    @Autowired
    HistoryRepository history;
    @Autowired
    DocumentService service;
    @Autowired
    UserRepository users;
    @Autowired
    ChangeLog changes;
    @Autowired
    ApplicationEventPublisher events;

    @AfterEach
    void logOut() {
        SecurityContextHolder.clearContext();
    }

    private static void loggedIn(String name) {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken(name, "x", "ROLE_USER"));
    }

    private List<ChangeEvent> documentHistory(Document document) {
        return history.changesOf(ChangeLog.DOCUMENT, document.id(), 100);
    }

    @Test
    void documentChangesKeepEachFieldWithBeforeAndAfter() {
        MasterItem practice = correspondent("Radiologie Brühl");
        MasterItem power = tag("Strom");
        Document document = document("scan").correspondent(practice).date("2026-03-14").create();
        loggedIn("anna");

        service.update(document.id(), "scan", "Stadtwerke Musterstadt", "Rechnung", document.documentDate(), "",
                "bezahlt", List.of(power.id()), "");

        List<ChangeEvent> entries = documentHistory(document);
        assertThat(entries).allSatisfy(entry -> assertThat(entry.username()).isEqualTo("anna"));
        assertThat(entries).extracting(ChangeEvent::field)
                .contains("Absendername", "Dokumenttyp", "Tags", "Notizen", "Titel")
                .doesNotContain("Dokumentdatum", "Kategorie");
        ChangeEvent sender = entries.stream().filter(entry -> entry.field().equals("Absendername")).findFirst()
                .orElseThrow();
        assertThat(sender.before()).isEqualTo("Radiologie Brühl");
        assertThat(sender.after()).isEqualTo("Stadtwerke Musterstadt");
        assertThat(sender.objectLabel()).startsWith("Stadtwerke Musterstadt_Rechnung_");
        assertThat(History.describe(sender)).isEqualTo("Absendername: Radiologie Brühl → Stadtwerke Musterstadt");
        // Neue Stammdaten aus dem Freitext landen ebenfalls im Log.
        assertThat(history.changes(Filter.ALL, 100, 0)).anySatisfy(entry -> {
            assertThat(entry.area()).isEqualTo(ChangeLog.MASTER);
            assertThat(entry.objectLabel()).isEqualTo("Dokumenttyp „Rechnung“");
        });
    }

    @Test
    void bulkActionsFilingAndDeletingAreRecorded() {
        Document first = document("eins").create();
        Document second = document("zwei").create();
        loggedIn("chef");

        service.addTag(List.of(first.id(), second.id()), "Steuer");
        service.file(List.of(first.id()));
        service.delete(reload(second));

        assertThat(documentHistory(first)).extracting(History::describe)
                .contains("Tags: – → Steuer", "Ablage: Im Eingang → Abgelegt");
        assertThat(documentHistory(second)).extracting(ChangeEvent::action).contains("gelöscht");
        assertThat(documentHistory(second).getFirst().objectLabel()).isEqualTo("zwei");
    }

    @Test
    void withoutLoginTheSystemIsTheAuthor() throws Exception {
        Document imported = add(Samples.textPdf("Rechnung"), "rechnung.pdf");
        ChangeEvent entry = documentHistory(imported).getFirst();
        assertThat(entry.username()).isEqualTo(ChangeLog.SYSTEM);
        assertThat(History.describe(entry)).isEqualTo("eingelesen (Hochgeladen): rechnung.pdf");
    }

    @Test
    void masterDataUsersAndSettingsAreRecorded() {
        loggedIn("chef");
        long id = master.insert(MasterKind.TAG, "Strom", Algorithm.NONE, "", true, "#d97706");
        master.update(MasterKind.TAG, id, "Energie", Algorithm.NONE, "", true, "#2563eb");
        master.delete(MasterKind.TAG, id);
        long user = users.insert("bernd", "x", false, true, "bernd@example.test");
        users.update(user, "bernd", true, true, "bernd@example.test");

        List<String> described = history.changes(Filter.ALL, 100, 0).stream()
                .map(entry -> entry.objectLabel() + ": " + History.describe(entry)).toList();
        assertThat(described).contains("Tag „Strom“: angelegt", "Tag „Energie“: Name: Strom → Energie",
                "Tag „Energie“: Farbe: #d97706 → #2563eb", "Tag „Energie“: gelöscht", "Benutzer „bernd“: angelegt",
                "Benutzer „bernd“: Administrator: nein → ja");

        // Wer sein Passwort ohne Anmeldung über einen Link setzt, steht selbst als Urheber da.
        SecurityContextHolder.clearContext();
        users.setPassword(user, "neu");
        ChangeEvent password = history.changes(Filter.ALL, 1, 0).getFirst();
        assertThat(password.action()).isEqualTo("Passwort geändert");
        assertThat(password.username()).isEqualTo("bernd");
        assertThat(password.before() + password.after()).doesNotContain("neu");
    }

    @Test
    void loginsFailuresAndLogoutsAreRecorded() {
        TestingAuthenticationToken anna = new TestingAuthenticationToken("anna", "x");
        events.publishEvent(new AuthenticationSuccessEvent(anna));
        events.publishEvent(new AuthenticationFailureBadCredentialsEvent(anna, new BadCredentialsException("falsch")));
        events.publishEvent(new LogoutSuccessEvent(anna));

        List<HistoryRepository.LoginEvent> logins = history.logins(Filter.ALL, 10, 0);
        assertThat(logins).extracting(HistoryRepository.LoginEvent::outcome)
                .containsExactlyInAnyOrder("login", "failed", "logout");
        assertThat(logins).allSatisfy(login -> assertThat(login.username()).isEqualTo("anna"));
        assertThat(logins).filteredOn(login -> login.outcome().equals("failed"))
                .singleElement().satisfies(login -> assertThat(login.detail())
                        .isEqualTo("Benutzername oder Passwort falsch"));
        assertThat(history.loginCount(new Filter("", "failed", null))).isEqualTo(1);
        assertThat(history.loginCount(new Filter("bernd", "", null))).isZero();
        assertThat(history.usernames()).containsExactly("anna");
    }

    @Test
    void entriesOlderThanTwelveMonthsDisappear() {
        loggedIn("anna");
        changes.record(ChangeLog.SETTINGS, "geändert", null, "Datensicherung");
        changes.login("anna", "login", "", "", "");
        jdbc.sql("UPDATE change_event SET at = now() - interval '400 days'").update();
        jdbc.sql("UPDATE login_event SET at = now() - interval '400 days'").update();
        changes.record(ChangeLog.SETTINGS, "geändert", null, "Übersichtsmail");

        assertThat(changes.purge(Instant.now())).isEqualTo(2);
        assertThat(history.changes(Filter.ALL, 10, 0)).extracting(ChangeEvent::objectLabel)
                .containsExactly("Übersichtsmail");
        assertThat(history.changeCount(new Filter("", "", Instant.now().minus(1, ChronoUnit.DAYS)))).isEqualTo(1);
    }

    @Test
    void labelsForTheHistory() {
        assertThat(History.browser("Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"))
                .isEqualTo("Firefox, Windows");
        assertThat(History.browser("Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 "
                + "(KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1")).isEqualTo("Safari, iOS");
        assertThat(History.area(ChangeLog.MASTER)).isEqualTo("Stammdaten");
        assertThat(History.outcome("failed")).isEqualTo("Fehlgeschlagen");
        assertThat(History.since("unbekannt", Instant.parse("2026-12-31T00:00:00Z")))
                .isEqualTo(Instant.parse("2026-12-01T00:00:00Z"));
    }
}
