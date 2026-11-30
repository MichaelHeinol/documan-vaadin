-- „Zuordnung prüfen“: Die KI sieht sich ein schon zugeordnetes Dokument noch einmal an und schlägt Änderungen
-- vor. Übernommen wird nur, was jemand bestätigt. Eine Zeile je Dokument.
-- checked_at fehlt, solange der Worker noch nicht geprüft hat. Die Vorschläge enthalten nur, was vom Stand bei
-- der Prüfung abweicht. Einen Absendernamen, den es noch nicht gibt, nennt correspondent_name.
CREATE TABLE document_review (
    document_id        bigint       PRIMARY KEY REFERENCES document ON DELETE CASCADE,
    requested_at       timestamptz  NOT NULL DEFAULT now(),
    requested_by       varchar(150) NOT NULL DEFAULT '',
    checked_at         timestamptz,
    correspondent_id   bigint       REFERENCES correspondent ON DELETE SET NULL,
    correspondent_name varchar(200) NOT NULL DEFAULT '',
    document_type_id   bigint       REFERENCES document_type ON DELETE SET NULL,
    category_id        bigint       REFERENCES category ON DELETE SET NULL,
    document_date      date,
    tag_ids            bigint[]     NOT NULL DEFAULT '{}',
    note               varchar(1000) NOT NULL DEFAULT ''
);
CREATE INDEX document_review_waiting_idx ON document_review (requested_at, document_id) WHERE checked_at IS NULL;
