# DocuMan (Vaadin)

Selbst gehostetes Dokumentenmanagement für zu Hause, angelehnt an paperless:
Scans, E-Mail-Anhänge und Uploads werden automatisch per OCR durchsuchbar gemacht
und mit Kategorien, Absendernamen, Dokumenttypen und Tags abgelegt.

Dies ist die Vaadin-Version von DocuMan. Sie bietet denselben Funktionsumfang wie die Java-Version und löst
wie diese die Django-Version ab, die seit dem 10.11.2026 nicht mehr weiterentwickelt wird.
Hintergrunddienst, Datenbank und Sicherungen teilt sie mit der Java-Version, die Oberfläche ist
mit Vaadin gebaut: Seiten aktualisieren sich per Push, ohne neu zu laden.

- **OCR** mit OCRmyPDF/Tesseract (Deutsch und Englisch), Scans werden gedreht und begradigt
- **Volltextsuche** in PostgreSQL mit deutscher Stammformbildung und Teilstrings, Treffer erscheinen beim Tippen
- **Mehrere Eingangsordner** für Netzwerkscanner, funktionieren auch auf SMB- und NFS-Freigaben
- **Postfach-Assistent** mit Vorlagen für IONOS, STRATO, WEB.DE, Gmail und Microsoft
- **Ausschlussregeln und Spam-Schutz** je Postfach
- **IMAP-Import** von PDF- und Bildanhängen, Absender, Empfänger, Betreff und Datum bleiben am Dokument
- **Eingespielt von:** Jedes Dokument merkt sich, woher es kam, die Übersicht zeigt das als 3D-Tortengrafik
- **Automatische Zuordnung** von Absendername, Typ, Tags und Dokumentdatum über Regeln
- **KI-Zuordnung**, die aus den eigenen Dokumenten lernt, optional mit einem lokalen Sprachmodell über Ollama, das
  auch Scans liest, an denen die Texterkennung scheitert
- **Zuordnung prüfen:** Die KI sieht sich schon abgelegte Dokumente noch einmal an und schlägt Änderungen samt
  neuem Speicherort vor, übernommen wird nur, was Sie einzeln bestätigen
- **Fragen an die Dokumente:** in eigenen Worten fragen, das lokale Sprachmodell antwortet aus den passenden
  Dokumenten und verlinkt sie
- **Historie:** Anmeldelog und Änderungslog mit Feldern vorher und nachher, für Superuser filterbar, je Dokument als
  Verlauf
- **Datensicherung** als ZIP per Knopfdruck oder Zeitplan, Wiederherstellung auch nach einer Neuinstallation
- **Umzug** aus der eingestellten Django-Version, nur für Admins. Mit der Java-Version teilt diese Fassung Datenbank und
  Sicherungen
- **E-Mail-Benachrichtigungen:** Neue Benutzer erhalten ihre Zugangsdaten mit der Adresse des Systems
- **Moderne Oberfläche** auf Deutsch, für Bildschirm und Handy, mit zehn Aussehen und Dunkelmodus
- **Kein Datengefängnis:** Originale bleiben inhaltlich unverändert und liegen als normale Dateien auf dem NAS, sortiert nach Kategorie, benannt nach Absender, Dokumenttyp und Belegdatum

## Installation auf dem NAS

Voraussetzung ist Docker mit Compose (Synology: Container Manager, QNAP: Container Station).
Die Vaadin-Version läuft auch neben der Java-Version oder einer bestehenden Django-Installation: Sie hat
einen eigenen Projektnamen, eigene Daten und standardmäßig den Port 8002.
Beide Oberflächen auf denselben Dokumenten beschreibt „Java- und Vaadin-Oberfläche gleichzeitig“.

1. Projektordner auf das NAS kopieren, z. B. nach `/volume1/docker/documan-vaadin`.

2. Konfiguration anlegen und die drei Pflichtwerte setzen:

   ```bash
   cp .env.example .env
   openssl rand -hex 32
   ```

   `SECRET_KEY`, `POSTGRES_PASSWORD` und `ADMIN_PASSWORD` in `.env` eintragen.
   Für die ersten beiden je einen eigenen Zufallswert verwenden. Mit `ADMIN_EMAIL` bekommt das
   Admin-Konto beim ersten Start gleich seine E-Mail-Adresse, sonst fragt DocuMan nach der Anmeldung danach.

3. `PUID` und `PGID` in `.env` auf den Benutzer setzen, dem die Dateien gehören sollen:

   ```bash
   id
   ```

4. Datenordner anlegen. Synology erstellt fehlende Ordner nicht selbst und bricht sonst mit
   `Bind mount failed` ab:

   ```bash
   mkdir -p data/media data/postgres consume backup
   ```

   Der Benutzer aus `PUID` muss diese Ordner beschreiben dürfen. DocuMan setzt keine Ordnerrechte:
   Ein Einmal-Container dafür würde auf Synology bei jedem Start als „unerwartet beendet“ gemeldet.

5. Starten. Der erste Bau dauert auf einem NAS einige Minuten:

   ```bash
   docker compose up -d --build
   ```

   In der DSM geht das ohne Kommandozeile: **Container Manager → Projekt → Erstellen**, als Pfad den
   Projektordner wählen und die vorhandene `docker-compose.yml` verwenden.

DocuMan ist danach unter `http://<nas-adresse>:8002` erreichbar.

Das Image wird auf dem NAS selbst gebaut, die Basis-Images gibt es für Intel und ARM (64 Bit).
Im Leerlauf belegen die drei Container zusammen rund 400 MB RAM, das Image rund 580 MB Speicherplatz.
Die Web-Oberfläche startet auf einem aktuellen PC in unter 2 Sekunden. OCR braucht zusätzlich Speicher
und CPU-Zeit, gemessen wurden rund 2 Sekunden je Seite, auf schwachen Geräten kann es deutlich länger dauern.

### Mit fertigem Image

`nas-paket/compose.yaml` erspart das Bauen auf dem NAS. Im Projektordner genügen diese Datei als
`compose.yaml`, die `.env` und die Ordner aus Schritt 4. Dafür muss das Image zuerst veröffentlicht werden,
das geschieht nicht automatisch:

```bash
docker build --pull --no-cache-filter tools --platform linux/amd64 --provenance=false --sbom=false --target app -t mikeheinoldock/documan-vaadin:latest .
```

```bash
docker push mikeheinoldock/documan-vaadin:latest
```

Nach einem Neustart des NAS startet DocuMan von selbst. Die Synology startet die Container dabei einzeln
und lehnt jeden ab, dessen Abhängigkeit noch nicht läuft. `nas-paket/compose.yaml` kommt deshalb ohne
`depends_on` aus, stattdessen wartet DocuMan beim Start selbst bis zu fünf Minuten auf die Datenbank.
Beim Herunterfahren stoppt DSM jeden Container einzeln, Docker hält sie danach für von Hand gestoppt.
Die Container haben deshalb `restart: always`: Docker startet sie beim Hochfahren selbst, auch wenn DSM nur
einen Teil davon startet. Einen Container, den Sie in DSM von Hand anhalten, startet Docker nach dem nächsten
Neustart des NAS ebenfalls wieder. Bleiben nach einem Neustart `web` und `worker` aus, stammt die
`compose.yaml` im Projektordner noch aus der Zeit davor: Ersetzen Sie sie durch die aktuelle Fassung und
erstellen Sie das Projekt neu.

Diese Fassung bindet `/volume1` ein, damit Sie den Zielordner der Datensicherung in der Oberfläche
wählen können. DocuMan erreicht dort alles, worauf der Benutzer aus `PUID` Zugriff hat. Wer das
einschränken möchte, setzt in `.env` zum Beispiel `BACKUP_BROWSE_DIR=/volume1/backup`. Für eine
USB-Festplatte eignet sich `/volumeUSB1/usbshare`, sie muss beim Start angeschlossen sein.

### Java- und Vaadin-Oberfläche gleichzeitig

