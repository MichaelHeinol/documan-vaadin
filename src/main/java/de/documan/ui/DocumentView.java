package de.documan.ui;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.HasValue;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.combobox.ComboBox;
import com.vaadin.flow.component.datepicker.DatePicker;
import com.vaadin.flow.component.details.Details;
import com.vaadin.flow.component.html.Anchor;
import com.vaadin.flow.component.html.DescriptionList;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.checkbox.Checkbox;
import com.vaadin.flow.component.html.H1;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.ListItem;
import com.vaadin.flow.component.html.NativeButton;
import com.vaadin.flow.component.html.NativeLabel;
import com.vaadin.flow.component.html.OrderedList;
import com.vaadin.flow.component.html.UnorderedList;
import com.vaadin.flow.component.html.IFrame;
import com.vaadin.flow.component.html.Image;
import com.vaadin.flow.component.html.Pre;
import com.vaadin.flow.component.html.Section;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.textfield.TextArea;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.data.renderer.ComponentRenderer;
import com.vaadin.flow.router.BeforeEnterEvent;
import com.vaadin.flow.router.BeforeEnterObserver;
import com.vaadin.flow.router.HasDynamicTitle;
import com.vaadin.flow.router.Route;

import de.documan.domain.ActivityKind;
import de.documan.domain.Document;
import de.documan.domain.MasterItem;
import de.documan.domain.MasterKind;
import de.documan.repo.ActivityRepository;
import de.documan.repo.AiRepository;
import de.documan.repo.DocumentRepository;
import de.documan.repo.HistoryRepository;
import de.documan.repo.MasterRepository;
import de.documan.repo.ReviewRepository;
import de.documan.repo.VisionRepository;
import de.documan.service.CategoryPaths;
import de.documan.service.ChangeLog;
import de.documan.service.DocumentService;
import de.documan.service.Filters;
import de.documan.service.History;
import de.documan.service.ai.AiAssignmentService;
import de.documan.service.ai.ReviewService;
import de.documan.web.Fmt;
import jakarta.annotation.security.PermitAll;

/** Ein Dokument: Vorschau links, Angaben rechts. */
@Route(value = "dokumente/:id([0-9]{1,18})", layout = MainLayout.class)
@PermitAll
public class DocumentView extends Div implements BeforeEnterObserver, HasDynamicTitle, Refreshable {

    private static final int MAX_TITLE_LENGTH = 300;
    private static final DateTimeFormatter COMPACT_DATE = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final int MAX_ADDED_BY_LENGTH = 150;

    private final DocumentRepository documents;
    private final DocumentService service;
    private final MasterRepository master;
    private final Filters filters;
    private final ActivityRepository activities;
    private final Fmt fmt;
    private final boolean admin;
    private final String username;

    private Document document;
    private boolean edited;
    private TextField title;
    private ComboBox<String> correspondent;
    private ComboBox<String> documentType;
    private ComboBox<String> category;
    private DatePicker date;
    private final List<MasterItem> chosenTags = new ArrayList<>();
    private final List<String> newTagNames = new ArrayList<>();
    private List<MasterItem> allTags = List.of();
    private Set<Long> aiTagIds = Set.of();
    private Div tagChips;
    private ComboBox<MasterItem> tagEntry;
    private ComboBox<String> addedBy;
    private TextArea notes;
    private final AiRepository ai;
    private AiRepository.Analysis analysis = AiRepository.Analysis.NONE;
    private final ReviewService review;
    private final HistoryRepository history;
    private ReviewRepository.State reviewState = ReviewRepository.State.NONE;
    private String languageModelProblem = "";
    private final VisionRepository vision;
    private final AiAssignmentService assignment;
    private VisionRepository.State reading = VisionRepository.State.NONE;

    public DocumentView(DocumentRepository documents, DocumentService service, MasterRepository master,
            Filters filters, ActivityRepository activities, Fmt fmt, AiRepository ai, ReviewService review,
            HistoryRepository history, VisionRepository vision, AiAssignmentService assignment) {
        this.vision = vision;
        this.assignment = assignment;
        this.review = review;
        this.history = history;
        this.ai = ai;
        this.documents = documents;
        this.service = service;
        this.master = master;
        this.filters = filters;
        this.activities = activities;
        this.fmt = fmt;
        this.admin = Ui.isAdmin();
        this.username = Ui.username();
        setClassName("detail");
    }

    @Override
    public void beforeEnter(BeforeEnterEvent event) {
        long id = Long.parseLong(event.getRouteParameters().get("id").orElse("0"));
        Optional<Document> found = documents.find(id);
        if (found.isEmpty()) {
            Ui.warning("Dieses Dokument gibt es nicht mehr.");
            event.forwardTo(DocumentsView.class);
            return;
        }
        document = found.get();
        render();
    }

    @Override
    public String getPageTitle() {
        return (document == null ? "Dokument" : document.title()) + " · DocuMan";
    }

    @Override
    public boolean busy() {
        return edited;
    }

