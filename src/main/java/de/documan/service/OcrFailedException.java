package de.documan.service;

/** Die Texterkennung ist gescheitert und das PDF hat keinen eigenen Text. Die KI kann die Seiten noch lesen. */
public class OcrFailedException extends ProcessingException {

    private final String problem;

    public OcrFailedException(String problem) {
        super("OCR fehlgeschlagen: " + problem);
        this.problem = problem;
    }

    public String problem() {
        return problem;
    }
}
