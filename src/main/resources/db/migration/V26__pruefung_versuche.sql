-- Fällt das Sprachmodell während einer Prüfung aus, wartet die Prüfung und versucht es erneut. Nach einigen
-- Fehlversuchen prüft nur die lernende Zuordnung, damit nichts für immer hängt.
ALTER TABLE document_review ADD COLUMN attempts smallint NOT NULL DEFAULT 0;