    /** Nach der Verarbeitung stehen Text und Vorschau da, solange niemand etwas geändert hat. */
    @Override
    public void refresh() {
        documents.find(document.id()).ifPresentOrElse(fresh -> {
            // Der Ablageort zählt mit: Zieht die Datei um, ändert sich am Dokument sonst nichts Sichtbares.
            if (fresh.version() != document.version() || fresh.status() != document.status()
                    || !fresh.original().equals(document.original())
                    || ai.analysis(fresh.id()) != analysis || review.state(fresh.id()) != reviewState
                    || !vision.state(fresh.id()).equals(reading)
                    || reviewState == ReviewRepository.State.WAITING
                            && !review.languageModelProblem().orElse("").equals(languageModelProblem)) {
                document = fresh;
                render();
            }
        }, () -> UI.getCurrent().navigate(DocumentsView.class));
    }

    private void render() {
        removeAll();
        edited = false;
        add(preview(), side());
        UI.getCurrent().getPage().setTitle(getPageTitle());
    }

    private Section preview() {
        Section preview = new Section();
        preview.setClassName("detail-preview");
        preview.getElement().setAttribute("aria-label", "Vorschau");
        String file = "dokumente/" + document.id() + "/vorschau?v=" + document.version();
        switch (document.previewKind()) {
            case "pdf" -> {
                IFrame frame = new IFrame(file + "#navpanes=0&view=FitH");
                frame.setTitle("Vorschau von " + document.title());
                preview.add(frame);
            }
            case "text" -> preview.add(new Pre(document.content()));
            case "image" -> {
                Image image = new Image(file, document.title());
                preview.add(Ui.div("image-preview", image));
            }
            default -> {
                Anchor download = Ui.file("dokumente/" + document.id() + "/download/original", Ui.icon("download"),
                        new Span("Herunterladen"));
                download.setClassName("button");
                preview.add(Ui.div("no-preview", Ui.span("no-preview-badge", document.fileLabel()),
                        Ui.paragraph("", "Für dieses Format gibt es keine Vorschau. Die Datei liegt unverändert im Archiv."),
                        download));
            }
        }
        return preview;
    }