Die Java- und die Vaadin-Fassung lassen sich gleichzeitig auf denselben Dokumenten nutzen, die
Java-Oberfläche auf Port 8001 und die Vaadin-Oberfläche auf Port 8002. Dafür gibt es
`nas-paket/compose-java-und-vaadin.yaml`: Sie startet Datenbank und Hintergrunddienst einmal und dazu
beide Oberflächen. Legen Sie sie im Projektordner der Java-Version als `compose.yaml` ab und erstellen Sie
das Projekt neu. Vorhandene Daten bleiben erhalten. Ein eigenes Vaadin-Projekt ist dann nicht nötig und
darf Port 8002 nicht zugleich belegen.

- Änderungen in der einen Oberfläche erscheinen in der anderen, in der Vaadin-Oberfläche ohne Neuladen.
- Benutzer, Passwörter und Einstellungen gelten für beide. Angemeldet wird in jeder Oberfläche getrennt,
  beide bleiben im selben Browser nebeneinander angemeldet.
- Beide Images müssen dieselbe Version haben. Mit `latest` und `pull_policy: always` holt das Neuerstellen
  des Projekts beide zusammen.
- Die Vaadin-Oberfläche braucht zusätzlich rund 400 bis 500 MB Arbeitsspeicher. Port und Speicher ändern
  `VAADIN_PORT` und `VAADIN_HEAP_MB` in der `.env`.

## Dokumente hineinbekommen

| Weg | So geht's |
| --- | --- |
| Hochladen | „Hochladen“ wählen und Dateien auswählen oder ins Fenster ziehen |
| Eingangsordner | Dateien in den überwachten Ordner legen, auch in Unterordner. Für den Scanner als Netzwerkfreigabe einrichten |
| E-Mail | Unter „Postfächer“ ein IMAP-Konto verbinden |

Beim Hochladen zeigt DocuMan zu jeder Datei, ob sie angenommen wurde. Abgelehnte Dateien, etwa Duplikate
oder nicht unterstützte Formate, bleiben mit ihrem Grund im Fenster stehen, bis Sie es schließen. Ein Link
führt zum schon vorhandenen Dokument. Angenommene erscheinen sofort in Listen und Übersicht.

**Fehlerhafte Importe:** Jede abgelehnte Datei, auch aus dem Eingangsordner und aus Postfächern, steht in
der Seitenleiste unter „Fehlerhafte Importe“ mit Zeitpunkt, Herkunft und Grund. Bei Duplikaten führt ein Link
zum vorhandenen Dokument. Einträge lassen sich einzeln oder alle entfernen, die Dateien selbst bleiben davon
unberührt. Es bleiben die neuesten 500 Einträge. Dokumente, die angenommen wurden, deren Verarbeitung aber
scheiterte, stehen weiter unter „Fehlgeschlagen“.

DocuMan nimmt jeden Dateityp an und legt ihn unverändert ab. Nur PDFs und Bilder (PNG, JPEG, TIFF auch
mehrseitig, WebP) bekommen zusätzlich eine durchsuchbare Archivfassung als PDF, das Original bleibt daneben
erhalten. Andere Formate wandelt DocuMan nicht um. Aus Word, Excel, PowerPoint (auch die alten Formate .doc, .xls, .ppt),
OpenDocument, RTF, HTML, E-Mails (.eml) und Textdateien liest DocuMan den Text für die Suche. Andere Formate
sind über Titel, Absendername, Dokumenttyp und Tags auffindbar. PDFs und Bilder zeigt die Detailseite direkt
an, ausgelesene Texte als Text. Alle anderen Formate öffnet DocuMan nie im Browser, sie stehen zum Herunterladen
bereit. Eine Datei, die sich `.pdf` oder `.jpg` nennt, aber etwas anderes enthält, wird als `.bin` abgelegt.

Die Eingangsordner werden alle 10 Sekunden geprüft. Eine Datei wird erst übernommen, wenn sie sich
10 Sekunden nicht mehr verändert hat, damit Scanner in Ruhe schreiben können. Wer nicht warten will, liest die
Ordner mit „Eingangsordner einlesen“ im Eingang oder „Jetzt einlesen“ auf der Seite Eingangsordner sofort ein.
Dann gilt eine Datei schon als fertig, wenn sie seit 10 Sekunden nicht mehr geändert wurde. Danach wird sie aus
dem Ordner entfernt. Duplikate landen dort in `_abgelehnt/`, leere Dateien bleiben liegen.
Leere Unterordner räumt DocuMan ebenfalls weg. Hat DocuMan den Ordner selbst geleert, verschwindet er,
sobald er 10 Sekunden leer geblieben ist. Andere leere Ordner, etwa frisch angelegte oder ältere Reste,
bleiben 10 Minuten stehen, damit noch Dateien hineinkopiert werden können. Reste wie `@eaDir`, `Thumbs.db`
oder `.DS_Store` zählen dabei nicht. Der Eingangsordner selbst, `_abgelehnt/` und Systemordner wie
`#recycle` bleiben immer stehen.

Unterordner im Eingangsordner werden zu Kategorien: Eine Datei aus `Finanzen/Bank/Girokonto/` bekommt die
Kategorie Finanzen / Bank / Girokonto. Fehlende Stufen legt DocuMan an, vorhandene findet es unabhängig von
Groß- und Kleinschreibung. Es zählen höchstens zehn Ordnerebenen, tiefere bleiben unberücksichtigt. Dateien
direkt im Eingangsordner bekommen keine eigene Kategorie.

Unter **Eingangsordner** sehen Administratoren alle überwachten Ordner mit Zustand, wartenden und
abgelehnten Dateien. Mit „Ordner hinzufügen“ kommt ein weiterer dazu, zum Beispiel einer je Scanner oder
je Person. DocuMan überwacht bis zu 20 Ordner und beginnt innerhalb weniger Sekunden damit. „Nicht mehr
überwachen“ beendet die Überwachung, die Dateien im Ordner bleiben liegen. Ein Ordner bleibt immer
bestehen. Nach dem Update steht der bisher eingestellte Ordner als erster in der Liste. Zur Auswahl
stehen der Standardordner `consume/` und die Ordner des NAS unter `nas`, soweit der DocuMan-Benutzer
darauf zugreifen darf. Weil importierte Dateien aus dem Ordner verschwinden, fragt DocuMan bei einem
gefüllten Ordner nach. Den ganzen NAS-Ordner, Ordner mit Daten von DocuMan, Ordner mit mehr als
5.000 Dateien und Ordner, die in einem überwachten Ordner liegen oder einen enthalten, lehnt es ab.

Unter **Postfächer** führt ein Assistent durch die Einrichtung: Adresse eingeben oder den Anbieter wählen,
anmelden, Verbindung testen und festlegen, was abgerufen wird. Für IONOS, STRATO, WEB.DE, Gmail und
Microsoft trägt er Server, Port und Verschlüsselung selbst ein. Eigene Domains erkennt er am Mailserver
der Domain. Alle Werte lassen sich ändern, unter „Anderer Anbieter“ tragen Sie sie selbst ein.

