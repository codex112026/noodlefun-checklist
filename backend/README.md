# NF Checkliste – Backend (Web-Verwaltung + Synchronisierung)

Cloudflare Worker + D1 (Datenbank) + R2 (Dateien). Läuft ohne Server, Kosten im kostenlosen Rahmen für diesen Umfang.
部署在 Cloudflare 上，不需要自己的服务器。

## Was es kann (Stand jetzt)
- **Synchronisierung** mit der Handy-App: Einträge (inkl. Unterschriften), Listen (Reinigungsplan, Getränke, Geräte, Leuchten) und Monats-PDFs.
- **Web-Verwaltung** (Passwort-Login): Einträge ansehen/löschen, Listen hinzufügen/ändern/löschen, Monats-PDFs ansehen/löschen, E-Mail-Adressen freigeben/deaktivieren sowie Geräte aktivieren/sperren.
- Löschungen im Web (Einträge, Listen, Archiv-PDFs) werden beim nächsten Abgleich auf die Geräte übertragen.
- **Noch nicht:** Formulare im Web ausfüllen und PDF im Browser exportieren (nächster Schritt).

## Einrichtung (einmalig)

### 1. Cloudflare: Datenbank und Speicher anlegen (EU)
Im Cloudflare-Dashboard (oder mit `wrangler`):
1. **Workers & Pages → D1 → Create database**: Name `nf-checklist`, Standort **Western Europe**. Die angezeigte **Database ID** kopieren.
2. **R2 → Create bucket**: Name `nf-checklist-files`, Standort **Europe**.
   （D1 / R2 请选欧洲区域；记录里有员工姓名和签名，属于个人数据。）

### 2. GitHub: Variable und Secrets (Repo → Settings → Secrets and variables → Actions)
| Typ | Name | Inhalt |
|---|---|---|
| Variable | `D1_DATABASE_ID` | die Database ID aus Schritt 1 |
| Secret | `ADMIN_PASSWORD` | Passwort für die Web-Verwaltung (lang wählen, z. B. 16+ Zeichen) |
| Secret | `SESSION_SECRET` | beliebige lange Zufallszeichenkette (40+ Zeichen) |
| Secret | `CLOUDFLARE_API_TOKEN` | API-Token mit Rechten: Workers Scripts: Edit, D1: Edit, Workers R2 Storage: Edit |
| Secret | `CLOUDFLARE_ACCOUNT_ID` | Account-ID |

### 3. Veröffentlichen
Änderungen in `backend/` auf `main` pushen (oder in GitHub: Actions → *Deploy Backend* → Run workflow).
Der Workflow führt die Tests aus, legt die Tabellen an und veröffentlicht den Worker.
Adresse: `https://nf-checklist.<dein-account>.workers.dev` (steht im Log). Eine eigene Domain, z. B. `checkliste.deine-domain.at`, kann man im Cloudflare-Dashboard beim Worker unter *Settings → Domains & Routes* hinzufügen.

### 4. Gerät aktivieren
1. Web-Verwaltung öffnen, mit dem Passwort anmelden → Tab **E-Mail-Freigabe** → autorisierte E-Mail-Adresse hinzufügen.
2. In der App: **Einstellungen → Synchronisierung** → Server-Adresse, exakt passende E-Mail-Adresse und Gerätename eingeben → *Aktivieren*. Es werden keine E-Mails oder Codes versendet.
3. Fertig. Die App gleicht danach automatisch ab (beim Öffnen und kurz nach jeder Änderung).

E-Mail-Adressen werden nach Entfernen äußerer Leerzeichen exakt und **case-sensitiv** verglichen. Das Deaktivieren/Löschen einer E-Mail sperrt alle zugehörigen Geräte sofort für weitere Synchronisierung. Einzelne Geräte können zusätzlich im Tab **Geräte** gesperrt werden.

## Sicherheit
- Passwort nur als Secret im Worker, Session-Cookie (HttpOnly, Secure, SameSite=Strict, 12 h), Sperre nach 10 Fehlversuchen.
- Handy-Geräte nutzen einen eigenen Token (nur als Hash gespeichert); in der Verwaltung jederzeit sperrbar. Die Geräteautorisierung wird bei jedem Sync gegen die aktive E-Mail-Freigabe geprüft.
- Alle Verbindungen nur über https.

## Tests lokal
`cd backend && node --no-warnings test/run.mjs` (Node 22). Prüft Login, Kopplung, Abgleich, Konflikte, Löschungen, Archiv, Sperre.


## PDF-Export (Admin)
Die Verwaltung enthält einen PDF-Export mit Filter nach E-Mail-Adresse, Formular und Datumsbereich. Die Ausgabe erfolgt über den Browser-Druckdialog (als PDF speichern oder drucken). Administrator-Exporte sind nicht durch Geräteberechtigungen eingeschränkt.