    private Div side() {
        Div side = Ui.div("detail-side");
        Anchor back = Ui.link(document.inbox() ? "dokumente?view=inbox" : "dokumente", Ui.icon("arrow-left"),
                new Span(document.inbox() ? "Zum Eingang" : "Zu den Dokumenten"));
        back.setClassName("back-link");
        side.add(back, new H1(document.title()));

        reading = vision.state(document.id());
        if (document.isFailed()) {
            Div note = Ui.div("status-note failed");
            note.add(new Span(Ui.span("strong", "Verarbeitung fehlgeschlagen."),
                    new Span(" " + document.error())));
            if (reading.running()) {
                note.add(new Paragraph(Ui.span("strong", "Die KI liest die Seiten gerade selbst."), new Span(" Das "
                        + "dauert je Seite einige Minuten. Findet sie Text, wird das Dokument fertig verarbeitet und die "
                        + "Seite zeigt es von selbst.")));
            } else if (reading.pending()) {
                note.add(new Paragraph(Ui.span("strong", "Die KI liest die Seiten bald selbst."), new Span(" Sie ist "
                        + "dran, sobald neue Dokumente verarbeitet sind. Findet sie Text, wird das Dokument fertig "
                        + "verarbeitet.")));
            }
            note.add(Ui.paragraph("", "Ergänzen Sie die Angaben selbst und übernehmen Sie das Dokument, oder lassen Sie es "
                    + "erneut verarbeiten."));
            Div buttons = Ui.div("actions", Ui.secondary("Erneut verarbeiten", this::reprocess));
            if (document.content().isEmpty() && !reading.pending() && assignment.languageModelConfigured()) {
                Button read = Ui.secondary("Text von der KI lesen lassen", this::requestReading);
                read.setPrefixComponent(Ui.span("ai-badge", "KI"));
                buttons.add(read);
            }
            note.add(buttons);
            side.add(note);
        } else if (document.isDone() && reading.textByAi()) {
            side.add(Ui.div("status-note ai-note", Ui.span("strong", "Text von der KI gelesen."),
                    new Span(" Die Texterkennung ist gescheitert" + (reading.ocrProblem().isEmpty() ? ""
                            : " (" + reading.ocrProblem() + ")") + ", deshalb hat die KI die ersten Seiten selbst "
                            + "gelesen. Der Text kann Lesefehler enthalten, eine durchsuchbare PDF-Fassung gibt es "
                            + "nicht.")));
        } else if (!document.isFinished()) {
            side.add(Ui.div("status-note", new Span(document.status().label() + ": Text und Vorschau erscheinen "
                    + "automatisch. Bis dahin lassen sich die Angaben nicht bearbeiten.")));
        }
        analysis = ai.analysis(document.id());
        reviewState = review.state(document.id());
        if (reviewState == ReviewRepository.State.RUNNING) {
            side.add(Ui.div("status-note ai-note", new Span("Prüfung läuft: Die KI sieht sich die Zuordnung gerade an. "
                    + "Die Vorschläge erscheinen hier, sobald sie fertig ist.")));
        } else if (reviewState == ReviewRepository.State.WAITING) {
            Div waiting = Ui.div("status-note", new Span("Prüfung angefordert: Die KI sieht sich die Zuordnung bald "
                    + "an. Die Vorschläge erscheinen hier von selbst, geändert wird nur, was Sie bestätigen."));
            languageModelProblem = review.languageModelProblem().orElse("");
            if (!languageModelProblem.isEmpty()) {
                Paragraph problem = new Paragraph(Ui.span("strong", "Das Sprachmodell ist gerade nicht erreichbar."),
                        new Span(" Die Prüfung wartet darauf und versucht es nach einigen Minuten erneut, nach drei "
                                + "Ausfällen prüft die lernende Zuordnung allein. Zuletzt: " + languageModelProblem));
                problem.setClassName("review-problem");
                waiting.add(problem);
            }
            side.add(waiting);
        }
        review.result(document).ifPresent(result -> side.add(reviewSection(result)));
        // Während einer Prüfung meldet auch die KI-Analyse dieses Dokument, deren Hinweis steht dann schon da.
        if (analysis == AiRepository.Analysis.RUNNING && reviewState != ReviewRepository.State.RUNNING
                && !reading.running()) {
            side.add(Ui.div("status-note ai-note", new Span("KI-Analyse läuft: Das Sprachmodell ergänzt gerade fehlende "
                    + "Angaben. Die Seite zeigt sie, sobald es fertig ist.")));
        } else if (analysis == AiRepository.Analysis.WAITING) {
            side.add(Ui.div("status-note", new Span("Wartet auf die KI-Analyse: Das Sprachmodell ergänzt bald fehlende "
                    + "Angaben. Speichern Sie erst danach, sonst bleibt das Dokument, wie es ist.")));
        }

        side.add(form());

        if (!document.previewKind().equals("text") && !document.content().isEmpty()) {
            Details text = new Details("Erkannter Text", new Pre(document.content()));
            text.addClassName("fold");
            side.add(text);
        }
        List<HistoryRepository.ChangeEvent> events = history.changesOf(ChangeLog.DOCUMENT, document.id(),
                History.DOCUMENT_ENTRIES);
        if (!events.isEmpty()) {
            OrderedList entries = new OrderedList();
            entries.setClassName("history-list");
            for (HistoryRepository.ChangeEvent event : events) {
                String when = fmt.dateTime(event.at()) + " · " + event.username();
                entries.add(new ListItem(Ui.span("history-when", when),
                        Ui.span("history-what", History.describe(event))));
            }
            Details verlauf = new Details("Verlauf", entries);
            verlauf.addClassName("fold");
            side.add(verlauf);
        }
        side.add(fileDetails());
        return side;
    }

    private Div form() {
        CategoryPaths paths = new CategoryPaths(master.categories());
        Long typeCategory = document.documentTypeId() == null ? null
                : master.categoryOf(document.documentTypeId()).orElse(null);
        String typeCategoryPath = paths.label(typeCategory);

        title = new TextField("Titel");
        title.setMaxLength(MAX_TITLE_LENGTH);
        title.setRequired(true);
        title.setValue(document.title());

        correspondent = freeText("Absendername", names(MasterKind.CORRESPONDENT), document.correspondentName());
        documentType = freeText("Dokumenttyp", names(MasterKind.DOCUMENT_TYPE), document.documentTypeName());
        category = freeText("Kategorie", paths.ordered().stream().map(Map.Entry::getValue).toList(),
                paths.label(document.ownCategoryId()));
        category.setPlaceholder(typeCategoryPath.isEmpty() ? "Keine" : "Wie Dokumenttyp: " + typeCategoryPath);
        category.setHelperText("Stufen mit / trennen, etwa Finanzen / Bank. Neue Stufen werden angelegt, leer gilt die "
                + "Kategorie des Dokumenttyps.");

        date = Dates.picker("Dokumentdatum");
        date.setValue(document.documentDate());

        aiTagIds = ai.aiTagIds(document.id());
        Div tagField = tagField();

        addedBy = freeText("Eingespielt von", filters.knownAdders(), document.addedBy());
        addedBy.setPlaceholder("Unbekannt");
        notes = new TextArea("Notizen");
        notes.setValue(document.notes());
        notes.setMinRows(3);

        composeTitle();
        Div aiNote = markAiFields();

        List<HasValue<?, ?>> fields = List.of(title, correspondent, documentType, category, date, addedBy, notes);
        fields.forEach(field -> field.addValueChangeListener(change -> {
            if (change.isFromClient()) {
                edited = true;
            }
        }));

        Div actions = Ui.div("form-actions");
        if (document.isFailed()) {
            actions.add(Ui.primary("Speichern und als Dokument übernehmen", () -> save("accept")),
                    Ui.secondary("Speichern", () -> save("")));
        } else if (document.inbox()) {
            actions.add(Ui.primary("Ablegen und weiter", () -> save("done")), Ui.secondary("Speichern", () -> save("")));
        } else {
            actions.add(Ui.primary("Speichern", () -> save("")));
        }
        if (document.isDone() && (reviewState == ReviewRepository.State.NONE
                || reviewState == ReviewRepository.State.CHECKED)) {
            Button check = Ui.secondary("Zuordnung prüfen", this::requestReview);
            check.addClassName("review-button");
            check.setPrefixComponent(Ui.span("ai-badge", "KI"));
            check.setTooltipText("Die KI prüft Kategorisierung und Speicherort noch einmal. Geändert wird nur, was Sie "
                    + "bestätigen.");
            actions.add(check);
        }
        Div form = Ui.div("form-stack", field(title), Ui.div("form-row", field(correspondent), field(documentType)),
                field(category));
        if (document.isFinished() && !document.original().isEmpty()) {
            form.add(Ui.div("field", Ui.span("field-label", "Speicherort"), locationTree(ReviewService.location(document)),
                    Ui.paragraph("help", "Ordner aus der Kategorie, Dateiname aus Absendername, Dokumenttyp und "
                            + "Datum. Nach dem Speichern zieht die Datei bei Bedarf um.")));
        }
        form.add(field(date), tagField, field(addedBy), field(notes), actions);
        if (!document.isFinished()) {
            // Während der (erneuten) Verarbeitung bleiben die Angaben, wie sie sind.
            fields.forEach(field -> field.setReadOnly(true));
            tagEntry.setReadOnly(true);
            actions.setEnabled(false);
        }
        if (aiNote != null) {
            form.addComponentAsFirst(aiNote);
        }
        return form;
    }