| Anbieter | Server | Anmeldung |
| --- | --- | --- |
| IONOS | `imap.ionos.de` | Adresse und Passwort des Postfachs, nicht des Kundenkontos |
| STRATO | `imap.strato.de` | Adresse und Passwort des Postfachs |
| WEB.DE | `imap.web.de` | Zuerst bei WEB.DE den POP3/IMAP-Abruf einschalten, mit Zwei-Faktor-Schutz ein anwendungsspezifisches Passwort |
| Gmail | `imap.gmail.com` | App-Passwort, dafür muss die Bestätigung in zwei Schritten aktiv sein |
| Microsoft | `outlook.office365.com` | Anmeldung im Browser, siehe unter [E-Mail](#e-mail) |

**Ausschlussregeln:** Je Postfach legen Sie beliebig viele Regeln an, zum Beispiel „Absender enthält
@werbung.example“ oder „Betreff enthält Newsletter“. Trifft eine Regel zu, lädt DocuMan die Nachricht nicht
herunter und lässt sie unverändert im Postfach. Entfernen Sie die Regel, zählt die Nachricht beim nächsten
Abruf wieder mit.

**Abruf:** Jedes Postfach wird einmal pro Stunde abgerufen. Den Abstand stellen Sie je Postfach unter
„Abruf alle (Minuten)“ ein, von 5 Minuten bis zu einer Woche. Die frühere Einstellung
`MAIL_POLL_SECONDS` in der `.env` wird nicht mehr beachtet.

**Fortschritt:** Läuft ein Abruf, zeigt die Karte des Postfachs einen Balken mit dem Stand, zum Beispiel
„3 von 12 Nachrichten verarbeitet“. Das gilt auch für den automatischen Abruf, die Seite lädt sich danach
selbst neu. „Jetzt abrufen“ startet spätestens innerhalb einer Minute, bis dahin steht dort „Wartet auf
den Abruf“.

**Spam:** „Spam überspringen“ ist in jedem Postfach eingeschaltet. DocuMan bewertet den Inhalt nicht selbst,
sondern beachtet, was Mailanbieter und Mailprogramme kennzeichnen: die Kopfzeilen `X-Spam-Flag`,
`X-Spam-Status`, `X-Spam` und die Spam-Stufe von Microsoft ab 5, Betreffzeilen, die mit `[SPAM]` oder
`***SPAM***` beginnen, und die IMAP-Markierungen `$Junk` und `Junk`. Markieren Sie eine Nachricht im
Mailprogramm als „Kein Spam“, gilt das vor jeder Kennzeichnung. Spam-Ordner wie `Spam` oder `Junk-E-Mail`
ruft DocuMan nicht ab. Was niemand gekennzeichnet hat, kommt durch, dafür helfen die Regeln oben.

Beim E-Mail-Import kommen standardmäßig nur PDFs mit, weil Signaturen und Logos sonst mitkämen. Unter
„Anhänge“ wählen Sie „Nur PDF“, „PDF und Bilder“ oder „Alle Dateianhänge“. In die Mail eingebettete Bilder
kommen nie mit.
Für Gmail, GMX, Web.de und andere Anbieter ist meist ein App-Passwort nötig.
Das Zertifikat des Mailservers wird geprüft, selbstsignierte Zertifikate werden abgelehnt.

## Arbeiten mit DocuMan

Die **Übersicht** zeigt Kennzahlen, die größten Dokumenttypen, Absendernamen, Tags und Kategorien sowie den
Eingang auf einen Blick. Die Tortengrafik „Eingespielt aus Quelle“ zeigt, wie viele Dokumente von welchem
Benutzer, aus welchem Postfach und aus dem Eingangsordner stammen. Ein Klick auf ein Stück öffnet diese
Dokumente.

Die Tortengrafik „Eingang bearbeitet von“ summiert je Benutzer, wie viele Dokumente aus dem Eingang
abgelegt wurden. Administratoren sehen darunter die Tabelle „Aktivitäten der Benutzer“: hochgeladene,
abgelegte, bearbeitete und gelöschte Dokumente je Benutzer und wann die Person zuletzt aktiv war.
Gezählt wird ab dem Update auf diese Fassung. Die Zahlen stecken in der Datensicherung, beim Umzug in die
andere Version ziehen sie nicht mit. Die Karte „Speicherverbrauch“ zeigt Administratoren, wie voll das
Laufwerk ist und wie viel DocuMan davon belegt, aufgeteilt in Dokumente, Datenbank und Sicherungen. Sie
zählt der Hintergrunddienst alle fünf Minuten, die Übersicht wartet nicht darauf. Neben dem Namen DocuMan
steht die laufende Version.

Übersicht, Dokumentlisten, Eingang, Ordner, die Listen der Stammdaten und die Seitenleiste halten sich
selbst auf dem neuesten Stand. Der Server prüft alle 4 Sekunden, ob neue Dokumente angekommen sind oder sich
etwas geändert hat, und schickt die Änderung per Push an die offenen Seiten. Sie tauschen nur ihren Inhalt
aus, ohne neu zu laden, Scrollposition und Eingaben bleiben. Solange Dokumente angehakt sind, ein Fenster
offen ist oder ein Dokument geändert, aber noch nicht gespeichert ist, wartet die Aktualisierung. Eine
Dokumentseite zeigt Text und Vorschau, sobald die Verarbeitung fertig ist. Die Aktualisierung zählt nicht
als Aktivität, die Abmeldung nach einer Stunde greift trotzdem.

Unter **Mein Konto → Darstellung** wählt jeder Benutzer sein Aussehen: Standard, Windows 11, Windows 10,
Windows 7, Windows Vista, Windows XP, macOS, Ubuntu, GNOME oder KDE Plasma, jeweils hell, dunkel oder wie
im System. Die Wahl gilt für das Konto auf jedem Gerät. Es sind Anmutungen in Farben und Formen, passende
Schriften erscheinen nur, wenn sie auf dem Gerät installiert sind. Beim Umzug zieht die Wahl nicht mit.

**Eingespielt von:** Das Attribut steht bei jedem Dokument im Bearbeitungsformular und lässt sich dort
korrigieren. In der Dokumentliste gibt es dazu einen eigenen Filter. Ältere Uploads zeigen „Unbekannt“,
denn wer sie eingespielt hat, wurde bisher nicht festgehalten.

**E-Mail-Metadaten:** Dokumente aus einem Postfach behalten Absender, Empfänger, Betreff, Sendedatum und
Nachrichten-ID. Sie stehen auf der Dokumentseite unter „Datei“, Absender und Betreff sind durchsuchbar.

Neue Dokumente erscheinen im **Eingang**, sobald ihre Verarbeitung fertig ist. Solange Texterkennung und
Vorschau noch laufen, stehen sie nur unter „In Verarbeitung“ und zählen nicht zum Eingang. Dort prüfen Sie
die Vorschläge und wählen „Ablegen und weiter“, bis der Eingang leer ist. Fehlgeschlagene Dokumente bleiben
im Eingang, damit sie nicht übersehen werden.

**Fehlgeschlagene Dokumente:** Scheitert die Verarbeitung, etwa weil die Texterkennung eine Datei nicht
lesen kann, zeigt die Detailseite den Grund. Sie können das Dokument erneut verarbeiten lassen oder die Angaben
selbst ergänzen und mit „Speichern und als Dokument übernehmen“ abschließen. Es zählt dann nicht mehr als
Fehler, verlässt den Eingang und wird wie jedes andere Dokument abgelegt. In der Dokumentliste übernimmt
„Fehlgeschlagene als Dokument übernehmen“ mehrere auf einmal, andere ausgewählte Dokumente bleiben dabei unverändert.

**Kategorien:** Unter **Kategorien** legen Sie eine Ordnung über den Dokumenttypen an, bis zu zehn Stufen tief,
etwa Finanzen / Bank / Girokonto. Jede Kategorie bekommt dazu eine übergeordnete, auf derselben Stufe ist
jeder Name nur einmal vergeben. Ein Dokument erhält seine Kategorie auf drei Wegen: über seinen Dokumenttyp,
der beim Bearbeiten eine Kategorie bekommt, über den Unterordner im Eingangsordner oder direkt auf der
Detailseite. Dort tippen Sie die Kategorie wie den Dokumenttyp ein, die Stufen getrennt durch /, etwa
„Finanzen / Bank“. Vorhandene Kategorien werden vorgeschlagen, neue Stufen legt DocuMan an. Eine eigene
Kategorie des Dokuments geht der seines Typs vor, ein leeres Feld nimmt sie wieder weg. Wird eine Kategorie gelöscht, rücken ihre Unterkategorien, Dokumenttypen und Dokumente eine Stufe
nach oben. Die Dokumentliste filtert nach Kategorie, eine Kategorie umfasst dabei alle Unterkategorien. Die
Suche findet Dokumente über jede Stufe ihrer Kategorie.

**Tags und Speicherort:** Die Tags eines Dokuments stehen auf der Detailseite als farbige Chips im Feld Tags,
das × entfernt einen. Tippen Sie in das Feld, schlägt DocuMan passende Tags vor. Enter oder ein Klick
übernimmt einen Vorschlag, ein Name, den es noch nicht gibt, wird beim Speichern als neuer Tag angelegt. Unter
der Kategorie zeigt **Speicherort**, wo die Datei liegt: die Ordner der Kategorie Stufe für Stufe und darunter
den Dateinamen.

**Ordner:** Die Ordneransicht zeigt alle Dokumente als Baum. Oben wählen Sie die Gliederung:

- **Kategorie:** die Stufen der Kategorie, darin die Dokumente, genau wie die Ablage auf dem NAS
- **Typ / Absender:** erst der Dokumenttyp, darin der Absendername, über alle Kategorien hinweg
- **Absender / Typ:** erst der Absendername, darin der Dokumenttyp

Die Adresse merkt sich die Wahl, etwa `/ordner?nach=typ` oder `/ordner?nach=absender`.

**Stapelbearbeitung:** In der Dokumentliste wählen Sie mehrere Dokumente aus und legen sie ab, setzen
Absendername, Typ, Kategorie oder Tags, übernehmen fehlgeschlagene, verarbeiten sie erneut oder löschen sie.
Bei „Kategorie setzen“ nimmt ein leeres Feld die eigene Kategorie weg, dann gilt die des Dokumenttyps.
„Alle auswählen“ über der Liste wählt alle angezeigten Dokumente der Seite aus, im Eingang etwa alle neuen auf
einmal. Während ein Dokument verarbeitet wird, auch erneut, lassen sich seine Angaben nicht bearbeiten. Die
Detailseite zeigt sie gesperrt an, die Stapelbearbeitung lässt solche Dokumente aus und sagt, wie viele.

**Automatische Zuordnung:** Bei Absendernamen, Dokumenttypen und Tags lassen sich Suchbegriffe
hinterlegen. Passen mehrere Absendernamen, gewinnt der Begriff, der am weitesten oben im Text
steht: Der Absender steht im Briefkopf, eine erwähnte Bank erst im Zahlungshinweis.
Absendernamen und Typen werden nur vorgeschlagen, wenn das Feld noch leer ist.

**Suche:**

| Eingabe | Bedeutung |
| --- | --- |
| `strom 2025` | beide Begriffe, auch Wortanfänge und Wortteile („rechnung“ findet „Stromrechnung“) |
| `"Beitrag für 2024"` | exakte Wortfolge |
| `rechnung -telekom` | ohne „telekom“ |
| `strom oder gas` | einer der Begriffe |

Die Taste `/` springt in die Suche. In der Dokumentliste aktualisieren sich die Treffer beim Tippen.

## KI-Zuordnung

Nach der Verarbeitung füllt die KI-Zuordnung leere Felder eines neuen Dokuments: Absendername, Dokumenttyp,
Kategorie, Tags und Dokumentdatum. Die Regeln der Stammdaten gehen vor, gesetzte Werte überschreibt sie nie.
Alles läuft im eigenen Netz, kein Dokument geht an einen fremden Dienst.

**Lernende Zuordnung:** DocuMan lernt aus den Dokumenten, die Sie schon zugeordnet haben. Ein neues Dokument
bekommt Absendername, Dokumenttyp, Kategorie und Tags seiner ähnlichsten Vorgänger, wenn diese
übereinstimmen. Ganz neue Absender bleiben leer, statt dem nächstbesten zugeschlagen zu werden. Das braucht
keinen zusätzlichen Dienst, kaum Arbeitsspeicher und nur Sekundenbruchteile. Je mehr Dokumente zugeordnet
sind, desto besser wird es. Abschalten lässt es sich mit `AI_LEARNING=false` in der `.env`.

**Sprachmodell (optional):** Mit einem Ollama-Server liest zusätzlich ein Sprachmodell die Dokumente, bei
denen noch etwas fehlt. Es erkennt auch neue Absendernamen und das Belegdatum. Dokumenttyp, Kategorie und
Tags wählt es nur aus den vorhandenen. Eingerichtet wird es in der `.env`:

```
OLLAMA_URL=http://ollama:11434
OLLAMA_MODEL=qwen2.5:3b
```

| Ollama läuft | Vorteil | Nachteil |
|---|---|---|
| auf dem NAS (Dienst `ollama` in `nas-paket/compose.yaml` einkommentieren, Ordner `data/ollama` anlegen) | immer verfügbar | ohne Grafikkarte oft über eine Minute je Dokument, 3 bis 6 GB Arbeitsspeicher |
| auf einem PC im Heimnetz, etwa `OLLAMA_URL=http://192.168.178.20:11434` | wenige Sekunden je Dokument | nur, solange der PC läuft |

Das Modell lädt DocuMan beim ersten Aufruf selbst herunter. Das Sprachmodell kommt im Worker immer zuletzt,
neue Dokumente warten nicht darauf. Ist Ollama nicht erreichbar, versucht DocuMan es nach fünf Minuten
erneut, die Dokumente bleiben so lange vorgemerkt. Auf einem PC muss Ollama Verbindungen aus dem Netz annehmen
(`OLLAMA_HOST=0.0.0.0`). Wird `OLLAMA_URL` wieder geleert, warten vorgemerkte Dokumente nicht mehr auf das
Sprachmodell.

**Wie das Sprachmodell besser wird:** Ist die lernende Zuordnung an, bekommt das Sprachmodell zu jedem Dokument
die drei ähnlichsten schon abgelegten Dokumente als Beispiel, mit Textanfang und Ihrer bestätigten Zuordnung.
So legt es ab wie Sie, statt nur zu raten. Je mehr Dokumente bestätigt sind, desto treffsicherer wird es.
Daneben zählt das Modell: Größere Modelle erkennen deutlich mehr, brauchen aber mehr Arbeitsspeicher und Zeit.

| Modell | Arbeitsspeicher | Eignung |
|---|---|---|
| `qwen2.5:3b` | etwa 3 GB | schwache Rechner, einfache Briefe |
| `qwen2.5:7b` | etwa 6 GB | guter Mittelweg |
| `qwen2.5:14b` oder `gemma3:12b` | etwa 10 GB | deutlich treffsicherer, ab 16 GB Arbeitsspeicher |

Modelle, die vor der Antwort nachdenken (etwa `qwen3`), fragt DocuMan ohne Nachdenken, das spart viel Zeit.
`OLLAMA_CONTEXT` (Standard 8192 Token) legt fest, wie viel Text das Modell auf einmal sieht. Dokumenttext,
die Listen der Stammdaten und die Beispiele müssen hineinpassen, sonst schneidet Ollama die Anfrage ab. Bei
sehr vielen Absendern, Kategorien oder Tags hilft ein größerer Wert, etwa 16384, der aber mehr Arbeitsspeicher
braucht.

**Status:** Solange das Sprachmodell ein Dokument noch vor sich hat oder gerade analysiert, zeigen Karte
und Detailseite „KI-Analyse“ beziehungsweise „KI-Analyse läuft“. Sobald es fertig ist, erscheinen die
ergänzten Angaben von selbst. Wer vorher speichert, behält das Dokument, wie es ist.

**Markierung und Bestätigung:** Was die KI gesetzt hat, ist am Dokument mit **KI** markiert. Speichern Sie
das Dokument oder legen Sie es ab, gelten die Angaben als bestätigt. Erst dann lernt DocuMan daraus, so
bestätigen sich Fehler nicht selbst. Haben Sie ein Dokument gespeichert, bevor das Sprachmodell dran war,
ändert es nichts mehr daran. Die Übersicht zeigt Administratoren den Stand: aus wie vielen Dokumenten gelernt
wurde, ob das Sprachmodell erreichbar ist und wie viele Angaben die KI bisher gesetzt hat.

### Wenn die Texterkennung scheitert

Scheitert die Texterkennung bei einem Scan ohne eigene Textebene, etwa weil Ghostscript das PDF nicht
verarbeiten kann, und ist ein Sprachmodell eingerichtet, liest die KI die Seiten selbst. DocuMan macht aus
den ersten drei Seiten Bilder und lässt das Sprachmodell den Text ablesen. Dafür braucht es ein Modell mit
Bildverständnis wie `qwen3.5`. Mit dem gelesenen Text geht es weiter wie nach einer gelungenen
Texterkennung: Vorschaubild, Dokumentdatum, Regeln, lernende Zuordnung und KI-Zuordnung.

Bis dahin bleibt das Dokument fehlgeschlagen. Die Detailseite zeigt „Die KI liest die Seiten bald selbst“,
die Karte in der Liste „KI liest“. Ohne Grafikkarte dauert eine Seite einige Minuten, die KI ist nach den
neuen Dokumenten und den angeforderten Prüfungen dran. Danach steht auf der Detailseite „Text von der KI
gelesen“ mit dem Grund, an dem die Texterkennung gescheitert ist. Der Text kann Lesefehler enthalten, und eine
durchsuchbare PDF-Fassung gibt es für solche Dokumente nicht, das Original bleibt maßgeblich.

Für Dokumente, die schon vorher fehlgeschlagen sind, steht auf der Detailseite **Text von der KI lesen
lassen**, in der Dokumentliste die Stapelaktion „Fehlgeschlagene von der KI lesen lassen“. Gelesen werden nur
fehlgeschlagene Dokumente ohne Text. Fällt das Sprachmodell aus, versucht DocuMan es nach der Pause erneut,
nach drei Ausfällen bleibt das Dokument fehlgeschlagen. Kann das Modell keine Bilder lesen oder findet es
keinen Text, steht das beim Fehler des Dokuments. Gelingt später eine erneute Verarbeitung, gilt wieder der
Text der Texterkennung.

### Zuordnung prüfen

Auch schon importierte und verschlagwortete Dokumente lassen sich noch einmal prüfen, etwa nachdem DocuMan aus
vielen weiteren Dokumenten gelernt hat. Auf der Detailseite startet **Zuordnung prüfen** die Prüfung eines
Dokuments, in der Dokumentliste prüft die Stapelaktion „Zuordnung von der KI prüfen lassen“ alle ausgewählten.

Die KI sieht sich das Dokument dabei an, als wäre es leer: erst die lernende Zuordnung, dann das Sprachmodell,
sofern eingerichtet, für alles Übrige und für das Dokumentdatum. Das läuft im Hintergrund, mit Sprachmodell auf
einem NAS ohne Grafikkarte etwa eine Minute je Dokument. Bis dahin steht auf der Detailseite „Prüfung
angefordert“, die Karte in der Liste trägt „Prüfung“, und die Seitenleiste zählt unter **Prüfung offen** alle
Dokumente, deren Prüfung noch läuft oder deren Vorschläge noch offen sind.

Danach zeigt die Detailseite das **Ergebnis der Prüfung**: jede vorgeschlagene Änderung von Absendername,
Dokumenttyp, Kategorie und Dokumentdatum mit bisherigem und neuem Wert, dazu Tags, die ergänzt werden könnten.
Darunter steht der **Speicherort** bisher und mit Ihrer Auswahl, jeweils als Ordnerhierarchie bis zum
Dateinamen. Er folgt jedem Haken. Geändert wird nichts, bevor Sie es bestätigen:

- **Ausgewählte übernehmen** übernimmt nur die angehakten Vorschläge und verwirft die übrigen. Die Datei zieht
  danach an ihren neuen Ort, die übernommenen Werte gelten als bestätigt.
- **Übernehmen und weiter** springt danach zum nächsten Dokument mit offenen Vorschlägen.
- **Alle verwerfen** lässt das Dokument, wie es ist.

Passt die Zuordnung, meldet die Prüfung das und schlägt nichts vor. Vorhandene Tags nimmt sie nie weg, sie
ergänzt höchstens welche. Ist die KI-Zuordnung abgeschaltet und kein Sprachmodell eingerichtet, gibt es keine
Vorschläge.

Fällt das Sprachmodell aus, etwa weil ihm der Arbeitsspeicher ausgeht, wartet die Prüfung. Die Detailseite
nennt dann den letzten Fehler, nach fünf Minuten versucht DocuMan es erneut. Nach drei Ausfällen bei demselben
Dokument prüft die lernende Zuordnung allein, der Hinweis im Ergebnis sagt das. Stürzt das Modell immer wieder
ab, ist es für den Arbeitsspeicher zu groß, ein kleineres Modell in `OLLAMA_MODEL` hilft.

### Fragen an die Dokumente

Ist ein Sprachmodell eingerichtet, steht in der Seitenleiste **Fragen**. Dort fragen Sie in eigenen Worten,
etwa „Wann läuft meine Kfz-Versicherung ab?“ oder „Welche Kündigungsfrist hat mein Mobilfunkvertrag?“.
DocuMan sucht mit der Volltextsuche die bis zu sechs passendsten Dokumente heraus und gibt dem Sprachmodell
deren Angaben (Titel, Absendername, Dokumenttyp, Kategorie, Datum, Tags) mit dem Textanfang und den Stellen,
die am besten zur Frage passen. Das Modell antwortet nur daraus und nennt die Dokumente, auf die sich die
Antwort stützt. Sie stehen als Links unter der Antwort. Findet die Suche nichts Passendes, sagt DocuMan das,
ohne das Modell zu fragen.

Nachfragen wie „Und was kostet sie?“ gehören zur selben Unterhaltung. Das Modell sieht dabei die letzten drei
Fragen und Antworten und die Dokumente der vorigen Antwort. **Neue Unterhaltung** beginnt von vorn, rechts
stehen die früheren Unterhaltungen. Jeder Benutzer sieht nur seine eigenen Fragen. Sie bleiben 90 Tage
gespeichert und lassen sich vorher löschen. Mit Strg+Enter geht die Frage ab.

Die Antwort schreibt der Worker, vor der Verarbeitung neuer Dokumente, weil jemand darauf wartet. Mit
`qwen3.5:9b` auf einem NAS ohne Grafikkarte dauert sie meist 20 bis 60 Sekunden, die Seite zeigt sie von
selbst an. Läuft gerade eine lange Texterkennung oder liest die KI Seiten, wartet die Frage, bis das fertig
ist. Ist das Sprachmodell nicht erreichbar, steht das an der Frage, und Sie können sie später noch einmal
stellen. Ein Benutzer kann bis zu drei Fragen gleichzeitig offen haben.

Das Sprachmodell kann sich irren, vor allem beim Rechnen über viele Dokumente und wenn die Suche das richtige
Dokument nicht findet. Wichtige Angaben prüfen Sie deshalb im genannten Dokument. Hilfreich sind Wörter, die im
Dokument stehen, etwa der Absender oder die Art des Dokuments.

## Dateien auf dem NAS

```
data/
  media/
    originals/           Originale, ihr Inhalt wird nie verändert
    archive/             durchsuchbare PDF/A-Fassungen
    thumbnails/          Vorschaubilder
  postgres/              Datenbank
consume/                 Eingangsordner
backup/                  Datensicherungen
```

Alle drei Ordner sind gleich aufgebaut und bilden nur die Kategorie ab, eine Ordnerebene je Stufe. Die
Dateien heißen wie der Titel nach Absendername, Dokumenttyp und Belegdatum, zum Beispiel
`originals/Gesundheit/Radiologie/Radiologie Brühl_Röntgenbild_20261110.pdf`. Absendername und Dokumenttyp
bekommen keine eigenen Ordner. Gibt es im selben Ordner mehrere Dateien mit diesem Namen, folgt ein Index wie
`Radiologie Brühl_Röntgenbild_20261110_2.pdf`. Heruntergeladene Dateien heißen genauso.

Ohne Kategorie liegt die Datei unter `Ohne Kategorie`. Fehlt der Absendername oder der Dokumenttyp, entfällt
er im Namen. Fehlen beide, steht der Titel an ihrer Stelle. Ohne Belegdatum zählt das Importdatum. Tags
bestimmen den Ordner nicht, weil ein Dokument mehrere haben kann.

**Titel:** Sobald Absendername oder Dokumenttyp bekannt sind, bildet DocuMan den Titel selbst aus
Absendername_Dokumenttyp_Datum, das Datum als JJJJMMTT, etwa `Radiologie Brühl_Röntgenbild_20261110`. Das
Feld Titel ist dann gesperrt und ändert sich mit, wenn Sie Absendername, Dokumenttyp oder Dokumentdatum
ändern. Ohne beide Namen behält ein Dokument den Titel aus Dateiname oder Betreff und lässt sich frei benennen.

Ändern Sie Kategorie, Absendername, Dokumenttyp, Titel oder Datum oder benennen Sie eine Kategorie, einen
Absendernamen oder Dokumenttyp um, zieht DocuMan die Dateien innerhalb weniger Sekunden nach. Leer gewordene
Ordner verschwinden dabei. Nach dem Update auf diese
Ablage ziehen vorhandene Dateien einmalig in die neuen Ordner und bekommen dabei ihren Titel nach dieser Regel. Während der Verarbeitung behalten neue
Dateien vorübergehend ihren ursprünglichen Namen. Benennen Sie Dateien nicht von Hand um, die Datenbank
merkt sich ihren Pfad.

## Datensicherung

Superuser finden in der Seitenleiste den Punkt **Datensicherung**. „Jetzt sichern“ schreibt Datenbank
und Dokumente in eine einzige ZIP-Datei, zum Beispiel `documan-20261031-020000-auto.zip`. Sie lässt
sich auch ohne DocuMan öffnen. Der Betrieb läuft währenddessen weiter, nur die Dokumentverarbeitung
wartet.

**Zeitplan:** Sicherungen laufen täglich oder wöchentlich zur eingestellten Uhrzeit. War das NAS zu
diesem Zeitpunkt aus, wird die Sicherung beim nächsten Start nachgeholt. „Aufbewahren“ begrenzt nur
die Archive des Zeitplans, von Hand erstellte Archive löscht DocuMan nie. Schlägt die letzte Sicherung
fehl, zeigt die Seitenleiste einen Hinweis.

**Zielordner:** Mit „Ordner wählen“ suchen Sie das Ziel aus oder legen einen neuen Ordner an. Zur
Auswahl stehen der Sicherungsordner aus `BACKUP_DIR` und mit `nas-paket/compose.yaml` auch die Ordner
des NAS unter `nas`. DocuMan läuft im Container und sieht nur eingebundene Ordner, für andere Laufwerke
ändern Sie `BACKUP_BROWSE_DIR` und erstellen das Projekt neu. Der Dokument- und der Eingangsordner sind
als Ziel gesperrt. Liegt der Sicherungsordner selbst auf dem NAS, taucht er unter `nas` ein zweites Mal
auf, etwa als `nas/backup/DocuMan`. Wählen Sie ihn dort, lässt DocuMan das Feld leer und sichert direkt in den
Sicherungsordner, statt in sich selbst oder in den leeren Ordner `nas`, den Docker darin anlegt.
Eine Sicherung auf derselben Festplatte schützt nicht vor deren Ausfall.

Das Archiv enthält nicht die `.env` und nicht den Eingangsordner. Es ist unverschlüsselt und enthält
alle Dokumente im Klartext, behandeln Sie es also wie die Dokumente selbst. Sichern Sie die `.env`
zusätzlich an einem sicheren Ort.

### Wiederherstellen und Neuinstallation

1. DocuMan wie oben installieren und die alte `.env` verwenden. Ohne den ursprünglichen `SECRET_KEY`
   funktioniert alles außer den Postfach-Passwörtern: Betroffene Postfächer werden deaktiviert und
   brauchen ein neu eingegebenes Passwort.
2. Das Archiv in den Sicherungsordner kopieren. Unterordner werden bis zu drei Ebenen tief gefunden,
   tiefere Ablagen nach Auswahl als Zielordner.
3. Mit dem Admin-Konto aus der `.env` anmelden, unter **Datensicherung** das Archiv wählen und
   „Wiederherstellen“ bestätigen.

Danach gelten die Benutzer und Passwörter aus der Sicherung, alle bisherigen Anmeldungen enden. Das
Archiv wird vorab vollständig geprüft, und die Datenbank wird in einer einzigen Transaktion ersetzt:
Scheitert etwas, bleibt der bisherige Stand erhalten. Auf Wunsch sichert DocuMan vorher den aktuellen
Stand. Solche Archive enden auf `-vor-wiederherstellung.zip`. Archive älterer Versionen werden
automatisch hochgestuft, Archive neuerer Versionen werden abgelehnt.

Sicherungen der Java-Version lassen sich hier einspielen und umgekehrt, beide Fassungen haben dieselbe
Datenbank. So wechseln Sie zwischen Java und Vaadin: Sicherung erstellen, im anderen System
wiederherstellen. Sicherungen der Django-Version lassen sich hier nicht einspielen und umgekehrt, DocuMan
lehnt solche Archive mit einem Hinweis ab. Für diesen Wechsel gibt es den Umzug.

## Umzug zwischen Vaadin- und Django-Version

Der Umzug bringt Dokumente, Stammdaten, Benutzer und Postfächer in die jeweils andere Version. Er
steht Superusern unter **Datensicherung → Umzug** zur Verfügung, in der Django-Version genauso.

1. Im alten System „Umzugsarchiv erstellen“ wählen. Die Datei heißt zum Beispiel
   `documan-umzug-20261101-100000-java.zip` und liegt im aktuellen Zielordner der Datensicherung.
2. Die Datei in den Sicherungsordner des neuen Systems kopieren. Sie erscheint dort unter **Umzug**.
3. Im neuen, noch leeren System „Einspielen“ wählen und mit `UMZIEHEN` bestätigen.

Kategorien ziehen in beide Richtungen mit um, auch die eigenen Kategorien einzelner Dokumente.

Eingespielt wird nur in ein System ohne Dokumente, sonst ist die Schaltfläche gesperrt. Das Archiv wird
vorab vollständig geprüft. Scheitert etwas, bleibt das System, wie es war.

Passwörter werden nicht übertragen, weder die der Benutzer noch die der Postfächer:

- Neue Benutzer haben danach kein nutzbares Passwort. Schicken Sie ihnen unter „Benutzer“ mit „Zugangsmail
  senden“ einen Link oder vergeben Sie es dort selbst. Der Lauf nennt ihre Anzahl. Vorhandene Benutzer behalten Passwort und Rechte.
- Postfächer sind deaktiviert. Tragen Sie das Passwort neu ein und aktivieren Sie sie wieder.
- Beim Einspielen werden keine E-Mails verschickt. Die Zugangsmail können Sie danach in der
  Benutzerliste auslösen.

Dokumente behalten Datum, Status und Dateien, der Suchindex entsteht neu. Dokumente, deren Originaldatei
fehlt, lässt das Archiv aus und der Lauf nennt sie. Umzugsarchive erscheinen nicht unter den Sicherungen,
die Aufbewahrung des Zeitplans lässt sie in Ruhe, und sie enthalten alle Dokumente im Klartext.
Das Format beschreibt `docs/umzugsformat.md`.

## E-Mail

### Postfächer bei Microsoft

Outlook.com, Hotmail und Microsoft 365 nehmen über IMAP keine Passwörter mehr an. DocuMan meldet sich
deshalb per Gerätecode an: Sie öffnen die Seite von Microsoft, geben den angezeigten Code ein und
bestätigen den Zugriff. Gespeichert wird nur ein verschlüsselter Zugriffsschlüssel, nie Ihr Passwort. Das
NAS muss dafür nicht aus dem Internet erreichbar sein.

Einmalig braucht DocuMan dafür eine eigene App-Registrierung bei Microsoft:

1. Unter <https://entra.microsoft.com> bei **App-Registrierungen** eine neue Registrierung anlegen.
2. Als Kontotyp „Konten in einem beliebigen Organisationsverzeichnis und persönliche Microsoft-Konten“
   wählen, eine Umleitungs-URI ist nicht nötig.
3. Unter **Authentifizierung** „Öffentliche Clientflows zulassen“ einschalten.
4. Unter **API-Berechtigungen** die delegierte Berechtigung `IMAP.AccessAsUser.All` von Office 365
   Exchange Online hinzufügen.
5. Die **Anwendungs-ID (Client-ID)** als `MICROSOFT_CLIENT_ID` in `.env` eintragen und die Container neu
   starten.

Wer nur ein privates Microsoft-Konto hat, braucht für die Registrierung unter Umständen zuerst ein
kostenloses Verzeichnis (Mandant) bei Microsoft Entra. Bei Microsoft 365 muss IMAP für das Postfach
erlaubt sein, das kann die Verwaltung gesperrt haben. Läuft die Anmeldung ab, zeigt das Postfach einen
Fehler, unter „Bearbeiten“ verbinden Sie es neu.

### Benachrichtigungen

Jeder Benutzer braucht eine E-Mail-Adresse. Superuser tragen sie beim Anlegen ein. Bestehende Benutzer
ohne Adresse werden nach der Anmeldung danach gefragt und können erst dann weiterarbeiten.

Beim Anlegen eines Benutzers vergeben Sie kein Passwort. DocuMan verschickt eine Zugangsmail mit dem
Benutzernamen und einem Link, über den der Benutzer sein Passwort selbst festlegt. Der Link gilt 2 Stunden und
wirkt nur einmal. Scheitert der Versand, bleibt der Benutzer bestehen und die Seite zeigt eine Warnung. In
der Benutzerliste verschickt „Zugangsmail senden“ einen neuen Link. Ohne Mailversand vergeben Sie das
Passwort beim Bearbeiten des Benutzers.

Die Zugangsmail und die Mail zur Aktivierung einer Registrierung nennen den Eingangsordner und bringen eine
**persönliche Kurzanleitung** als PDF mit (`DocuMan-Kurzanleitung.pdf`). Sie begrüßt den Benutzer mit seinem
Vornamen, ohne Vornamen mit dem Benutzernamen, und erklärt Anmelden, Einreichen, den Eingang, die Suche und
„Fehlerhafte Importe“. Oben stehen zwei farbige Kästen: „Ihre Anmeldung“ mit dem Benutzernamen und einem
anklickbaren Link zur Anmeldeseite (aus `SITE_URL`, ohne `SITE_URL` verweist sie an den Administrator), darunter
der Eingangsordner, so wie Benutzer ihn im Netz finden:
Mit `CONSUME_SHARE` in der `.env`, etwa `\\NAS\scan`, steht dort dieser Pfad,
sonst der Pfad auf dem NAS. Weitere überwachte Ordner stehen darunter.

Den Versand richten Sie in `.env` ein:

| Variable | Bedeutung |
| --- | --- |
| `SITE_URL` | Adresse des Systems in den Nachrichten, ohne Angabe die Adresse der aktuellen Anfrage |
| `EMAIL_HOST` | SMTP-Server, leer bedeutet: kein Versand |
| `EMAIL_PORT` | Port, Standard 587 |
| `EMAIL_SECURITY` | `starttls`, `ssl` oder `none` |
| `EMAIL_HOST_USER` | Benutzername am SMTP-Server |
| `EMAIL_HOST_PASSWORD` | Passwort am SMTP-Server |
| `CONSUME_SHARE` | Netzwerkpfad des Eingangsordners für die Kurzanleitung, etwa `\\NAS\scan` |
| `EMAIL_FROM` | Absender, ohne Angabe der Benutzername am SMTP-Server |
| `DAILY_REPORT_TIME` | Uhrzeit der täglichen Übersicht beim ersten Start, Standard 07:00, leer: zunächst aus. Danach gilt die Seite „Übersichtsmail“ |

Hinter einem Reverse Proxy setzen Sie `SITE_URL`, damit die Mail die öffentliche Adresse nennt. Das
Zertifikat des Mailservers wird geprüft, ein Versuch dauert höchstens 15 Sekunden.

**Tägliche Übersicht:** Standardmäßig jeden Tag um 07:00 Uhr bekommen alle aktiven Superuser mit E-Mail-Adresse
eine Übersicht über die letzten 24 Stunden: neue Dokumente nach Quelle, wartende und fehlgeschlagene Dokumente
mit Grund, Aktivitäten der Benutzer, Zustand der Postfächer mit ihrem IMAP-Ordner, letzte Sicherung und
Speicherverbrauch. Diagramme zeigen die neuen Dokumente der letzten 14 Tage, ihre Herkunft in den letzten
30 Tagen, die fünf größten Dokumenttypen, die Dokumente je Kategorie der obersten Stufe samt
Unterkategorien und die Belegung des Speichers. Unter „Verzeichnisse“ stehen die
eingestellten Eingangsordner mit ihrem Pfad auf dem NAS, ob DocuMan sie erreicht und wie viele Dateien dort
warten oder abgelehnt wurden, dazu Zielordner und Zeitplan der Sicherung. Die Balken sind reines HTML und
erscheinen in jedem Mailprogramm sofort, die Textfassung der Mail nennt dieselben Werte als Liste.

**Übersichtsmail einstellen:** Auf der Seite „Übersichtsmail“ (nur für Superuser) legen Sie fest, ob und wann
die Übersicht geht: Uhrzeit und Wochentage, etwa nur Montag bis Freitag. Jeder Abschnitt lässt sich einzeln
abwählen. Herkunft der Dokumente, Dokumenttypen, Kategorien und Speicher zeigt die Mail wahlweise als Balken
oder als Torte. Torten kommen als eingebettete Bilder mit der Mail, ohne Verbindung nach außen, Werte und Anteile stehen
in einer Legende daneben. Manche Mailprogramme zeigen eingebettete Bilder erst nach einem Klick. Bei den
Dokumenttypen fasst die Torte alle kleineren Typen als „Weitere Dokumenttypen“ zusammen, beim Speicher zeigt sie
das ganze Laufwerk einschließlich dessen, was andere Programme belegen. Empfänger sind alle aktiven Superuser
mit E-Mail-Adresse, wer die Übersicht nicht bekommen soll, wird abgewählt. Weitere Adressen, etwa ein
Sammelpostfach, tragen Sie eine je Zeile ein. „Jetzt an mich senden“ schickt die Übersicht sofort an Sie, zum
Ausprobieren, ebenso „Übersicht jetzt an mich senden“ unter „Mein Konto“. `DAILY_REPORT_TIME=HH:MM` in der
`.env` gibt nur beim ersten Start die Uhrzeit vor, `DAILY_REPORT_TIME=` ohne Wert lässt die Übersicht zunächst
ausgeschaltet. Danach gilt allein die Seite. War DocuMan zum Termin nicht in Betrieb, kommt die Übersicht am
selben Tag später nach, an einem Tag aber nie zweimal.

## Benutzer und Registrierung

Es gibt zwei Rollen. **Standardbenutzer** suchen, bearbeiten und ergänzen Dokumente und Stammdaten und pflegen
unter „Mein Konto“ Namen, E-Mail-Adresse und Passwort. **Superuser** dürfen zusätzlich löschen und verwalten
Postfächer, Sicherungen und Benutzer.

Mit `REGISTRATION_ENABLED=true` in der `.env` und eingerichtetem Mailversand erscheint auf der Anmeldeseite
„Konto anlegen“. Dort gibt man Benutzername, Namen und E-Mail-Adresse an, aber kein Passwort. Über den
Link aus der Aktivierungsmail legt man innerhalb von 48 Stunden sein Passwort fest. Erst dann ist das Konto
aktiv, als Standardbenutzer. Eine geänderte E-Mail-Adresse gilt ebenfalls erst nach der Bestätigung. Die Registrierung ist ausgeschaltet, weil jedes bestätigte Konto das ganze Archiv lesen
kann. Schalten Sie sie nur ein, wenn die Seite nicht offen im Internet steht.

Mit eingerichtetem Mailversand steht auf der Anmeldeseite „Passwort vergessen?“. Nach Eingabe der
E-Mail-Adresse kommt ein Link, über den man ein neues Passwort vergibt. Er gilt 2 Stunden und wirkt nur
einmal, bis dahin bleibt das bisherige Passwort gültig. Die Seite verrät nicht, ob es zu einer Adresse ein
Konto gibt.

## Historie

DocuMan führt ein **Anmeldelog** und ein **Änderungslog**. Superuser sehen beides unter **Historie** in der
Seitenleiste, umschaltbar zwischen „Änderungen“ und „Anmeldungen“ und filterbar nach Benutzer, Bereich
beziehungsweise Ergebnis und Zeitraum (heute und gestern, 7 Tage, 30 Tage, 12 Monate).

- **Anmeldungen:** jede erfolgreiche Anmeldung, jeder Fehlversuch mit Grund („Benutzername oder Passwort
  falsch“, „Konto nicht aktiv“) und jede Abmeldung, mit Zeit, Benutzername, IP-Adresse und Browser.
- **Änderungen an Dokumenten:** je geändertem Feld eine Zeile mit dem Wert davor und danach, etwa
  „Kategorie: Gesundheit → Finanzen“. Erfasst sind Titel, Absendername, Dokumenttyp, Kategorie,
  Dokumentdatum, Tags, Notizen, „Eingespielt von“, Ablegen aus dem Eingang, Übernehmen fehlgeschlagener
  Dokumente und erneutes Verarbeiten, egal ob auf der Detailseite, per Stapelbearbeitung oder über die
  Prüfung der Zuordnung. Dazu das Einlesen mit Herkunft und Dateiname und das Löschen.
- **Stammdaten:** Anlegen, Umbenennen, Regeln, Farben und Löschen von Kategorien, Dokumenttypen,
  Absendernamen und Tags, auch wenn sie beim Speichern eines Dokuments neu entstehen.
- **Benutzer:** Anlegen, Registrierung und Bestätigung, Rechte, Aktivierung, Namen, E-Mail-Adresse,
  Passwortänderungen (nur dass, nie das Passwort) und Löschen.
- **Einstellungen:** Postfächer, Zeitplan der Datensicherung, Übersichtsmail und Eingangsordner.

Was der Worker ohne Benutzer tut, etwa das Einlesen aus Eingangsordner oder Postfach, steht unter „System“.
Auf der Detailseite eines Dokuments zeigt der zugeklappte Abschnitt **Verlauf** die letzten 50 Änderungen
dieses Dokuments, für alle Benutzer. Einträge, die älter als 12 Monate sind, löscht der Worker von selbst.
Eine Wiederherstellung bringt die Historie auf den Stand der Sicherung.

## Betrieb

Aktualisieren, nachdem neue Projektdateien kopiert wurden. `--pull` holt dabei ein neues Basis-Image, `--no-cache`
baut alles neu, damit auch die aktuellen Sicherheitsupdates von Debian ins Image kommen. Ohne `--no-cache` hält
Docker den Schritt mit den Updates im Zwischenspeicher:

```bash
docker compose build --pull --no-cache
docker compose up -d
```

Protokolle ansehen:

```bash
docker compose logs -f worker
```

Weitere Benutzer legen Superuser in der Seitenleiste unter „Benutzer“ an, siehe Abschnitt „E-Mail“. Alle
Benutzer sehen alle Dokumente. Das eigene Passwort ändert jeder Benutzer unter „Passwort ändern“.

Weitere OCR-Sprachen brauchen zwei Änderungen: `TESSERACT_LANGS` im `Dockerfile` und
`OCR_LANGUAGES` in `.env`. Danach neu bauen.

Die Java-Prozesse begrenzen `WEB_HEAP_MB` und `WORKER_HEAP_MB` in `.env`. Die OCR läuft außerhalb
davon. Der Worker liest Bilder beim Umwandeln in PDF in seinen Speicher: Scheitern sehr große Scans,
erhöhen Sie `WORKER_HEAP_MB`.

### Umstieg auf PostgreSQL 18

DocuMan nutzt PostgreSQL 18. Eine Datenbank der Version 17 übernimmt PostgreSQL 18 nicht von selbst. Mit
der neuen `compose.yaml` startet `db` dann nicht und meldet im Protokoll, die Daten stammten von Version 17.
Die Daten bleiben dabei unangetastet. So ziehen Sie sie um, im Projektordner (auf der Synology in einer
SSH-Sitzung, mit `sudo` vor `docker`):

1. Mit der bisherigen `compose.yaml` die Datenbank sichern:

   ```bash
   docker compose up -d --wait db
   docker compose exec -T db pg_dump -U documan -d documan --format=custom > documan-pg17.dump
   docker compose down
   ```

2. Den alten Datenordner beiseitelegen, bei `DB_DIR=./data/postgres` etwa so:

   ```bash
   mv data/postgres data/postgres-17
   mkdir data/postgres
   ```

   Ohne `DB_DIR` liegt die Datenbank im Docker-Volume `documan-vaadin_documan_vaadin_db`. Löschen Sie es erst, wenn
   `documan-pg17.dump` vorliegt und nicht leer ist: `docker volume rm documan-vaadin_documan_vaadin_db`.

3. Die neue `compose.yaml` einspielen, die Datenbank neu anlegen und die Sicherung einspielen:

   ```bash
   docker compose pull
   docker compose up -d --wait db
   docker compose exec -T db pg_restore -U documan -d documan --no-owner --exit-on-error < documan-pg17.dump
   docker compose up -d
   ```

Läuft DocuMan danach mit allen Dokumenten, können `data/postgres-17` und `documan-pg17.dump` weg. Die
Sicherungen von DocuMan selbst lassen sich in beiden Versionen wiederherstellen, die Werkzeuge im Image
sind Version 18 und arbeiten auch mit einer Datenbank der Version 17.

### Sicherheit

DocuMan ist für das Heimnetz gedacht und spricht selbst nur HTTP. Stellen Sie den Port nicht direkt ins
Internet. Für den Zugriff von unterwegs eignet sich ein VPN (z. B. WireGuard oder Tailscale).
Hinter einem Reverse Proxy mit HTTPS setzen Sie `HTTPS=true` in `.env`. Mit `ALLOWED_HOSTS` schränken Sie
die zulässigen Hostnamen ein.

Nach einer Stunde ohne Aktivität meldet DocuMan ab, die Seite wechselt spätestens eine Minute später selbst
zur Anmeldung. Als Aktivität zählt jede Seite und jede Aktion, nicht aber die Aktualisierung per Push. Eine
Anmeldung endet außerdem beim Abmelden, nach einer Passwortänderung, nach einer Wiederherstellung und
wenn der Web-Container neu startet.

## Entwicklung

Das Datenmodell mit allen Tabellen und Beziehungen beschreibt `docs/datenmodell.md`, die Grafik liegt daneben als
`docs/datenmodell.svg` und `docs/datenmodell.pdf`.

Die Anwendung ist in Java 25 und Spring Boot 4 geschrieben und läuft in zwei Containern aus demselben
Image: `web` liefert die Oberfläche, `worker` verarbeitet Warteschlange, Eingänge und Sicherungen.

- **Oberfläche:** Vaadin 25 (Flow) mit den freien Kernkomponenten. Die Seiten sind Java-Klassen unter
  `de.documan.ui`, der Server hält ihren Zustand und schickt Änderungen per Push. Das Stylesheet und die
  zehn Aussehen sind dieselben wie in der Java-Version, `vaadin.css` gibt sie an die Vaadin-Komponenten
  weiter. Ohne eigenen Frontend-Code nimmt der Build das fertige Bundle von Vaadin, ein Node-Build ist nicht
  nötig.
- **Datenbank:** `JdbcClient` statt JPA, weil Suche und Warteschlange auf `tsvector`, Trigrammen und
  `SKIP LOCKED` aufbauen. Das Schema verwaltet Flyway.
- **Warteschlange:** ein eigener Worker auf der Datenbank statt Redis, genau eine Instanz. Sicherungen
  laufen dadurch nie gleichzeitig mit der Dokumentverarbeitung.
- **Werkzeuge:** OCRmyPDF, Poppler, `file` und die PostgreSQL-Clients laufen als eigene Prozesse.

Tests laufen im Container gegen echtes PostgreSQL und echtes OCRmyPDF, IMAP-Abruf und Mailversand gegen
einen eingebetteten Mailserver:

```bash
docker compose -f docker-compose.test.yml run --rm --build tests
```

```bash
docker compose -f docker-compose.test.yml down -v
```

Die Version in der Oberfläche kommt beim Bauen des Images hinein, zum Beispiel mit
`--build-arg DOCUMAN_VERSION=2026.11.02-1`. Ohne Angabe steht dort `dev`.

`DocuMan-Anleitung.pdf` entsteht aus dieser Datei. Nach jeder Änderung neu erzeugen:

```bash
docker build -t documan-anleitung tools/anleitung
```

```bash
docker run --rm -v .:/app documan-anleitung
```

## Lizenz

DocuMan steht unter der MIT-Lizenz, siehe Datei `LICENSE`. Die Schrift Inter steht unter der SIL Open
Font License, siehe `src/main/resources/static/fonts/Inter-LICENSE.txt`.
