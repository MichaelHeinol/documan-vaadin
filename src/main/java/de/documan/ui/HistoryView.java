package de.documan.ui;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridVariant;
import com.vaadin.flow.component.html.Anchor;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.H1;
import com.vaadin.flow.component.html.Header;
import com.vaadin.flow.component.html.Nav;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.select.Select;
import com.vaadin.flow.router.BeforeEnterEvent;
import com.vaadin.flow.router.BeforeEnterObserver;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.QueryParameters;
import com.vaadin.flow.router.Route;

import de.documan.config.AccountConfig;
import de.documan.repo.HistoryRepository;
import de.documan.repo.HistoryRepository.ChangeEvent;
import de.documan.repo.HistoryRepository.LoginEvent;
import de.documan.service.ChangeLog;
import de.documan.service.History;
import de.documan.web.Fmt;
import jakarta.annotation.security.RolesAllowed;

/** Historie für Administratoren: Änderungen und Anmeldungen, filterbar nach Benutzer, Art und Zeitraum. */
@Route(value = "historie", layout = MainLayout.class)
@PageTitle("Historie · DocuMan")
@RolesAllowed(AccountConfig.ADMIN_ROLE)
public class HistoryView extends Div implements BeforeEnterObserver {

    private static final String ALL = "";

    private final HistoryRepository history;
    private final Fmt fmt;
    private String view = History.CHANGES;
    private String user = ALL;
    private String kind = ALL;
    private String period = History.DEFAULT_PERIOD;
    private int page = 1;

    public HistoryView(HistoryRepository history, Fmt fmt) {
        this.history = history;
        this.fmt = fmt;
    }

    @Override
    public void beforeEnter(BeforeEnterEvent event) {
        Map<String, List<String>> params = event.getLocation().getQueryParameters().getParameters();
        view = History.LOGINS.equals(first(params, "ansicht")) ? History.LOGINS : History.CHANGES;
        user = first(params, "benutzer");
        String wanted = first(params, "art");
        kind = (logins() ? History.OUTCOMES : History.AREAS).containsKey(wanted) ? wanted : ALL;
        String chosen = first(params, "zeitraum");
        period = History.PERIODS.containsKey(chosen) ? chosen : History.DEFAULT_PERIOD;
        String number = first(params, "seite");
        page = number.matches("\\d{1,6}") ? Math.max(1, Integer.parseInt(number)) : 1;
        render();
    }

    private static String first(Map<String, List<String>> params, String name) {
        List<String> values = params.get(name);
        return values == null || values.isEmpty() ? "" : values.getFirst().strip();
    }

    private boolean logins() {
        return History.LOGINS.equals(view);
    }

    private void render() {
        removeAll();
        Nav switcher = new Nav(viewLink("Änderungen", History.CHANGES), viewLink("Anmeldungen", History.LOGINS));
        switcher.setClassName("segmented");
        switcher.getElement().setAttribute("aria-label", "Ansicht");
        Header head = new Header(new Div(new H1("Historie"), new Paragraph("Wer was geändert hat und wer sich wann "
                + "angemeldet hat. Einträge bleiben 12 Monate.")), switcher);
        head.setClassName("page-head");
        add(head, filters());

        HistoryRepository.Filter filter = History.filter(user, kind, period, Instant.now());
        long count = logins() ? history.loginCount(filter) : history.changeCount(filter);
        int pages = Math.max(1, (int) Math.ceilDiv(count, (long) History.PAGE_SIZE));
        page = Math.min(page, pages);
        add(Ui.paragraph("result-line", count == 1 ? "1 Eintrag" : count + " Einträge"));
        if (count == 0) {
            add(DocumentsView.emptyState("clock", "Keine Einträge", "Für diese Auswahl gibt es nichts in der "
                    + "Historie. Wählen Sie einen längeren Zeitraum oder einen anderen Benutzer.", null));
            return;
        }
        int offset = (page - 1) * History.PAGE_SIZE;
        add(logins() ? loginGrid(history.logins(filter, History.PAGE_SIZE, offset))
                : changeGrid(history.changes(filter, History.PAGE_SIZE, offset)));
        if (pages > 1) {
            Nav pagination = new Nav();
            pagination.setClassName("pagination");
            pagination.getElement().setAttribute("aria-label", "Seiten");
            if (page > 1) {
                pagination.add(pageLink("Zurück", page - 1));
            }
            pagination.add(new Span("Seite " + page + " von " + pages));
            if (page < pages) {
                pagination.add(pageLink("Weiter", page + 1));
            }
            add(pagination);
        }
    }

    private Anchor viewLink(String label, String target) {
        Anchor link = Ui.link(url(target, user, ALL, period, 1), label);
        if (target.equals(view)) {
            link.getElement().setAttribute("aria-current", "page");
        }
        return link;
    }

    private Anchor pageLink(String label, int number) {
        Anchor link = Ui.link(url(view, user, kind, period, number), label);
        link.setClassName("button");
        return link;
    }