    /**
     * Mit Absendername oder Dokumenttyp bildet sich der Titel selbst aus Absendername_Dokumenttyp_Datum, wie ihn
     * der Server beim Speichern setzt. Ohne beide bleibt er frei wählbar.
     */
    private void composeTitle() {
        String[] ownTitle = {title.getValue()};
        title.setHelperText("Mit Absendername oder Dokumenttyp bildet sich der Titel selbst: "
                + "Absendername_Dokumenttyp_Datum.");
        Runnable compose = () -> {
            List<String> names = Stream.of(text(correspondent), text(documentType))
                    .filter(name -> !name.isEmpty()).toList();
            title.setReadOnly(!names.isEmpty());
            if (names.isEmpty()) {
                title.setValue(ownTitle[0]);
                return;
            }
            String day = date.getValue() != null ? date.getValue().format(COMPACT_DATE)
                    : fmt.compactDate(document.added());
            title.setValue(String.join("_", names) + "_" + day);
        };
        title.addValueChangeListener(change -> {
            if (change.isFromClient()) {
                ownTitle[0] = change.getValue();
            }
        });
        correspondent.addValueChangeListener(change -> compose.run());
        documentType.addValueChangeListener(change -> compose.run());
        date.addValueChangeListener(change -> compose.run());
        compose.run();
    }

    /**
     * Markiert, was die KI-Zuordnung gesetzt hat, und gibt den Hinweis dazu zurück. Mit dem Speichern gilt
     * alles als bestätigt.
     */
    private Div markAiFields() {
        Set<String> fields = ai.aiFields(document.id());
        Set<Long> tagIds = ai.aiTagIds(document.id());
        if (fields.contains(AiRepository.CORRESPONDENT)) {
            correspondent.setPrefixComponent(aiBadge());
        }
        if (fields.contains(AiRepository.TYPE)) {
            documentType.setPrefixComponent(aiBadge());
        }
        if (fields.contains(AiRepository.CATEGORY)) {
            category.setPrefixComponent(aiBadge());
        }
        if (fields.contains(AiRepository.DATE)) {
            date.setPrefixComponent(aiBadge());
        }
        if (fields.isEmpty() && tagIds.isEmpty()) {
            return null;
        }
        Paragraph note = new Paragraph();
        note.setClassName("status-note ai-note");
        note.add(new Span("Die mit "), aiBadge(), new Span(" markierten Angaben hat die KI-Zuordnung gesetzt. "
                + "Mit dem Speichern bestätigen Sie sie."));
        return new Div(note);
    }

    // Tags: gewählte als Chips, darunter ein Feld, das unter den vorhandenen sucht oder einen neuen anlegt.

