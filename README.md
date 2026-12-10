# Fonado für Android

Native Android-App in Kotlin und Jetpack Compose. Referenz ist der aktuelle lokale Stand von `fonado-ios` mit Odoo-Adressbuch. Paketname `ai.fonado.android`, Version `0.2.0 (3)`, Android 9/API 28 oder neuer, Ziel-API 36. Liblinphone 5.5.23 entspricht der iOS-Telefoniebasis.

## Bauen und prüfen

Der Mac kann Fonado mit JDK, Android-SDK und Gradle bauen, testen und signieren. Android Studio ist optional und kann das Projekt direkt öffnen. Für die Kommandozeile auf diesem Apple-Silicon-Mac:

```sh
python3 tools/setup-toolchain.py
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
python3 tools/create-upload-key.py
./gradlew :app:bundleRelease
python3 tools/verify-bundle.py
python3 tools/verify-apk.py
```

Die heruntergeladenen Werkzeuge und Caches liegen in `.toolchain/` und gehören nicht in Git. Der Standard-Gradle-Wrapper prüft die Distribution mit SHA-256. Android Studio darf einen eigenen JDK-/SDK-Pfad verwenden. `setup-toolchain.py` richtet ausschließlich eine projektlokale Kommandozeilenumgebung ein; es installiert keine Android-Studio-GUI.

Debug-APK: `app/build/outputs/apk/debug/app-debug.apk`. Signiertes Release-Bundle: `app/build/outputs/bundle/release/app-release.aab`. Release-Builds brechen ohne geschützte Upload-Signierung ab. `create-upload-key.py` erzeugt den lokalen Schlüssel einmalig außerhalb des Projekts und prüft bei Wiederholung die vorhandenen Dateien. Debug-Signaturen sind ausschließlich für lokale Tests. [Signierung und Play-Stand](docs/PLAY-RELEASE.md).

Die Verteilung für den ersten Gerätetest läuft über den internen Google-Play-Kanal. Der [Ablauf für das Galaxy A17](docs/PLAY-RELEASE.md#erster-gerätetest-am-galaxy-a17) führt durch Installation, Anruf und Diagnose.

## Funktionsumfang

- Favoriten, Anrufliste, Wählen, Kontakte und Team, mit originalen Fonado-Vektorkonturen, App-Icon, Manrope-Schriften und adaptiver iOS-Markenpalette.
- E-Mail-Code und Kennwort, gerätegebundene Anmeldung, Sitzungserneuerung, Firmenauswahl und automatische sichere Cloud-Nebenstelle.
- Teamadressbuch, Telefoniepräsenz, persönliche Namen, Geräteprofile, Arbeitsmodus/Zeitplan, Erreichbarkeit, Rufteam-Pausen und Weiterleitung.
- Persönliche Favoritengruppen und Reihenfolge, Offline-Änderungen, verschlüsselte lokale Caches und Revisions-/Konfliktabgleich mit dem vorhandenen Konto.
- Odoo-Adressbuch mit Suche und Kontaktkarten. Die App zeigt bei eindeutigen Rufnummerntreffern den Odoo-Kontaktnamen auch für bestehende Anrufe.
- Gemeinsame Anrufhistorie mit Löschfunktion, Gerätekontakte nach Berechtigung, mehrere Rufnummern und Anlage von Kontakten über den Android-Kontakteditor.
- Liblinphone-Telefonie mit TLS-Zertifikats-/Hostnamenprüfung, verpflichtendem SRTP, ICE/STUN/TURN, Halten, Stummschalten, DTMF, Audioauswahl, direkter und Rückfragevermittlung.
- Android Telecom, Gesprächsdienst, eingehende Anrufbenachrichtigungen, System-Anrufliste, Headset-Steuerung, Nicht-stören und gefilterte Diagnose mit echten SDK-Audiowerten.
- Datenschutzerklärung und bestätigte Kontolöschungsanfrage mit Wiederaufnahme verlorener Antworten.

Die Übersicht in [docs/PARITY.md](docs/PARITY.md) trennt implementierte Funktionen und noch ausstehende Abnahme. Ein erfolgreicher Quellbuild belegt keine bestandenen echten Telefonate oder Push-Zustellungen.

## Android-Push

Für Push ist ein Firebase-Projekt mit Android-App `ai.fonado.android` erforderlich. Seine heruntergeladene `google-services.json` liegt im Projektstamm und wird nicht versioniert. Der Build übernimmt daraus nur die Firebase-App-Konfiguration. Ohne diese Datei bleibt ein lokaler Build möglich; die App meldet Hintergrundanrufe erst nach bestätigter serverseitiger Anmeldung als aktiv.

Der FCM-Transport ist seit 16. November 2026 auf dem laufenden Fonado-Server aktiv. Die Service-Account-Konfiguration ist ausschließlich serverseitig und mit den vorhandenen systemd-/TPM-Credentials geschützt. 135 Serverprüfungen und Googles Testanfrage ohne Zustellung waren erfolgreich; der echte Hintergrund-Anruftest auf einem Android-Gerät steht aus. Private Schlüssel gehören niemals in die Android-App. Einzelheiten: [Push-Einrichtung](docs/PUSH-SETUP.md) und [Rollout-Nachweis](docs/SERVER-PUSH-ROLLOUT.md).

## Sicherheits- und Testgrenzen

Zugangsdaten und persönliche Caches werden mit Android Keystore und AES-GCM verschlüsselt. Backup und Geräteübertragung dieser lokalen Daten sind ausgeschlossen. Die App lädt kein vollständiges Adressbuch zum Server hoch. Externe `tel:`-Aufrufe öffnen die Wähltastatur mit vorausgefüllter Nummer; sie telefonieren erst nach einem Tap.

Die JVM-Tests verwenden ausschließlich synthetische Daten. Die Compose-Tests rendern die echte Oberfläche unter Robolectric und legen Prüfbilder unter `app/build/reports/fonado-ui/` ab. Zusätzlich existieren Android-Instrumentierungstests für einen angeschlossenen Emulator bzw. ein Gerät. Die Tests versenden keine Anmelde-E-Mails und starten keine echten Telefonate.

## Lizenz

AGPL-3.0-or-later entsprechend dem vorhandenen iOS-Projekt; siehe [LICENSE](LICENSE). Fremdkomponenten behalten ihre Lizenzen. Siehe [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).
