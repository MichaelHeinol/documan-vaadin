-- Scheitert die Texterkennung, liest ein Sprachmodell mit Bildverständnis die Seiten selbst.
-- vision_pending: Die KI soll die Seiten noch lesen. vision_attempts zählt Ausfälle des Modells.
-- text_by_ai: Der Text stammt von der KI, nicht aus der Texterkennung. ocr_problem nennt, woran sie scheiterte.
ALTER TABLE document ADD COLUMN vision_pending boolean NOT NULL DEFAULT false;
ALTER TABLE document ADD COLUMN vision_attempts smallint NOT NULL DEFAULT 0;
ALTER TABLE document ADD COLUMN text_by_ai boolean NOT NULL DEFAULT false;
ALTER TABLE document ADD COLUMN ocr_problem text NOT NULL DEFAULT '';

CREATE INDEX document_vision_pending_idx ON document (id) WHERE vision_pending;