    private Div tagField() {
        allTags = master.all(MasterKind.TAG);
        chosenTags.clear();
        newTagNames.clear();
        allTags.stream().filter(tag -> document.tags().stream().anyMatch(own -> own.id() == tag.id()))
                .forEach(chosenTags::add);
        Span label = Ui.span("field-label", "Tags");
        label.setId("tags-label");
        if (!aiTagIds.isEmpty()) {
            Span badge = aiBadge();
            badge.getElement().setAttribute("title", "Markierte Tags hat die KI gesetzt");
            label.add(badge);
        }
        tagChips = Ui.div("tag-chips");
        tagEntry = new ComboBox<>();
        tagEntry.addClassName("tag-entry");
        tagEntry.setPlaceholder("Tag suchen oder neu anlegen …");
        tagEntry.setAriaLabel("Tag hinzufügen");
        tagEntry.setItemLabelGenerator(MasterItem::name);
        tagEntry.setRenderer(new ComponentRenderer<>(tag -> {
            Span dot = Ui.span("dot", "");
            dot.getStyle().set("--c", tag.color());
            Span option = new Span(dot, new Span(tag.name()));
            option.setClassName("tag-option");
            return option;
        }));
        tagEntry.setAllowCustomValue(true);
        tagEntry.addValueChangeListener(change -> {
            if (change.getValue() != null) {
                addTag(change.getValue());
            }
        });
        tagEntry.addCustomValueSetListener(custom -> addNewTag(custom.getDetail()));
        Div box = Ui.div("tag-box", tagChips, tagEntry);
        box.getElement().setAttribute("role", "group");
        box.getElement().setAttribute("aria-labelledby", "tags-label");
        renderTags();
        return Ui.div("field", label, box);
    }

    private void renderTags() {
        tagChips.removeAll();
        for (MasterItem tag : chosenTags) {
            tagChips.add(chip(tag.name(), tag.color(), aiTagIds.contains(tag.id()) ? "KI" : "", () -> {
                chosenTags.remove(tag);
                tagsChanged();
            }));
        }
        for (String name : newTagNames) {
            tagChips.add(chip(name, null, "neu", () -> {
                newTagNames.remove(name);
                tagsChanged();
            }));
        }
        tagEntry.setItems(allTags.stream().filter(tag -> !chosenTags.contains(tag)).toList());
    }

    private Span chip(String name, String color, String badge, Runnable remove) {
        Span dot = Ui.span("dot", "");
        Span chip = new Span(dot, new Span(name));
        chip.setClassName("tag-chip");
        if (color != null) {
            chip.getStyle().set("--c", color);
        }
        if (badge.equals("KI")) {
            Span ai = aiBadge();
            chip.add(ai);
        } else if (!badge.isEmpty()) {
            chip.add(Ui.span("tag-new", badge));
        }
        NativeButton button = new NativeButton("", click -> remove.run());
        button.setClassName("tag-remove");
        button.add(Ui.icon("close"));
        button.getElement().setAttribute("aria-label", "Tag „" + name + "“ entfernen");
        button.setEnabled(document.isFinished());
        chip.add(button);
        return chip;
    }

    private void tagsChanged() {
        edited = true;
        renderTags();
    }

    private void addTag(MasterItem tag) {
        if (!chosenTags.contains(tag)) {
            chosenTags.add(tag);
        }
        tagEntry.clear();
        tagsChanged();
        tagEntry.focus();
    }

    /**
     * Ein getippter Name ohne gewählten Vorschlag. Wie in der Java-Fassung nimmt Enter den ersten passenden Tag,
     * zuerst die, die so anfangen. Passt keiner, entsteht ein neuer, angelegt beim Speichern.
     */
    private void addNewTag(String typed) {
        String name = typed == null ? "" : typed.replace(",", " ").strip();
        if (name.isEmpty()) {
            return;
        }
        String wanted = name.toLowerCase(java.util.Locale.GERMAN);
        Optional<MasterItem> known = allTags.stream().filter(tag -> tag.name().equalsIgnoreCase(name)).findFirst()
                .or(() -> allTags.stream().filter(tag -> !chosenTags.contains(tag))
                        .filter(tag -> tag.name().toLowerCase(java.util.Locale.GERMAN).contains(wanted))
                        .min(java.util.Comparator.comparing((MasterItem tag) ->
                                !tag.name().toLowerCase(java.util.Locale.GERMAN).startsWith(wanted))
                                .thenComparing(MasterItem::name, String.CASE_INSENSITIVE_ORDER)));
        if (known.isPresent()) {
            addTag(known.get());
            return;
        }
        if (newTagNames.stream().noneMatch(other -> other.equalsIgnoreCase(name))) {
            newTagNames.add(name);
        }
        tagEntry.clear();
        tagsChanged();
        tagEntry.focus();
    }

    // Prüfung der Zuordnung

    private void requestReview() {
        if (review.request(List.of(document.id()), username) > 0) {
            Ui.info("Die KI prüft die Zuordnung im Hintergrund. Die Vorschläge erscheinen hier, geändert wird erst, "
                    + "was Sie bestätigen.");
        } else {
            Ui.warning("Geprüft werden nur fertig verarbeitete Dokumente.");
        }
        reload(document.id());
        MainLayout.current().ifPresent(MainLayout::refreshNow);
    }