    private static String url(String view, String user, String kind, String period, int page) {
        Map<String, String> params = new java.util.LinkedHashMap<>();
        params.put("ansicht", view);
        if (!user.isEmpty()) {
            params.put("benutzer", user);
        }
        if (!kind.isEmpty()) {
            params.put("art", kind);
        }
        params.put("zeitraum", period);
        if (page > 1) {
            params.put("seite", String.valueOf(page));
        }
        return "historie?" + QueryParameters.simple(params).getQueryString();
    }

    private Div filters() {
        Select<String> users = select("Benutzer");
        List<String> names = new ArrayList<>(List.of(ALL));
        names.addAll(history.usernames());
        users.setItems(names);
        users.setItemLabelGenerator(name -> name.isEmpty() ? "Alle" : name);
        users.setValue(names.contains(user) ? user : ALL);

        Select<String> kinds = select(logins() ? "Ergebnis" : "Bereich");
        List<String> keys = new ArrayList<>(List.of(ALL));
        keys.addAll(logins() ? List.copyOf(History.OUTCOMES.keySet()) : History.AREA_ORDER);
        kinds.setItems(keys);
        kinds.setItemLabelGenerator(key -> key.isEmpty() ? "Alle"
                : logins() ? History.outcome(key) : History.area(key));
        kinds.setValue(kind);

        Select<String> periods = select("Zeitraum");
        periods.setItems(List.copyOf(History.PERIODS.keySet()));
        periods.setItemLabelGenerator(History.PERIODS::get);
        periods.setValue(period);

        for (Select<String> select : List.of(users, kinds, periods)) {
            select.addValueChangeListener(change -> {
                if (change.isFromClient()) {
                    Ui.navigate(url(view, users.getValue(), kinds.getValue(), periods.getValue(), 1));
                }
            });
        }
        return Ui.div("history-filters", DocumentView.field(users), DocumentView.field(kinds),
                DocumentView.field(periods));
    }

    private static Select<String> select(String label) {
        Select<String> select = new Select<>();
        select.setLabel(label);
        return select;
    }

    private Grid<ChangeEvent> changeGrid(List<ChangeEvent> events) {
        Grid<ChangeEvent> grid = new Grid<>();
        grid.addThemeVariants(GridVariant.LUMO_NO_BORDER, GridVariant.LUMO_WRAP_CELL_CONTENT);
        grid.setAllRowsVisible(true);
        grid.addColumn(event -> fmt.dateTime(event.at())).setHeader("Zeitpunkt").setAutoWidth(true).setFlexGrow(0);
        grid.addColumn(ChangeEvent::username).setHeader("Benutzer").setAutoWidth(true).setFlexGrow(0);
        grid.addColumn(event -> History.area(event.area())).setHeader("Bereich").setAutoWidth(true).setFlexGrow(0);
        grid.addComponentColumn(HistoryView::object).setHeader("Objekt").setFlexGrow(2);
        grid.addComponentColumn(event -> Ui.span("history-change", History.describe(event))).setHeader("Änderung")
                .setFlexGrow(3);
        grid.setItems(events);
        return grid;
    }

    private static Component object(ChangeEvent event) {
        if (event.area().equals(ChangeLog.DOCUMENT) && event.objectId() != null
                && !event.action().equals("gelöscht")) {
            return Ui.link("dokumente/" + event.objectId(), event.objectLabel());
        }
        return new Span(event.objectLabel());
    }

    private Grid<LoginEvent> loginGrid(List<LoginEvent> events) {
        Grid<LoginEvent> grid = new Grid<>();
        grid.addThemeVariants(GridVariant.LUMO_NO_BORDER, GridVariant.LUMO_WRAP_CELL_CONTENT);
        grid.setAllRowsVisible(true);
        grid.addColumn(event -> fmt.dateTime(event.at())).setHeader("Zeitpunkt").setAutoWidth(true).setFlexGrow(0);
        grid.addColumn(event -> event.username().isEmpty() ? "–" : event.username()).setHeader("Benutzer")
                .setAutoWidth(true).setFlexGrow(0);
        grid.addComponentColumn(event -> {
            Div cell = new Div(Ui.span("history-outcome " + event.outcome(), History.outcome(event.outcome())));
            if (!event.detail().isEmpty()) {
                cell.add(Ui.span("rejection-detail", event.detail()));
            }
            return cell;
        }).setHeader("Ergebnis").setFlexGrow(1);
        grid.addColumn(LoginEvent::address).setHeader("Adresse").setAutoWidth(true).setFlexGrow(0);
        grid.addComponentColumn(event -> {
            Span browser = new Span(History.browser(event.agent()));
            browser.getElement().setAttribute("title", event.agent());
            return browser;
        }).setHeader("Browser").setFlexGrow(1);
        grid.setItems(events);
        return grid;
    }
}
