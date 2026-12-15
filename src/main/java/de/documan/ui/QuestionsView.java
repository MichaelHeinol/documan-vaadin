package de.documan.ui;

import java.util.List;
import java.util.Optional;

import com.vaadin.flow.component.AttachEvent;
import com.vaadin.flow.component.DetachEvent;
import com.vaadin.flow.component.Key;
import com.vaadin.flow.component.KeyModifier;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.html.Anchor;
import com.vaadin.flow.component.html.Article;
import com.vaadin.flow.component.html.Aside;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.H1;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.Header;
import com.vaadin.flow.component.html.ListItem;
import com.vaadin.flow.component.html.NativeButton;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.html.Section;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.html.UnorderedList;
import com.vaadin.flow.component.textfield.TextArea;
import com.vaadin.flow.router.BeforeEnterEvent;
import com.vaadin.flow.router.BeforeEnterObserver;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import com.vaadin.flow.shared.Registration;

import de.documan.repo.QuestionRepository;
import de.documan.repo.QuestionRepository.Conversation;
import de.documan.repo.QuestionRepository.Question;
import de.documan.repo.QuestionRepository.Source;
import de.documan.service.ai.QuestionService;
import de.documan.web.Fmt;
import jakarta.annotation.security.PermitAll;

/** Fragen an die Dokumente: Unterhaltungen mit dem Sprachmodell, jeder Benutzer sieht nur seine eigenen. */
@Route(value = "fragen", layout = MainLayout.class)
@PageTitle("Fragen · DocuMan")
@PermitAll
public class QuestionsView extends Div implements BeforeEnterObserver {

    static final int CONVERSATIONS = 30;
    private static final int POLL_MILLIS = 2500;
    static final List<String> EXAMPLES = List.of("Wann läuft meine Kfz-Versicherung ab?",
            "Wie hoch war die letzte Stromrechnung?", "Welche Kündigungsfrist hat mein Mobilfunkvertrag?");

    private final QuestionService service;
    private final QuestionRepository questions;
    private final Fmt fmt;
    private final String username = Ui.username();
    private Long current;
    private String shownState = "";
    private Registration polling;
    private TextArea input;

    public QuestionsView(QuestionService service, QuestionRepository questions, Fmt fmt) {
        this.service = service;
        this.questions = questions;
        this.fmt = fmt;
    }

    @Override
    public void beforeEnter(BeforeEnterEvent event) {
        List<String> values = event.getLocation().getQueryParameters().getParameters()
                .getOrDefault("unterhaltung", List.of());
        String value = values.isEmpty() ? "" : values.getFirst().strip();
        current = value.matches("\\d{1,18}") ? Long.valueOf(value) : null;
        render();
    }

    @Override
    protected void onAttach(AttachEvent event) {
        UI ui = event.getUI();
        // Solange eine Antwort aussteht, fragt die Seite regelmäßig nach. Danach ruht sie.
        polling = ui.addPollListener(poll -> {
            if (!state().equals(shownState)) {
                String draft = input == null ? "" : input.getValue();
                render();
                if (input != null) {
                    input.setValue(draft);
                }
            }
        });
        updatePolling(ui);
    }

    @Override
    protected void onDetach(DetachEvent event) {
        if (polling != null) {
            polling.remove();
            polling = null;
        }
        event.getUI().setPollInterval(-1);
    }

    private List<Question> conversation() {
        return current == null ? List.of() : questions.conversation(username, current);
    }

    /** Status und Warteplatz aller Fragen der Unterhaltung, um Änderungen zu erkennen. */
    private String state() {
        StringBuilder state = new StringBuilder();
        for (Question question : conversation()) {
            state.append(question.id()).append(question.status())
                    .append(question.open() ? questions.waitingBefore(question.id()) : 0).append(';');
        }
        return state.toString();
    }

    private void updatePolling(UI ui) {
        boolean open = conversation().stream().anyMatch(Question::open);
        ui.setPollInterval(open ? POLL_MILLIS : -1);
    }

    private void render() {
        removeAll();
        List<Question> conversation = conversation();
        if (current != null && conversation.isEmpty()) {
            current = null;
        }
        shownState = state();
        getUI().ifPresent(this::updatePolling);

        Div title = new Div(new H1("Fragen an die Dokumente"), new Paragraph("Die KI sucht passende Dokumente "
                + "heraus und antwortet daraus. Prüfen Sie wichtige Angaben in den genannten Dokumenten."));
        Header head = new Header(title);
        head.setClassName("page-head");
        if (current != null) {
            Anchor fresh = Ui.link("fragen", "Neue Unterhaltung");
            fresh.setClassName("button");
            head.add(fresh);
        }
        add(head);

        if (!service.available()) {
            add(Ui.div("notice", Ui.icon("alert"), new Span("Dafür braucht DocuMan ein Sprachmodell. Ein "
                    + "Administrator richtet es mit OLLAMA_URL in der .env ein.")));
            return;
        }

        Section chat = new Section();
        chat.setClassName("ask-chat");
        chat.getElement().setAttribute("aria-label", "Unterhaltung");
        if (conversation.isEmpty()) {
            Div examples = Ui.div("ask-examples");
            for (String example : EXAMPLES) {
                NativeButton button = new NativeButton(example, click -> {
                    input.setValue(example);
                    input.focus();
                });
                button.setClassName("button small");
                examples.add(button);
            }
            chat.add(DocumentsView.emptyState("chat", "Was möchten Sie wissen?", "Fragen Sie nach Fristen, "
                    + "Beträgen, Nummern oder Inhalten. Eine Antwort dauert meist eine halbe bis ganze Minute.",
                    examples));
        }
        for (Question question : conversation) {
            chat.add(turn(question));
        }
        chat.add(form());

        Div layout = Ui.div("ask-layout", chat);
        List<Conversation> conversations = questions.conversations(username, CONVERSATIONS);
        if (!conversations.isEmpty()) {
            layout.add(history(conversations));
        }
        add(layout);
        Optional<Question> last = conversation.isEmpty() ? Optional.empty() : Optional.of(conversation.getLast());
        last.ifPresent(question -> chat.getElement().executeJs(
                "requestAnimationFrame(() => document.getElementById($0)?.scrollIntoView({block: 'start'}))",
                "frage-" + question.id()));
    }