    private Section reviewSection(ReviewService.Result result) {
        Section section = new Section();
        section.setClassName("review");
        H2 heading = new H2();
        heading.add(Ui.span("ai-badge", "KI"), new Span("Ergebnis der Prüfung"));
        section.add(heading);
        if (!result.note().isEmpty()) {
            section.add(Ui.paragraph("help", result.note()));
        }
        if (result.isEmpty()) {
            section.add(new Paragraph("Die Zuordnung passt: Die KI schlägt keine Änderung vor."),
                    Ui.div("form-actions", Ui.secondary("Ausblenden", () -> decide(false, false, List.of(), List.of()))));
            return section;
        }
        section.add(Ui.paragraph("review-lead", "Haken Sie an, was übernommen werden soll. Alles andere bleibt, wie es "
                + "ist."));
        Map<String, Checkbox> fieldBoxes = new java.util.LinkedHashMap<>();
        Map<Long, Checkbox> tagBoxes = new java.util.LinkedHashMap<>();
        UnorderedList list = new UnorderedList();
        list.setClassName("review-list");
        for (ReviewService.Change change : result.changes()) {
            Checkbox box = new Checkbox();
            fieldBoxes.put(change.field(), box);
            Span arrow = new Span(Ui.icon("arrow-left", "icon review-arrow"));
            list.add(reviewRow(box, change.label(), Ui.span("review-before", change.before()), arrow,
                    Ui.span("review-after", change.after())));
        }
        for (ReviewService.TagChange proposal : result.tags()) {
            Checkbox box = new Checkbox();
            tagBoxes.put(proposal.tag().id(), box);
            Span tag = new Span(Ui.span("dot", ""), new Span(proposal.tag().name()));
            tag.setClassName("tag-chip");
            tag.getStyle().set("--c", proposal.tag().color());
            list.add(reviewRow(box, "Tag ergänzen", tag));
        }
        Div planned = Ui.div("review-location", Ui.span("field-label", "Speicherort mit Ihrer Auswahl"),
                locationTree(result.unchanged()));
        Runnable update = () -> {
            List<String> chosen = fieldBoxes.entrySet().stream().filter(entry -> entry.getValue().getValue())
                    .map(Map.Entry::getKey).toList();
            planned.removeAll();
            planned.add(Ui.span("field-label", "Speicherort mit Ihrer Auswahl"), locationTree(result.location(chosen)));
            planned.setClassName("moved", !chosen.isEmpty());
        };
        List<Checkbox> boxes = Stream.concat(fieldBoxes.values().stream(), tagBoxes.values().stream()).toList();
        boxes.forEach(box -> box.addValueChangeListener(change -> {
            edited = true;
            update.run();
        }));
        Button all = Ui.button("Alle anhaken", () -> { });
        all.addClickListener(click -> {
            boolean check = boxes.stream().anyMatch(box -> !box.getValue());
            boxes.forEach(box -> box.setValue(check));
            all.setText(check ? "Keine anhaken" : "Alle anhaken");
        });
        section.add(list, Ui.div("review-select", all), Ui.div("review-locations",
                Ui.div("review-location", Ui.span("field-label", "Speicherort bisher"), locationTree(result.current())),
                planned));

        java.util.function.Consumer<Boolean> apply = next -> decide(true, next,
                fieldBoxes.entrySet().stream().filter(entry -> entry.getValue().getValue()).map(Map.Entry::getKey)
                        .toList(),
                tagBoxes.entrySet().stream().filter(entry -> entry.getValue().getValue()).map(Map.Entry::getKey)
                        .toList());
        Div actions = Ui.div("form-actions", Ui.primary("Ausgewählte übernehmen", () -> apply.accept(false)));
        if (review.nextWithProposals(document.id()).isPresent()) {
            actions.add(Ui.secondary("Übernehmen und weiter", () -> apply.accept(true)));
        }
        actions.add(Ui.secondary("Alle verwerfen", () -> decide(false, false, List.of(), List.of())));
        section.add(actions);
        return section;
    }

    private static ListItem reviewRow(Checkbox box, String what, Component... values) {
        Span valuesBox = new Span(values);
        valuesBox.setClassName("review-values");
        NativeLabel label = new NativeLabel();
        label.setClassName("review-change");
        label.add(box, Ui.span("review-what", what), valuesBox);
        return new ListItem(label);
    }

    /** Übernimmt die angehakten Vorschläge und verwirft die übrigen, oder verwirft alle. */
    private void decide(boolean apply, boolean next, List<String> fields, List<Long> tagIds) {
        long id = document.id();
        if (apply) {
            int applied = review.apply(id, fields, tagIds);
            if (applied > 0) {
                activities.record(username, ActivityKind.EDITED, 1);
            }
            Ui.success(applied == 0 ? "Keine Änderung übernommen, das Dokument bleibt, wie es ist."
                    : applied == 1 ? "1 Änderung übernommen. Die Datei zieht gleich an ihren neuen Ort."
                    : applied + " Änderungen übernommen. Die Datei zieht gleich an ihren neuen Ort.");
        } else {
            review.discard(id);
            Ui.info("Vorschläge verworfen, das Dokument bleibt, wie es ist.");
        }
        edited = false;
        MainLayout.current().ifPresent(MainLayout::refreshNow);
        Optional<Long> following = next ? review.nextWithProposals(id) : Optional.empty();
        if (following.isPresent()) {
            UI.getCurrent().navigate("dokumente/" + following.get());
        } else {
            reload(id);
        }
    }

