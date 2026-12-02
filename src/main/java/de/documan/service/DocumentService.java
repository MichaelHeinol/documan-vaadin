package de.documan.service;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import org.springframework.stereotype.Service;

import de.documan.config.DocuManProperties;
import de.documan.domain.Document;
import de.documan.domain.DocumentStatus;
import de.documan.domain.MasterItem;
import de.documan.domain.MasterKind;
import de.documan.repo.AiRepository;
import de.documan.repo.DocumentRepository;
import de.documan.repo.MasterRepository;

/**
 * Änderungen an Dokumenten aus der Oberfläche. Jede davon hält den Suchindex aktuell und landet im Änderungslog,
 * je geändertem Feld mit dem Wert davor und danach.
 */
@Service
public class DocumentService {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy");

    private final DocumentRepository documents;
    private final MasterRepository master;
    private final Reindexer reindexer;
    private final MediaStore media;
    private final DocuManProperties properties;
    private final AiRepository ai;
    private final ChangeLog changes;

    public DocumentService(DocumentRepository documents, MasterRepository master, Reindexer reindexer,
            MediaStore media, DocuManProperties properties, AiRepository ai, ChangeLog changes) {
        this.ai = ai;
        this.documents = documents;
        this.master = master;
        this.reindexer = reindexer;
        this.media = media;
        this.properties = properties;
        this.changes = changes;
    }