    private Article turn(Question question) {
        Article turn = new Article();
        turn.setClassName("ask-turn");
        turn.setId("frage-" + question.id());
        turn.add(Ui.paragraph("ask-question", question.text()));
        if (question.open()) {
            int waiting = questions.waitingBefore(question.id());
            String text = question.running() ? "Die KI liest die passenden Dokumente …"
                    : waiting > 0 ? "Wartet, vor dieser Frage " + (waiting == 1 ? "ist noch eine"
                            : "sind noch " + waiting) + " an der Reihe …"
                    : "Wartet auf die KI …";
            Span dots = new Span(new Span(), new Span(), new Span());
            dots.setClassName("ask-dots");
            dots.getElement().setAttribute("aria-hidden", "true");
            Paragraph thinking = new Paragraph(dots, new Span(text));
            thinking.setClassName("ask-thinking");
            Div answer = Ui.div("ask-answer", thinking);
            answer.getElement().setAttribute("aria-live", "polite");
            turn.add(answer);
        } else if (question.failed()) {
            turn.add(Ui.div("ask-answer failed", new Paragraph(question.error())));
        } else {
            Div answer = Ui.div("ask-answer", Ui.paragraph("ask-text", question.answer()));
            List<Source> sources = questions.sources(question.sources());
            if (!sources.isEmpty()) {
                UnorderedList list = new UnorderedList();
                list.setClassName("ask-sources");
                list.getElement().setAttribute("aria-label", "Quellen");
                for (Source source : sources) {
                    Anchor link = Ui.link("dokumente/" + source.id(), Ui.icon("file"),
                            Ui.span("ask-source-title", source.title()));
                    if (!source.detail().isEmpty()) {
                        link.add(Ui.span("muted", source.detail()));
                    }
                    list.add(new ListItem(link));
                }
                answer.add(list);
            }
            if (question.seconds() > 0) {
                answer.add(Ui.paragraph("ask-meta", "Antwort nach " + question.seconds() + " s"));
            }
            turn.add(answer);
        }
        return turn;
    }

    private Div form() {
        input = new TextArea();
        input.setAriaLabel("Frage");
        input.setPlaceholder(current != null ? "Nachfrage stellen …" : "Frage an Ihre Dokumente …");
        input.setMaxLength(QuestionService.MAX_LENGTH);
        input.setMinRows(2);
        Button send = Ui.primary("Fragen", this::ask);
        send.setIcon(Ui.icon("chat"));
        input.addKeyDownListener(Key.ENTER, press -> ask(), KeyModifier.CONTROL);
        input.addKeyDownListener(Key.ENTER, press -> ask(), KeyModifier.META);
        return Ui.div("ask-form", input, send);
    }

    private void ask() {
        try {
            Question question = service.ask(username, current, input.getValue());
            if (current == null || current != question.conversationId()) {
                Ui.navigate("fragen?unterhaltung=" + question.conversationId());
            } else {
                render();
            }
        } catch (QuestionService.RejectedException rejected) {
            Ui.error(rejected.getMessage());
        }
    }

    private Aside history(List<Conversation> conversations) {
        Aside aside = new Aside();
        aside.setClassName("ask-history");
        aside.getElement().setAttribute("aria-label", "Frühere Unterhaltungen");
        UnorderedList list = new UnorderedList();
        for (Conversation conversation : conversations) {
            String when = fmt.shortDateTime(conversation.lastAsked())
                    + (conversation.questions() > 1 ? " · " + conversation.questions() + " Fragen" : "");
            Anchor link = Ui.link("fragen?unterhaltung=" + conversation.id(),
                    Ui.span("ask-history-title", conversation.title()), Ui.span("muted", when));
            if (current != null && conversation.id() == current) {
                link.getElement().setAttribute("aria-current", "page");
            }
            list.add(new ListItem(link));
        }
        aside.add(new H2("Frühere Unterhaltungen"), list);
        if (current != null) {
            long conversation = current;
            Button delete = Ui.danger("Unterhaltung löschen", () -> Ui.confirm("Diese Unterhaltung löschen?",
                    "Löschen", () -> {
                        questions.deleteConversation(username, conversation);
                        Ui.success("Unterhaltung gelöscht.");
                        Ui.navigate("fragen");
                    }));
            aside.add(delete);
        }
        aside.add(Ui.paragraph("muted ask-retention", "Fragen bleiben " + QuestionService.RETENTION_DAYS
                + " Tage gespeichert und sind nur für Sie sichtbar."));
        return aside;
    }

}
