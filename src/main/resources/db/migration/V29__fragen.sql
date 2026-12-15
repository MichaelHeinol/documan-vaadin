-- Fragen an die Dokumente: Der Worker sucht passende Dokumente und lässt das Sprachmodell daraus antworten.
-- Jeder Benutzer sieht nur seine eigenen Unterhaltungen. Der Worker löscht Fragen nach 90 Tagen.

-- Eine Unterhaltung ist die Folge von Fragen mit derselben conversation_id, der id ihrer ersten Frage.
-- status: queued, running, done, failed. sources: die Dokumente, auf die sich die Antwort stützt.
CREATE TABLE question (
    id              bigserial    PRIMARY KEY,
    conversation_id bigint       NOT NULL DEFAULT 0,
    username        varchar(150) NOT NULL,
    text            text         NOT NULL,
    answer          text         NOT NULL DEFAULT '',
    sources         bigint[]     NOT NULL DEFAULT '{}',
    status          varchar(10)  NOT NULL DEFAULT 'queued',
    error           text         NOT NULL DEFAULT '',
    asked_at        timestamptz  NOT NULL DEFAULT now(),
    answered_at     timestamptz
);
CREATE INDEX question_user_idx ON question (username, conversation_id);
CREATE INDEX question_open_idx ON question (id) WHERE status IN ('queued', 'running');
CREATE INDEX question_asked_idx ON question (asked_at);