    /** Ein Speicherort als Hierarchie: jede Ordnerstufe eine Zeile tiefer, zuletzt die Datei. */
    static OrderedList locationTree(ReviewService.Location location) {
        OrderedList tree = new OrderedList();
        tree.setClassName("location-tree");
        tree.getElement().setAttribute("aria-label", "Speicherort");
        ListItem root = new ListItem(Ui.icon("archive"), new Span("Archiv"));
        root.setClassName("location-root");
        tree.add(root);
        int depth = 0;
        for (String folder : location.folders()) {
            ListItem item = new ListItem(Ui.icon("folder"), new Span(folder));
            item.setClassName("location-folder");
            item.getStyle().set("--depth", String.valueOf(++depth));
            tree.add(item);
        }
        ListItem file = new ListItem(Ui.icon("file"), new Span(location.file()));
        file.setClassName("location-file");
        file.getStyle().set("--depth", String.valueOf(depth + 1));
        tree.add(file);
        return tree;
    }

    private static Span aiBadge() {
        Span badge = Ui.span("ai-badge", "KI");
        badge.getElement().setAttribute("title", "Von der KI gesetzt");
        return badge;
    }

    static Div field(Component input) {
        return Ui.div("field", input);
    }

    /** Freitext mit Vorschlägen: vorhandene Namen werden angeboten, neue angelegt. */
    static ComboBox<String> freeText(String label, List<String> suggestions, String value) {
        ComboBox<String> box = new ComboBox<>(label);
        List<String> items = new ArrayList<>(suggestions);
        if (value != null && !value.isEmpty() && !items.contains(value)) {
            items.add(value);
        }
        box.setItems(items);
        box.setAllowCustomValue(true);
        box.addCustomValueSetListener(custom -> {
            String typed = custom.getDetail();
            if (!items.contains(typed)) {
                items.add(typed);
                box.setItems(items);
            }
            box.setValue(typed);
        });
        box.setClearButtonVisible(true);
        if (value != null && !value.isEmpty()) {
            box.setValue(value);
        }
        return box;
    }

    private List<String> names(MasterKind kind) {
        return master.all(kind).stream().map(MasterItem::name).toList();
    }

    private static String text(HasValue<?, String> field) {
        return field.getValue() == null ? "" : field.getValue().strip();
    }

    private void save(String action) {
        if (!documents.find(document.id()).map(Document::isFinished).orElse(false)) {
            Ui.warning("Das Dokument wird gerade verarbeitet. Die Angaben lassen sich danach wieder bearbeiten.");
            return;
        }
        boolean valid = true;
        String newTitle = text(title);
        title.setInvalid(false);
        if (newTitle.isEmpty()) {
            title.setErrorMessage("Bitte einen Titel angeben.");
            title.setInvalid(true);
            valid = false;
        }
        if (date.isInvalid()) {
            date.setErrorMessage("Bitte ein gültiges Datum eingeben.");
            valid = false;
        }
        String adder = text(addedBy);
        addedBy.setInvalid(false);
        if (adder.length() > MAX_ADDED_BY_LENGTH) {
            addedBy.setErrorMessage("Der Wert darf höchstens " + MAX_ADDED_BY_LENGTH + " Zeichen lang sein.");
            addedBy.setInvalid(true);
            valid = false;
        }
        // Unbekannte Stufen werden wie beim Dokumenttyp neu angelegt.
        List<String> categoryPath = CategoryPaths.parse(text(category));
        category.setInvalid(false);
        if (categoryPath.size() > CategoryPaths.MAX_LEVELS) {
            category.setErrorMessage("Höchstens " + CategoryPaths.MAX_LEVELS + " Stufen, getrennt durch /.");
            category.setInvalid(true);
            valid = false;
        }
        if (!valid) {
            return;
        }
        Long categoryId = master.categoryChain(categoryPath).orElse(null);
        long id = document.id();
        LocalDate day = date.getValue();
        List<Long> tagIds = chosenTags.stream().map(MasterItem::id).toList();
        service.update(id, newTitle, text(correspondent), text(documentType), day, adder, notes.getValue(), tagIds,
                String.join(",", newTagNames));
        if (!Objects.equals(categoryId, document.ownCategoryId())) {
            service.setCategory(new Long[] {id}, categoryId);
        }
        edited = false;
        switch (action) {
            case "accept" -> {
                // Nach manueller Bearbeitung gilt das Dokument als fertig und zählt nicht mehr als Fehler.
                if (service.acceptFailed(List.of(id)) > 0) {
                    activities.record(username, ActivityKind.FILED, 1);
                    Ui.success("Übernommen. Das Dokument zählt nicht mehr als Fehler.");
                } else {
                    Ui.warning("Gespeichert. Das Dokument war nicht mehr fehlgeschlagen.");
                }
                reload(id);
            }
            case "done" -> {
                activities.record(username, ActivityKind.FILED, service.file(List.of(id)));
                var next = service.nextInInbox(id);
                if (next.isPresent()) {
                    Ui.success("Abgelegt. Weiter mit dem nächsten Dokument.");
                    UI.getCurrent().navigate("dokumente/" + next.get().id());
                } else {
                    Ui.success("Abgelegt. Der Eingang ist leer.");
                    UI.getCurrent().navigate(DocumentsView.class);
                }
            }
            default -> {
                activities.record(username, ActivityKind.EDITED, 1);
                Ui.success("Gespeichert.");
                reload(id);
            }
        }
        MainLayout.current().ifPresent(MainLayout::refreshNow);
    }

