-- Historie: wer sich wann angemeldet hat und wer was geändert hat. Der Worker löscht Einträge nach 12 Monaten.
-- Benutzernamen stehen als Text darin, damit die Einträge gelöschte Konten überdauern.

-- Anmeldungen, Fehlversuche und Abmeldungen. outcome: login, failed, logout.
CREATE TABLE login_event (
    id       bigserial    PRIMARY KEY,
    at       timestamptz  NOT NULL DEFAULT now(),
    username varchar(150) NOT NULL,
    outcome  varchar(10)  NOT NULL,
    detail   varchar(200) NOT NULL DEFAULT '',
    address  varchar(64)  NOT NULL DEFAULT '',
    agent    varchar(300) NOT NULL DEFAULT ''
);
CREATE INDEX login_event_at_idx ON login_event (at);

-- Änderungen. area: document, master, user, settings. Bei Dokumenten eine Zeile je geändertem Feld mit dem
-- Wert davor und danach, sonst eine Zeile je Aktion. object_label hält den Namen zur Zeit der Änderung fest.
CREATE TABLE change_event (
    id           bigserial    PRIMARY KEY,
    at           timestamptz  NOT NULL DEFAULT now(),
    username     varchar(150) NOT NULL,
    area         varchar(20)  NOT NULL,
    action       varchar(40)  NOT NULL,
    object_id    bigint,
    object_label varchar(400) NOT NULL DEFAULT '',
    field        varchar(60)  NOT NULL DEFAULT '',
    before       text         NOT NULL DEFAULT '',
    after        text         NOT NULL DEFAULT ''
);
CREATE INDEX change_event_at_idx ON change_event (at);
CREATE INDEX change_event_object_idx ON change_event (area, object_id);