    /** Die Angaben eines Dokuments, wie das Änderungslog sie vergleicht. */
    static Map<String, String> fields(Document document, CategoryPaths paths) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("Titel", document.title());
        fields.put("Absendername", text(document.correspondentName()));
        fields.put("Dokumenttyp", text(document.documentTypeName()));
        fields.put("Kategorie", paths.label(document.categoryId()));
        fields.put("Dokumentdatum", document.documentDate() == null ? "" : document.documentDate().format(DATE));
        fields.put("Tags", String.join(", ", document.tags().stream().map(MasterItem::name).sorted().toList()));
        fields.put("Notizen", text(document.notes()));
        fields.put("Eingespielt von", text(document.addedBy()));
        fields.put("Ablage", document.inbox() ? "Im Eingang" : "Abgelegt");
        fields.put("Status", document.status().label());
        return fields;
    }

    private static String text(String value) {
        return value == null ? "" : value;
    }

    private Map<Long, Map<String, String>> snapshot(Collection<Long> ids) {
        CategoryPaths paths = new CategoryPaths(master.categories());
        Map<Long, Map<String, String>> all = new LinkedHashMap<>();
        for (long id : ids) {
            documents.find(id).ifPresent(document -> all.put(id, fields(document, paths)));
        }
        return all;
    }

    /** Führt die Änderung aus und schreibt danach je geändertem Feld einen Eintrag ins Änderungslog. */
    private <T> T track(Collection<Long> ids, Supplier<T> change) {
        Map<Long, Map<String, String>> before = snapshot(ids);
        T result = change.get();
        Map<Long, Map<String, String>> after = snapshot(ids);
        before.forEach((id, old) -> {
            Map<String, String> now = after.get(id);
            if (now != null) {
                old.forEach((field, value) -> changes.record(ChangeLog.DOCUMENT, "geändert", id, now.get("Titel"),
                        field, value, now.get(field)));
            }
        });
        return result;
    }

    private void track(Collection<Long> ids, Runnable change) {
        track(ids, () -> {
            change.run();
            return null;
        });
    }

    /** Absendername, Typ oder Datum haben sich geändert: Der Titel wird neu gebildet, die Dateien ziehen um. */
    private void renamed(List<Long> ids) {
        documents.requestFileSync(ids.toArray(Long[]::new));
        documents.composeTitles(ids, properties.getTimeZone());
    }

    private Long masterId(MasterKind kind, String name) {
        return master.getOrCreate(kind, name).map(MasterItem::id).orElse(null);
    }

    /** Absendername und Typ sind Freitext: Unbekannte Namen werden neu angelegt. */
    public void update(long id, String title, String correspondentName, String documentTypeName, LocalDate date,
            String addedBy, String notes, List<Long> tagIds, String newTags) {
        track(List.of(id), () -> {
            documents.updateMetadata(id, title, masterId(MasterKind.CORRESPONDENT, correspondentName),
                    masterId(MasterKind.DOCUMENT_TYPE, documentTypeName), date, addedBy, notes);
            Set<Long> tags = new LinkedHashSet<>(tagIds);
            for (String name : newTags.split(",")) {
                master.getOrCreate(MasterKind.TAG, name).map(MasterItem::id).ifPresent(tags::add);
            }
            documents.setTags(id, tags);
            // Mit dem Speichern gelten auch die Angaben der KI als bestätigt.
            ai.confirm(List.of(id));
            renamed(List.of(id));
        });
        reindexer.reindex(id);
    }

    /** Setzt die eigene Kategorie, null übernimmt die des Dokumenttyps. Die Dateien ziehen danach um. */
    public void setCategory(Long[] ids, Long categoryId) {
        track(List.of(ids), () -> {
            documents.setCategory(ids, categoryId);
            ai.confirmField(List.of(ids), AiRepository.CATEGORY);
            documents.requestFileSync(ids);
        });
        reindexer.reindex(List.of(ids));
    }

    /** Das älteste fertige Dokument im Eingang, ausgenommen das angegebene. */
    public java.util.Optional<Document> nextInInbox(long exceptId) {
        var inbox = de.documan.repo.Selection.ALL
                .and("d.inbox")
                .and("d.status = 'done'")
                .and("d.id <> ?", exceptId);
        return documents.page(inbox, "d.added, d.id", List.of(), 1, 0).stream().findFirst();
    }

    /** Nimmt Dokumente aus dem Eingang. Gibt die Zahl der abgelegten zurück. */
    public int file(List<Long> ids) {
        return track(ids, () -> documents.setFiled(ids.toArray(Long[]::new)));
    }

    /** Fehlgeschlagene Dokumente gelten danach als fertig. Gibt ihre Zahl zurück. */
    public int acceptFailed(List<Long> ids) {
        return track(ids, () -> documents.acceptFailed(ids.toArray(Long[]::new)));
    }

    /** Stellt Dokumente zur erneuten Verarbeitung ein. Gibt ihre Zahl zurück. */
    public int requeue(List<Long> ids) {
        return track(ids, () -> documents.requeue(ids.toArray(Long[]::new)));
    }

    /** Dokumente in Verarbeitung bleiben erhalten. Gibt zurück, ob gelöscht wurde. */
    public boolean delete(Document document) {
        if (document.status() == DocumentStatus.PROCESSING) {
            return false;
        }
        documents.delete(document.id());
        media.deleteFiles(document);
        changes.record(ChangeLog.DOCUMENT, "gelöscht", document.id(), document.title());
        return true;
    }

    public int deleteAll(List<Long> ids) {
        int deleted = 0;
        for (long id : ids) {
            var document = documents.find(id);
            if (document.isPresent() && delete(document.get())) {
                deleted++;
            }
        }
        return deleted;
    }

    public void setCorrespondent(List<Long> ids, String name) {
        track(ids, () -> {
            documents.setCorrespondent(ids.toArray(Long[]::new), masterId(MasterKind.CORRESPONDENT, name));
            ai.confirmField(ids, AiRepository.CORRESPONDENT);
            renamed(ids);
        });
        reindexer.reindex(ids);
    }

    public void setDocumentType(List<Long> ids, String name) {
        track(ids, () -> {
            documents.setDocumentType(ids.toArray(Long[]::new), masterId(MasterKind.DOCUMENT_TYPE, name));
            ai.confirmField(ids, AiRepository.TYPE);
            renamed(ids);
        });
        reindexer.reindex(ids);
    }

    public void setDocumentDate(List<Long> ids, LocalDate date) {
        track(ids, () -> {
            documents.setDocumentDate(ids.toArray(Long[]::new), date);
            ai.confirmField(ids, AiRepository.DATE);
            renamed(ids);
        });
        reindexer.reindex(ids);
    }

    /** Ergänzt Tags an einem Dokument, vorhandene bleiben. Sie gelten als bestätigt. */
    public void addTags(long id, Collection<Long> tagIds) {
        track(List.of(id), () -> {
            documents.addTags(id, tagIds);
            tagIds.forEach(tag -> ai.confirmTag(List.of(id), tag));
        });
        reindexer.reindex(id);
    }

    public MasterItem addTag(List<Long> ids, String name) {
        MasterItem tag = master.getOrCreate(MasterKind.TAG, name).orElseThrow();
        track(ids, () -> {
            for (long id : ids) {
                documents.addTags(id, List.of(tag.id()));
            }
            ai.confirmTag(ids, tag.id());
        });
        reindexer.reindex(ids);
        return tag;
    }

    public MasterItem removeTag(List<Long> ids, String name) {
        MasterItem tag = master.getOrCreate(MasterKind.TAG, name).orElseThrow();
        track(ids, () -> {
            for (long id : ids) {
                documents.removeTag(id, tag.id());
            }
        });
        reindexer.reindex(ids);
        return tag;
    }

    /** Namen von Stammdaten stehen im Suchvektor, Änderungen müssen also nachgezogen werden. */
    public void reindexMaster(MasterKind kind, long id) {
        List<Long> affected = master.documentIds(kind, id);
        refileIfNamed(kind, affected);
        reindexer.reindex(affected);
    }

    public void deleteMaster(MasterKind kind, long id) {
        List<Long> affected = master.documentIds(kind, id);
        master.delete(kind, id);
        refileIfNamed(kind, affected);
        reindexer.reindex(affected);
    }

    /** Absendername und Dokumenttyp bestimmen Titel und Dateinamen, die Kategorie den Ordner. */
    private void refileIfNamed(MasterKind kind, List<Long> ids) {
        if (kind == MasterKind.CATEGORY) {
            documents.requestFileSync(ids.toArray(Long[]::new));
        } else if (kind != MasterKind.TAG) {
            renamed(ids);
        }
    }
}