    private void reload(long id) {
        documents.find(id).ifPresent(fresh -> {
            document = fresh;
            render();
        });
    }

    /** Die KI soll die Seiten eines fehlgeschlagenen Dokuments selbst lesen. */
    private void requestReading() {
        if (vision.request(List.of(document.id())) > 0) {
            Ui.info("Die KI liest die Seiten im Hintergrund. Das dauert je Seite einige Minuten, die Seite zeigt das "
                    + "Ergebnis von selbst.");
        } else {
            Ui.warning("Die KI liest nur fehlgeschlagene Dokumente ohne Text.");
        }
        reload(document.id());
        MainLayout.current().ifPresent(MainLayout::refreshNow);
    }

    private void reprocess() {
        if (service.requeue(List.of(document.id())) > 0) {
            Ui.info("Das Dokument wird erneut verarbeitet.");
        } else {
            Ui.warning("Das Dokument wird gerade schon verarbeitet.");
        }
        reload(document.id());
        MainLayout.current().ifPresent(MainLayout::refreshNow);
    }

    private Details fileDetails() {
        DescriptionList facts = new DescriptionList();
        fact(facts, "Dateiname", document.originalFilename());
        fact(facts, "Größe", fmt.size(document.size()));
        if (document.pageCount() != null) {
            fact(facts, "Seiten", String.valueOf(document.pageCount()));
        }
        fact(facts, "Quelle", document.source().label());
        if (!document.sourceDetail().isEmpty()) {
            fact(facts, "Herkunft", document.sourceDetail());
        }
        if (!document.mail().from().isEmpty()) {
            fact(facts, "Absender", document.mail().from());
        }
        if (!document.mail().to().isEmpty()) {
            fact(facts, "Empfänger", document.mail().to());
        }
        if (!document.mail().subject().isEmpty()) {
            fact(facts, "Betreff", document.mail().subject());
        }
        if (document.mail().date() != null) {
            fact(facts, "Gesendet", fmt.dateTime(document.mail().date()));
        }
        fact(facts, "Hinzugefügt", fmt.dateTime(document.added()));
        fact(facts, "Prüfsumme", fmt.checksum(document.checksum())).addClassName("mono");

        Div actions = Ui.div("actions");
        Anchor original = Ui.file("dokumente/" + document.id() + "/download/original", Ui.icon("download"),
                new Span("Original"));
        original.setClassName("button");
        actions.add(original);
        if (document.hasArchive()) {
            Anchor archive = Ui.file("dokumente/" + document.id() + "/download/archiv", Ui.icon("download"),
                    new Span("Archiv-PDF"));
            archive.setClassName("button");
            actions.add(archive);
        }
        if (document.previewKind().equals("pdf")) {
            Anchor open = Ui.file("dokumente/" + document.id() + "/vorschau?v=" + document.version(),
                    Ui.icon("external"), new Span("PDF öffnen"));
            open.setTarget("_blank");
            open.setClassName("button");
            actions.add(open);
        }
        if (document.isDone()) {
            actions.add(Ui.secondary("Erneut verarbeiten", this::reprocess));
        }
        if (admin) {
            actions.add(Ui.danger("Löschen", () -> Ui.confirm(
                    "Dieses Dokument endgültig löschen? Auch das Original wird entfernt.", "Löschen", this::delete)));
        }
        Details details = new Details("Datei", facts, actions);
        details.addClassName("fold");
        return details;
    }

    private static DescriptionList.Description fact(DescriptionList list, String term, String value) {
        DescriptionList.Description description = new DescriptionList.Description(value);
        list.add(new DescriptionList.Term(term), description);
        return description;
    }

    private void delete() {
        if (!admin) {
            return;
        }
        Document current = documents.find(document.id()).orElse(document);
        if (!service.delete(current)) {
            Ui.error("Das Dokument wird gerade verarbeitet.");
            return;
        }
        activities.record(username, ActivityKind.DELETED, 1);
        Ui.success("„" + current.title() + "“ wurde gelöscht.");
        UI.getCurrent().navigate(DocumentsView.class);
    }
}
