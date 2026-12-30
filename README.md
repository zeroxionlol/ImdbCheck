# IMDb Check (Android)

Eigene App im Stil von seriesgraph.com: Filme und Serien suchen, IMDb-Wertungen sehen und eine eigene Liste führen. Alle Daten liegen nur auf dem Handy.

## Installieren / Aktualisieren
1. Auf dem Handy unter **Releases** die neueste `ImdbCheck-1.0.x.apk` herunterladen.
2. Datei öffnen und „Installieren“ tippen (beim ersten Mal die Installation aus dieser Quelle erlauben).
3. Updates einfach über die alte Version installieren – die Liste bleibt erhalten.

## Funktionen
- Suche mit Vorschlägen ab 3 Buchstaben (Poster, Jahr, Film/Serie, Darsteller)
- Detailseite mit IMDb-Wertung, Stimmen, Genres, Handlung
- Serien: Episoden-Heatmap (Staffeln × Folgen, Farbskala), Verlaufsgraph mit Trendlinie je Staffel, Staffel-Durchschnitt, Top- und Flop-Folgen
- Meine Liste: IMDb-Wertung, Filter (Filme/Serien), Sortierung, „Gesehen“-Haken, automatische Aktualisierung alle 12 Stunden
- Top 50: die bestbewerteten Serien auf IMDb
- Kategorien (z. B. Anime), Gesehen-Filter, nächste Folge laufender Serien (TVmaze)
- FSK-Freigabe (Deutschland) bei jedem Film und jeder Serie – in Suche, Top 50, Liste und Detailseite
- Streaming-Anbieter (Deutschland) bei jedem Film und jeder Serie: in den Listen die Dienste im Abo oder kostenlos, auf der Detailseite zusätzlich Leihen/Kaufen mit Link zum Anbieter
- Schon geöffnete Titel sind sofort da (Zwischenspeicher) und werden nach 6 Stunden im Hintergrund aufgefrischt
- Aufgeklapptes Foldable, Tablet und Querformat: Liste links, Details rechts
- Datensicherung als JSON (Export/Import)

## Datenquellen
- IMDb-Suchvorschläge (`v3.sg.media-imdb.com`)
- IMDb-GraphQL (`api.graphql.imdb.com`) für Wertungen, Episoden und FSK-Freigaben
- JustWatch (`apis.justwatch.com`, inoffiziell, ohne Key) für Streaming-Anbieter, Zuordnung über die IMDb-ID
- optional OMDb (eigener kostenloser Key in den Einstellungen) als Ersatzquelle

## Build
Jeder Push auf `main` baut per GitHub Actions eine signierte Release-APK (`.github/workflows/build.yml`) und veröffentlicht sie als Release `v1.0.<Lauf-Nr.>`.
