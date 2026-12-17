# Gratia Lyrics Provider API Reference

This document specifies the architecture, HTTP transport contracts, response schemas, parsing pipelines, failure handling, rate-limit behavior, and priority order for Gratia's ten-provider timed-lyrics engine.

- **Pipeline Version:** `2` (`PIPELINE_VERSION = 2`)
- **Selection Strategy:** Word/syllable-synced first across the strict provider priority `1 -> 10`; highest-priority valid line-synced result retained as fallback only if all ten providers finish or time out without usable word/syllable timing. Unsynced plain text never interrupts or satisfies the timed-lyrics chain.
- **Last Live Verification Audit Date:** `2026-12-16`


---

## Global Priority Order & Word-First Resolution Flow

```text
Lookup Start (songId, title, artist, album, durationMs, knownIsrc, videoId)
  │
  ├─► Step 0 (Recording Identity Resolution)
  │     ├─ If `knownIsrc` exists ──► share across BiniLyrics, lrc.red, LyricsPlus
  │     └─ Else (optional bounded pre-lookup via BiniLyrics identify <= 2.5s)
  │           └─ Extracts matched ISRC + shared `lyricsUrl` for BiniLyrics & lrc.red
  │
  ├─► Strict Priority Evaluation Loop (bounded concurrency, NO lower-priority pre-emption):
  │     1. lrc.red                (Word/Syllable or Line TTML)
  │     2. BiniLyrics             (Word/Syllable or Line TTML)
  │     3. BetterLyrics           (Word/Syllable or Line TTML / JSON / LRC)
  │     4. BetterLyrics Portato   (QQ Music QRC karaoke word/line JSON->XML)
  │     5. LyricsPlus             (Word/Syllable JSON across community mirrors)
  │     6. Unison                 (TTML / ELRC / LRC; plain rejected from timed chain)
  │     7. YouTube captions       (Timed cue lines for exact videoId)
  │     8. YouTube Music          (Mobile browse `timedLyricsData` for exact videoId; plain shelf excluded from timed chain)
  │     9. KuGou                  (Line-synced LRC; credits & instrumental notices stripped/rejected)
  │    10. LRCLIB                 (Line-synced `syncedLyrics` ONLY; `plainLyrics` rejected)
  │
  └─► Winner Selection:
        ├─ First valid WORD/SYLLABLE-synced result in `1..10` order ──► WINS IMMEDIATELY
        └─ Otherwise, after all remaining higher/word-capable providers resolve/fail:
              ├─ Highest-priority valid LINE-synced result in `1..10` order ──► WINS
              └─ Otherwise ──► No timed lyrics found (`null`)
```

### Shared HTTP Transport Policy (`LyricsHttp`)

- **User-Agent:** `Gratia/<versionName> (https://github.com/theonlyhussain/gratia)` (sent on all provider calls unless an InnerTube endpoint requires a spoofed YouTube client header alongside or in place of User-Agent).
- **Timeouts:** `3s` TCP connect, `6s` overall HTTP call timeout per request (`LYRICS_TIMEOUT_SECONDS = 6`), matching `LyricsHttp` to prevent slow mirrors from stalling playback.
- **Rate Limits (`429`):** Host-level cooldown tracked per host in memory. When an endpoint returns HTTP `429` with a numeric or HTTP-date `Retry-After` header, subsequent calls to that host are short-circuited (`Skipped: RATE_LIMITED`) until the cooldown elapses (default `60s` when `Retry-After` is absent/unparseable; clamped safely at runtime).
- **Error Handling Summary:**
  - `401` / `404` / `410` -> clean provider miss (not an exception crash), advance to next provider.
  - `429` -> record cooldown from `Retry-After`, treat as miss, advance to next provider.
  - `5xx` (e.g. `500`, `502`, `503`, `530`) / network timeout -> treat as transient miss (failover mirror in LyricsPlus, or next provider in chain). Never cache failures permanently.
  - `200` with empty body, error payload, malformed JSON/XML/TTML, missing timings, or mismatched recording metadata -> rejected as provider miss (`REJECTED_*`), advance to next provider.

---

## 1. lrc.red

1. **Provider name and priority:** `lrc.red` (`lrc_red`), Priority **1** (default #1).
2. **Endpoint / domain:** `https://lrc.red`
3. **API calls required:**
   - **Direct ISRC lookup (1 call):** `GET https://lrc.red/s/{ISRC}.ttml`
   - **Search fallback (2 calls when ISRC unknown or direct lookup 404s):**
     1. `GET https://lrc.red/search.json?q={query}` (and if album/track+artist miss, fall back to alternative normalized query)
     2. Validate best matching candidate (`title`, `artist`, recording modifiers like Live/Remix/Acoustic/Remaster/Sped Up, `duration`), then fetch `GET https://lrc.red/s/{matchedISRC}.ttml`
4. **HTTP method:** `GET`
5. **Query parameters:**
   - `/s/{ISRC}.ttml`: path parameter `{ISRC}` uppercased/normalized. No query parameters.
   - `/search.json`:
     - Required: `q` (search query string built from cleaned track title and artist).
6. **Required headers:**
   - `User-Agent`: `Gratia/<versionName> (https://github.com/theonlyhussain/gratia)`
   - `Accept`: `application/json` (for `/search.json`), `application/ttml+xml, application/xml, text/plain` (or `*/*`, `/s/*.ttml` accepts standard GET headers).
7. **API key required:** No. No API key is shown in the reference implementation or required by the public endpoint.
8. **Authentication / token required:** No. Unauthenticated public HTTPS endpoints.
9. **Exact response structure:**
   - `/search.json`: JSON object containing `"hits"` array (and possibly search metadata), each hit holding `isrc`, `title`, `artist`, `album`, `year`, `duration` (floating-point **seconds**), `cover`, `color`.
   - `/s/{ISRC}.ttml`: Raw TTML XML document (`<tt xmlns="http://www.w3.org/ns/ttml" ... lrc:timing="Word">`). Line timing in `<p begin="..." end="..." ttm:agent="v1">`, syllable/word timing in nested `<span begin="..." end="...">` with `ttm:role="x-bg"` for background vocals and `ttm:role="x-translation"`/`x-roman` skipped/parsed appropriately.
10. **Response fields used:**
    - Search: `hits[].isrc`, `hits[].title`, `hits[].artist`, `hits[].duration` (in seconds, converted via `* 1000.0`).
    - TTML: `<ttm:agent>` (`xml:id`, `type`), `<p>` (`begin`, `end`, `ttm:agent`), `<span>` (`begin`, `end`, `ttm:role`), `ttp:timeBase`/`lrc:timing` or `itunes:timing` attributes, and text nodes (preserving whitespace between spans for syllable-to-word merging).
11. **How parsed:**
    - Search JSON decoded with `kotlinx.serialization`; candidate selected by strict recording validation (`LrcRed.best(...)`: matching title tokens, artist identity, recording qualifier parity for remix/live/acoustic/remaster/sped-up, and duration delta threshold).
    - TTML parsed via `TtmlLyrics.parse(ttml)` (DOM XML parser extracting `begin`/`end` timestamps supporting `HH:MM:SS.fff`, `MM:SS.fff`, and bare floating-point seconds like `"27.395"` -> `27395 ms`). Adjacent spans without intervening whitespace merge into a single `LyricWord` with syllable boundaries preserved.
    - Verified against non-empty parsed sung lines; stored canonical representation uses Enhanced LRC (`<mm:ss.xx>`) or validated TTML lines.
12. **Timing granularity provided:** **Word / Syllable-synced** TTML (`SyncLevel.SYLLABLE` / `Word` when `<span>` timestamps exist), or **Line-synced** TTML (`<p begin="..." end="...">` only).
13. **Error / non-happy-path handling:**
    - `404`: Treated as miss (e.g., unknown ISRC returns HTTP 404); if direct ISRC fails, falls back to `/search.json`; if search fails or has no valid match, moves to next provider.
    - `429`: Honors `Retry-After` cooldown; treated as miss; moves to next provider.
    - `5xx`: Treated as transient miss; moves to next provider.
    - Empty / malformed JSON or malformed TTML (e.g., XML parse error, no `<p>` with valid `begin`): rejected -> miss -> next provider.
    - Wrong recording (mismatched artist, mismatched title, conflicting Remix/Live/Acoustic version, or duration off beyond tolerance): candidate rejected -> miss -> next provider.
14. **Next provider attempted:** **BiniLyrics** (#2). (Note: Within Gratia's bounded-concurrent coordinator, higher/lower providers run without premature cancellation; selection advances to #2 when evaluating winning priority.)
15. **Known limitations & instability:** Search ranking may return remixes or mixed edits above album cuts if queried without ISRC; explicit recording validation is mandatory. Host availability depends on upstream CDN (`lrc.red`).
16. **Reference links:**
    - BitChord `LrcRed.kt`: `https://github.com/kushagrasinghx/BitChord/blob/main/shared/src/jvmSharedMain/kotlin/com/music/bitchord/data/lyrics/LrcRed.kt`
17. **Live verification status:** **Live-tested on `2026-12-16`**.
    - `GET https://lrc.red/search.json?q=Blinding%20Lights%20The%20Weeknd` -> HTTP `200` (`1318 ms`)
    - `GET https://lrc.red/s/USUG11904206.ttml` -> HTTP `200` (`1700 ms`, `application/ttml+xml`)
    - `GET https://lrc.red/s/ZZZNOTFOUND99.ttml` -> HTTP `404` (`811 ms`)

### Request Flow Diagram (`lrc.red`)

```text
Known ISRC?
  ├── YES ─► GET https://lrc.red/s/{ISRC}.ttml ─► 200? ─► Parse TtmlLyrics ─► Word/Line lines
  │                                               └── 404 ─► Fall back to search flow below
  └── NO ──► GET https://lrc.red/search.json?q={title}+{artist}
                 │
                 └─► Validate title + artist + version modifiers + duration
                       │
                       ├─► Valid Hit ISRC ─► GET https://lrc.red/s/{hit.isrc}.ttml ─► TtmlLyrics
                       └─► No Valid Hit   ─► Miss ─► Priority #2 BiniLyrics
```

### Sanitized Fixtures (`lrc.red`)

Search (`GET /search.json?q=Blinding%20Lights%20The%20Weeknd`):
```json
{
  "hits": [
    {
      "isrc": "USUG11904206",
      "title": "Blinding Lights",
      "artist": "The Weeknd",
      "album": "After Hours",
      "year": 2019,
      "duration": 200.046,
      "cover": "https://lrc.red/s/USUG11904206.webp",
      "color": "#542a18"
    }
  ]
}
```

TTML excerpt (`GET /s/USUG11904206.ttml`):
```xml
<tt xmlns="http://www.w3.org/ns/ttml" xmlns:lrc="http://lrc.red/lyric-ttml-internal" xmlns:ttm="http://www.w3.org/ns/ttml#metadata" lrc:timing="Word" xml:lang="en">
  <head><metadata><ttm:agent type="person" xml:id="v1"><ttm:name type="full">Vocal 1</ttm:name></ttm:agent></metadata></head>
  <body dur="3:21.570">
    <div begin="27.395" end="48.621" lrc:songPart="Verse">
      <p begin="27.395" end="28.960" lrc:key="L1" ttm:agent="v1">
        <span begin="27.395" end="27.549">I</span> <span begin="27.549" end="27.740">been</span>
      </p>
    </div>
  </body>
</tt>
```

---

## 2. BiniLyrics

1. **Provider name and priority:** `BiniLyrics` (`binilyrics`), Priority **2**.
2. **Endpoint / domain:** `https://lyrics-api.binimum.org/`
3. **API calls required (2 calls):**
   1. Search / identify recording:
      - By ISRC (preferred when known): `GET https://lyrics-api.binimum.org/?isrc={ISRC}`
      - By metadata: `GET https://lyrics-api.binimum.org/?track={title}&artist={artist}&album={album}&duration={durationSec}`
   2. Document download:
      - Validate hit, extract `hit.lyricsUrl`, and execute `GET {hit.lyricsUrl}` (typically points to `https://lrc.red/s/{ISRC}.ttml` or equivalent TTML host). Shared per lookup via `SharedDocuments` so matching documents are only downloaded once across BiniLyrics and lrc.red.
4. **HTTP method:** `GET`
5. **Query parameters:**
   - Path 1 (ISRC): `isrc` (required when known; title/artist omitted to avoid false conflicts).
   - Path 2 (Metadata):
     - Required: `track`, `artist`
     - Optional: `album`, `duration` (integer **seconds**)
6. **Required headers:**
   - `User-Agent`: `Gratia/<versionName> (https://github.com/theonlyhussain/gratia)`
   - `Accept`: `application/json` (step 1); standard HTTP GET (step 2).
7. **API key required:** No. No API key is shown in the reference implementation.
8. **Authentication / token required:** No.
9. **Exact response structure:**
   - Step 1 JSON:
     - `results`: Array of recording match objects (`track_name`, `artist_name`, `album_name`, `duration` integer seconds, `id`, `isrc`, `lyricsUrl`, `timing_type` `"word"` or `"line"`).
     - `source`: string (e.g. `"HIT-EXACT"`, `"MISS-LRC-RED"`).
     - `total`: integer result count (observed omitted on hits or `0` on miss).
   - Step 2 (`lyricsUrl`): Raw TTML XML document.
10. **Response fields used:**
    - Step 1: `results[].track_name`, `results[].artist_name`, `results[].duration`, `results[].isrc`, `results[].lyricsUrl`, `results[].timing_type`.
    - Step 2: Whole TTML body via `TtmlLyrics.parse(...)`. (`timing_type` is treated as informational; the parsed TTML document is the authority on whether words exist.)
    - Note: Matched `results[].isrc` is also propagated back to the lookup's shared ISRC state (`LyricsRepository`) so `lrc.red` and `LyricsPlus` can query by exact recording ISRC!
11. **How parsed:**
    - Step 1 decoded via `kotlinx.serialization`; search candidates validated by title/artist/version-modifier/duration match (same strict validator rules as `LrcRed`, never trusting unvalidated first hits).
    - Step 2 fetched from `lyricsUrl` (NEVER mistake the Step 1 JSON for lyrics!) and parsed with `TtmlLyrics.parse(ttml)`.
12. **Timing granularity provided:** **Word / Syllable-synced** TTML when `<span begin="..." end="...">` timings are present; otherwise **Line-synced** TTML.
13. **Error / non-happy-path handling:**
    - `200` with `results: []` (`"source":"MISS-LRC-RED"`, `"total":0`) or `404`: Clean miss -> next provider.
    - `429` / `5xx`: Rate-limit cooldown honored on 429; transient miss -> next provider.
    - Malformed JSON or empty/missing `lyricsUrl` or invalid TTML at `lyricsUrl`: rejected -> next provider.
    - Wrong recording in `results`: rejected -> next provider.
14. **Next provider attempted:** **BetterLyrics** (#3).
15. **Known limitations & instability:** Relies on third-party indexer + upstream storage hosts (`lrc.red`); search response returns a URL rather than inline lyrics, introducing a second HTTP hop.
16. **Reference links:**
    - BitChord `BiniLyrics.kt`: `https://github.com/kushagrasinghx/BitChord/blob/main/shared/src/jvmSharedMain/kotlin/com/music/bitchord/data/lyrics/BiniLyrics.kt`
17. **Live verification status:** **Live-tested on `2026-12-16`**.
    - Hit query: HTTP `200` (`1437 ms`) returning ISRC `USUG11904206` and `lyricsUrl: "https://lrc.red/s/USUG11904206.ttml"`.
    - Miss query: HTTP `200` (`1569 ms`) returning `{"results":[],"source":"MISS-LRC-RED","total":0}`.

### Request Flow Diagram (`BiniLyrics`)

```text
GET https://lyrics-api.binimum.org/?isrc={ISRC}  (or ?track=...&artist=...&duration=...)
  │
  ├── results == [] / 404 / no validated hit ──► Miss ──► Priority #3 BetterLyrics
  └── Validated Hit (extracts hit.isrc + hit.lyricsUrl)
        ├── Propagates hit.isrc to repository (shared with lrc.red & LyricsPlus)
        └── GET {hit.lyricsUrl} (deduplicated via SharedDocuments)
              └── Parse TtmlLyrics ──► Word/Line lines (empty/malformed ──► Miss)
```

### Sanitized Fixtures (`BiniLyrics`)

Hit (`GET /?track=Blinding%20Lights&artist=The%20Weeknd&duration=200`):
```json
{
  "results": [
    {
      "album_name": "After Hours",
      "artist_name": "The Weeknd",
      "duration": 200,
      "id": "USUG11904206",
      "isrc": "USUG11904206",
      "lyricsUrl": "https://lrc.red/s/USUG11904206.ttml",
      "timing_type": "word",
      "track_name": "Blinding Lights"
    }
  ]
}
```

Miss (`GET /?track=NonexistentTrackZyx987&artist=NobodyZyx987`):
```json
{
  "results": [],
  "source": "MISS-LRC-RED",
  "total": 0
}
```

---

## 3. BetterLyrics

1. **Provider name and priority:** `BetterLyrics` (`betterlyrics`), Priority **3**.
2. **Endpoint / domain:** `https://lyrics-api.boidu.dev/getLyrics`
3. **API calls required:** 1 call: `GET https://lyrics-api.boidu.dev/getLyrics`
4. **HTTP method:** `GET`
5. **Query parameters:**
   - Required: `s` (song title), `a` (artist name)
   - Optional: `d` (duration in integer **seconds**, if `> 0`), `al` (album title, if non-blank)
6. **Required headers:**
   - `User-Agent`: `Gratia/<versionName> (https://github.com/theonlyhussain/gratia)`
   - `Accept`: `application/json`
7. **API key required:** No. No API key is shown in the reference implementation. (Note: the separate newer Cloudflare BetterLyrics worker is behind Turnstile anti-bot protection and is NOT used; Gratia uses `lyrics-api.boidu.dev` cleanly without bypassing Turnstile.)
8. **Authentication / token required:** No.
9. **Exact response structure:** JSON object with `"ttml"` string (containing Apple Music TTML XML), or in some cases `"lyrics"` / `"lrc"` / raw TTML.
10. **Response fields used:** Root JSON `"ttml"` (and unwrap fallback `"ttmlContent"`, `"lyrics"`, `"lrc"`, `"content"`, `"text"`), parsed as XML TTML (or LRC/ELRC fallback).
11. **How parsed:**
    - Unwrapped cleanly via `ProviderLyrics.parse(body)`: rejects error JSON objects (`isError == true`, `ok == false`, non-empty `error`), extracts inner `"ttml"`/`"lyrics"` string, unescapes XML entities if wrapped, routes `<tt` / TTML namespace strings to `TtmlLyrics.parse(...)`.
    - Validates parsed word/line timestamps are non-negative, ordered, and contain non-blank sung text.
12. **Timing granularity provided:** Primarily **Word / Syllable-synced** TTML; falls back to **Line-synced** if returned document contains only line timestamps.
13. **Error / non-happy-path handling:**
    - `401` / `404`: Observed `401 Unauthorized` live when lyrics are missing! Treated cleanly as provider miss -> move to next provider.
    - `429` / `5xx`: Rate-limit cooldown honored; miss -> next provider.
    - Empty JSON / `{"error": ...}` / malformed TTML / error message strings: rejected -> miss -> next provider.
14. **Next provider attempted:** **BetterLyrics Portato** (#4).
15. **Known limitations & instability:** `lyrics-api.boidu.dev` returns HTTP `401` rather than `404` on misses; no ISRC parameter supported (matches on `s`, `a`, `d`, `al` only).
16. **Reference links:**
    - BitChord `BetterLyrics.kt`: `https://github.com/kushagrasinghx/BitChord/blob/main/shared/src/jvmSharedMain/kotlin/com/music/bitchord/data/lyrics/BetterLyrics.kt`
17. **Live verification status:** **Live-tested on `2026-12-16`**.
    - Hit query: HTTP `200` (`1354 ms`), JSON `{"ttml": "<tt ... itunes:timing=\"Word\" ...>"}` (`25239` bytes).
    - Miss query: HTTP `401` (`1700 ms`).

### Sanitized Fixture (`BetterLyrics`)

```json
{
  "ttml": "<tt xmlns=\"http://www.w3.org/ns/ttml\" xmlns:itunes=\"http://music.apple.com/lyric-ttml-internal\" xmlns:ttm=\"http://www.w3.org/ns/ttml#metadata\" itunes:timing=\"Word\" xml:lang=\"en\"><head><metadata><ttm:agent type=\"person\" xml:id=\"v1\"><ttm:name type=\"full\">Vocal 1</ttm:name></ttm:agent></metadata></head><body><div><p begin=\"27.395\" end=\"28.960\" ttm:agent=\"v1\"><span begin=\"27.395\" end=\"27.549\">I</span> <span begin=\"27.549\" end=\"27.740\">been</span></p></div></body></tt>"
}
```

---

## 4. BetterLyrics Portato

1. **Provider name and priority:** `BetterLyrics Portato` (`betterlyrics_portato`), Priority **4**. (Exact name: **BetterLyrics Portato**.)
2. **Endpoint / domain:** `https://lyrics-api.boidu.dev/qq/getLyrics`
3. **API calls required:** 1 call: `GET https://lyrics-api.boidu.dev/qq/getLyrics`
4. **HTTP method:** `GET`
5. **Query parameters:** Same query contract as BetterLyrics:
   - Required: `s` (song title), `a` (artist name)
   - Optional: `d` (duration in integer **seconds**, if `> 0`), `al` (album title, if non-blank)
6. **Required headers:**
   - `User-Agent`: `Gratia/<versionName> (https://github.com/theonlyhussain/gratia)`
   - `Accept`: `application/json`
7. **API key required:** No. No API key is shown in the reference implementation.
8. **Authentication / token required:** No.
9. **Exact response structure:**
   - JSON object `{"lyrics": "<xml>"}` wrapping a QQ Music `<QrcInfos>` XML document whose `<Lyric_1 LyricType="1" LyricContent="..."/>` attribute carries QRC karaoke text:
     - Header tags: `[ti:...]`, `[ar:...]`, `[al:...]`, `[by:...]`, `[offset:0]`
     - Timed karaoke rows: `[lineStartMs,lineDurationMs]Word1(wordStartMs,wordDurationMs) (spaceStartMs,spaceDurMs)Word2(word2StartMs,word2DurationMs)`
10. **Response fields used:** Root JSON `"lyrics"`, XML `LyricContent` attribute (or raw QRC/TTML/LRC content if unwrapped directly).
11. **How parsed:**
    - Unwrapped via `ProviderLyrics.unwrap(body)` (decoding the outer JSON string `"lyrics"`).
    - Detected and parsed via `KaraokeLrc.parse(...)`:
      - Extracts `LyricContent="..."` and unescapes XML entities (`&quot;`, `&apos;`, `&lt;`, `&gt;`, `&amp;`).
      - Parses each `[lineStartMs,lineDurationMs]body` row with millisecond units directly (`startMs`, `startMs + durationMs`).
      - Supports both suffix QRC runs `text(startMs,durMs)` and prefix runs `(startMs,durMs)text`, merging adjacent unspaced syllables via `wordsFromRuns`.
      - Strips non-lyric QQ/KuGou metadata credits (`Lyrics by：...`, `Composed by：...`, title banner lines) where appropriate and rejects instrumental notices (`纯音乐，请欣赏`).
      - Validates non-negative ordered word/line timestamps; falls back to TTML/EnhancedLRC/LRC if Portato ever serves another format.
12. **Timing granularity provided:** **Word-synced** QQ Music karaoke timings (`SyncLevel.WORD`) when word pairs `(startMs,durMs)` exist; **Line-synced** otherwise.
13. **Error / non-happy-path handling:**
    - `401` / `404`: Observed `401 Unauthorized` live on miss! Treated cleanly as miss -> next provider.
    - `429` / `5xx`: Rate-limit cooldown honored; transient miss -> next provider.
    - Empty `LyricContent`, instrumental-only notice, credit-only output, or malformed XML/QRC -> miss -> next provider.
14. **Next provider attempted:** **LyricsPlus** (#5).
15. **Known limitations & instability:** QQ Music QRC frequently embeds leading title/artist (`Blinding Lights - The Weeknd`) and writer credit lines (`Lyrics by：...`, `Composed by：...`) inside timed `[start,dur]` rows at the top of the file; some tracks only have `Words(lineStart,dur)` or line-level tags, and tracks outside QQ Music return `401`.
16. **Reference links:**
    - BitChord `BetterLyrics.kt` (`portato`) & `ProviderLyrics.kt` (`KaraokeLrc`):
      - `https://github.com/kushagrasinghx/BitChord/blob/main/shared/src/jvmSharedMain/kotlin/com/music/bitchord/data/lyrics/BetterLyrics.kt`
      - `https://github.com/kushagrasinghx/BitChord/blob/main/shared/src/jvmSharedMain/kotlin/com/music/bitchord/data/lyrics/ProviderLyrics.kt`
17. **Live verification status:** **Live-tested on `2026-12-16`**.
    - Hit query: HTTP `200` (`294 ms`), JSON `{"lyrics": "<?xml ...><QrcInfos>...<Lyric_1 LyricType=\"1\" LyricContent=\"...\"/>"}` (`6287` bytes).
    - Miss query: HTTP `401` (`304 ms`).

### Sanitized Fixture (`BetterLyrics Portato`)

```json
{
  "lyrics": "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<QrcInfos>\n<QrcHeadInfo SaveTime=\"201\" Version=\"100\"/>\n<LyricInfo LyricCount=\"1\">\n<Lyric_1 LyricType=\"1\" LyricContent=\"[ti:Blinding Lights]\n[ar:The Weeknd]\n[al:Blinding Lights]\n[by:]\n[offset:0]\n[0,4690]Blinding(0,521) (521,521)Lights(1042,521) (1563,521)-(2084,521) (2605,521)The(3126,521) (3647,521)Weeknd(4168,521)\n[27390,2960]I've(27390,310) (27700,120)been(27820,400) (28220,180)tryna(28400,450) (28850,150)call(29000,1350)\"/>\n</LyricInfo>\n</QrcInfos>"
}
```

---

## 5. LyricsPlus

1. **Provider name and priority:** `LyricsPlus` (`lyricsplus`), Priority **5**.
2. **Endpoints / mirror pool (ordered with `lastGood` atomic affinity):**
   - `https://lyricsplus.prjktla.my.id`
   - `https://lyricsplus.atomix.one`
   - `https://lyricsplus.binimum.org`
   - `https://lyricsplus.prjktla.workers.dev`
   - `https://lyricsplus-seven.vercel.app`
   - `https://lyrics-plus-backend.vercel.app`
3. **API calls required:** 1 logical lookup fanned out/failed-over across mirrors: `GET https://{mirror}/v2/lyrics/get`
4. **HTTP method:** `GET`
5. **Query parameters:**
   - Required: `title`, `artist`
   - Optional: `duration` (integer **seconds**, if `> 0`), `album` (if non-blank), `isrc` (if non-blank — sent alongside title/artist so non-ISRC sub-catalogues still match).
6. **Required headers:**
   - `User-Agent`: `Gratia/<versionName> (https://github.com/theonlyhussain/gratia)`
   - `Accept`: `application/json`
7. **API key required:** No. No API key is shown in the reference implementation.
8. **Authentication / token required:** No.
9. **Exact response structure:** JSON object:
   - `type`: `"Word"` or `"Line"` (also observed `"Word"` with `KpoeTools` header)
   - `metadata`: `{ "source": "...", "sourceUrl": "...", "title": "...", "artist": "...", "album": "...", "duration": <sec>, "agents": { "v1": { "type": "person", "alias": "v1" } } }`
   - `lyrics`: array of line objects `{ "time": <ms>, "duration": <ms>, "text": "...", "syllabus": [{ "time": <ms>, "duration": <ms>, "text": "..." }], "element": { "singer": "v1" } or ["opposite"] }`
10. **Response fields used:** `metadata` (`title`, `artist`, `duration`, `agents`), `lyrics[].time`, `lyrics[].duration`, `lyrics[].text`, `lyrics[].syllabus[]` (`time`, `duration`, `text`), `lyrics[].element`.
11. **How parsed:**
    - Preserves Gratia's existing verified `LyricsPlus.parseAndNormalize` / `parseResponseLines`: validates metadata match (title/artist/duration) before accepting, merges `syllabus` entries using `SyllableRuns` with explicit spacing (`spacingIsExplicit = true`) where timestamps remain explicitly in **milliseconds** (`25000` stays `25000 ms`), preserves `agent` alignment and background vocals, and converts parsed `LyricLine`s to canonical Enhanced LRC/LRC (`toEnhancedLrc()` / `toLrc()`) — NEVER storing raw JSON!
    - Preserves mirror failover: if `lastGood` fails, returns empty/error/unparseable JSON, or fails validation even on HTTP 200, remaining mirrors are tried sequentially until a valid non-empty normalized result succeeds (which becomes the new `lastGood`).
12. **Timing granularity provided:** **Syllable / Word-synced** (`SyncLevel.SYLLABLE` when `syllabus` is non-empty; **Line-synced** if only line `time` + `duration` are present).
13. **Error / non-happy-path handling:**
    - Single mirror HTTP `402`/`404`/`429`/`5xx`/TLS error/empty or malformed JSON -> mirror skipped, immediately fails over to next mirror.
    - All mirrors fail -> provider miss -> next provider in chain.
    - HTTP `200` returning `{}` or invalid/mismatched metadata or raw error message -> rejected by validation, tries next mirror before counting as provider miss.
14. **Next provider attempted:** **Unison** (#6).
15. **Known limitations & instability:** Volunteer mirror hosting is highly volatile (free-tier payment limits `402`, Cloudflare `530`, TLS certificate errors). Keeping `lastGood` atomic cache + full mirror failover mitigates dead mirrors without breaking lookup.
16. **Reference links:**
    - BitChord `LyricsPlus.kt`: `https://github.com/kushagrasinghx/BitChord/blob/main/shared/src/jvmSharedMain/kotlin/com/music/bitchord/data/lyrics/LyricsPlus.kt`
17. **Live verification status:** **Live-tested on `2026-12-16`**.
    - `lyricsplus.binimum.org`: HTTP `200` (`2016 ms`, valid Word JSON payload).
    - `lyricsplus.prjktla.my.id`: HTTP `530` (`989 ms`).
    - `lyricsplus.atomix.one`: TLS handshake failure (`313 ms`).
    - `lyricsplus.prjktla.workers.dev`: HTTP `404` (`879 ms`).
    - `lyricsplus-seven.vercel.app`: HTTP `402` (`439 ms`).
    - `lyrics-plus-backend.vercel.app`: HTTP `402` (`262 ms`).

### Sanitized Fixture (`LyricsPlus`)

```json
{
  "type": "Word",
  "metadata": {
    "source": "Apple",
    "title": "Blinding Lights",
    "artist": "The Weeknd",
    "album": "After Hours",
    "agents": { "v1": { "type": "person", "alias": "v1" } }
  },
  "lyrics": [
    {
      "time": 27395,
      "duration": 1565,
      "text": "I been tryna call",
      "syllabus": [
        { "time": 27395, "duration": 154, "text": "I " },
        { "time": 27549, "duration": 191, "text": "been " },
        { "time": 27740, "duration": 420, "text": "tryna " },
        { "time": 28160, "duration": 800, "text": "call" }
      ],
      "element": { "singer": "v1" }
    }
  ]
}
```

---

## 6. Unison

1. **Provider name and priority:** `Unison` (`unison`), Priority **6**.
2. **Endpoint / domain:** `https://unison.boidu.dev/lyrics`
3. **API calls required:** 1 call: `GET https://unison.boidu.dev/lyrics`
4. **HTTP method:** `GET`
5. **Query parameters:**
   - Required: `song`, `artist`
   - Optional: `album` (if non-blank), `duration` (integer **seconds**, if `> 0`)
6. **Required headers:**
   - `User-Agent`: `Gratia/<versionName> (https://github.com/theonlyhussain/gratia)`
   - `Accept`: `application/json`
7. **API key required:** No. No API key is shown in the reference implementation.
8. **Authentication / token required:** No.
9. **Exact response structure:**
   ```json
   {
     "success": true,
     "data": {
       "id": 19301,
       "videoId": "...",
       "song": "...",
       "artist": "...",
       "album": "...",
       "lyrics": "...",
       "format": "ttml | lrc | ...",
       "syncType": "richsync | wordsync | linesync | plain",
       "score": 1,
       "voteCount": 1,
       "confidence": "low",
       "matchedBy": "song_artist"
     }
   }
   ```
10. **Response fields used:** `success`, `data.song`, `data.artist`, `data.lyrics`, `data.format`, `data.syncType`, `data.videoId`.
11. **How parsed:**
    - Verify `success == true` and `data.lyrics` non-blank.
    - Validate `data.song` and `data.artist` (where populated) match the requested track and do not introduce conflicting version modifiers (e.g., Remix/Live mismatch).
    - Select parser based on `data.format` & content:
      - If `syncType.equals("plain", ignoreCase = true)` -> reject from timed chain (`plain` text is NOT valid word-synced or line-synced!).
      - If `format.equals("ttml", ignoreCase = true)` or content contains `<tt` -> parse with `TtmlLyrics.parse(...)`.
      - Otherwise try `EnhancedLrc.parse(...)` (or `KaraokeLrc` if QRC/YRC), falling back to `LrcLib.parseLrc(...)` for ordinary LRC.
    - Classify resulting sync level strictly by **actual parsed `LyricLine` data** (`lines.any { it.isWordSynced }` -> word/syllable; `lines.any { it.startMs > 0 }` or timed stamps -> line; otherwise unsynced and rejected from timed chain!).
12. **Timing granularity provided:** **Word/Syllable-synced**, **Line-synced**, or **Plain** depending on the community contribution. Never assume `richsync`/`wordsync` unless parsed lines actually contain word timings.
13. **Error / non-happy-path handling:**
    - `404` / `success == false` / `data == null` -> miss -> next provider.
    - `429` / `5xx` -> cooldown/miss -> next provider.
    - `syncType == "plain"` or zero timed lines -> rejected as timed miss -> continue chain cleanly.
    - Malformed JSON / malformed TTML -> miss -> next provider.
14. **Next provider attempted:** **YouTube captions** (#7).
15. **Known limitations & instability:** Community-uploaded entries; sparse coverage outside popular tracks and low confidence/vote counts on fresh uploads. Must inspect actual parsed lines rather than trusting `syncType` flags blindly.
16. **Reference links:**
    - BitChord `Unison.kt`: `https://github.com/kushagrasinghx/BitChord/blob/main/shared/src/jvmSharedMain/kotlin/com/music/bitchord/data/lyrics/Unison.kt`
17. **Live verification status:** **Live-tested on `2026-12-16`**.
    - Hit query: HTTP `200` (`1133 ms`), `success: true`, `format: "ttml"`, `syncType: "richsync"`, valid `<tt>` word-timed XML (`16893` bytes).
    - Miss query: HTTP `404` (`416 ms`).

### Sanitized Fixture (`Unison`)

```json
{
  "success": true,
  "data": {
    "id": 19301,
    "videoId": "J7p4bzqLvCw",
    "song": "Blinding Lights",
    "artist": "The Weeknd",
    "album": "Blinding Lights",
    "format": "ttml",
    "syncType": "richsync",
    "matchedBy": "song_artist",
    "lyrics": "<tt xmlns=\"http://www.w3.org/ns/ttml\" itunes:timing=\"Word\">...</tt>"
  }
}
```

---

## 7. YouTube captions

1. **Provider name and priority:** `YouTube captions` (`youtube_captions`), Priority **7**.
2. **Endpoint / domain:** `https://music.youtube.com/youtubei/v1/get_transcript` (internal YouTube InnerTube RPC; also mirrors `www.youtube.com/youtubei/v1/get_transcript`). Uses exact `videoId` of the playing track (`song.providerTrackId` / 11-character YouTube video ID `[A-Za-z0-9_-]{11}`).
3. **API calls required:** 1 call: `POST https://music.youtube.com/youtubei/v1/get_transcript?prettyPrint=false` (optionally pre-warming `visitorData` if needed via existing Gratia `Innertube`). Only invoked for valid 11-char YouTube `videoId`s.
4. **HTTP method:** `POST`
5. **Query parameters:** `prettyPrint=false` (plus `hl` / client params per `Innertube` request contract).
6. **Required headers:** Standard YouTube InnerTube headers already managed by `Innertube`:
   - `Content-Type: application/json`
   - `X-Origin: https://music.youtube.com`
   - `Origin: https://music.youtube.com`
   - `Referer: https://music.youtube.com/`
   - `X-YouTube-Client-Name: 67` (`WEB_REMIX`)
   - `X-YouTube-Client-Version: <webRemixVersion>`
   - `X-Goog-Visitor-Id` (when visitorData is present)
   - Request JSON body includes `context.client` (`clientName: "WEB_REMIX"`, `clientVersion`, `hl`, `gl`) and `params` = Base64-encoded protobuf `[0x0A, videoId.length] + UTF8(videoId)`.
7. **API key required:** No YouTube Data API v3 key is required or used.
8. **Authentication / token required:** No user account or API secret required in code; however YouTube's server-side anti-abuse / client-precondition checks can reject anonymous server requests if PoToken/session constraints are enforced.
9. **Exact response structure:** InnerTube JSON tree containing `actions[].updateEngagementPanelAction.content.transcriptRenderer.content.transcriptSearchPanelRenderer.body.transcriptSegmentListRenderer.initialSegments[]` with nested `transcriptCueRenderer` objects (`startOffsetMs`, `durationMs`, `cue.simpleText` or `cue.runs[].text`). Note: **Never** log or embed cookies or visitor tokens.
10. **Response fields used:** Depth-first search for all `transcriptCueRenderer` objects -> `startOffsetMs` (millisecond offset string/long), optional `durationMs`, and `cue` (`text` / `simpleText` / `runs`).
11. **How parsed:** Extracts every `transcriptCueRenderer` with valid non-negative `startOffsetMs` and non-blank text (trimming standalone music glyph noise `♪`), sorts ascending by `startOffsetMs`, preserves exact endMs when `durationMs > 0` (`startOffsetMs + durationMs`), emits **line-synced** LRC/lines (`SyncLevel.LINE`).
12. **Timing granularity provided:** **Line-synced captions only** (`SyncLevel.LINE`), never claimed as word-synced. Matched strictly to the exact `videoId`.
13. **Error / non-happy-path handling:**
    - Non-YouTube tracks (invalid/missing 11-char `videoId`): cleanly skipped (`SKIPPED: NO_VIDEO_ID`).
    - HTTP `400` (`FAILED_PRECONDITION`), `403`, `404`, `429`, `5xx`, or empty `transcriptCueRenderer` list: clean miss -> move to YouTube Music (#8).
14. **Next provider attempted:** **YouTube Music** (#8).
15. **Known limitations & instability:** Internal, undocumented InnerTube endpoint. Live unauthenticated testing on `2026-12-16` returned **HTTP 400 `FAILED_PRECONDITION`** on both `music.youtube.com` (`WEB_REMIX`) and `www.youtube.com` (`WEB`) even with fresh `VISITOR_DATA` and watch-page `getTranscriptEndpoint.params`. Additionally, many music videos/audio tracks do not publish CC transcripts, and uploader CC may include non-lyric descriptions like `[Applause]`. Always verify parser paths via captured fixture tests.
16. **Reference links:**
    - BitChord `YouTubeLyrics.kt`: `https://github.com/kushagrasinghx/BitChord/blob/main/shared/src/jvmSharedMain/kotlin/com/music/bitchord/data/lyrics/YouTubeLyrics.kt`
    - BitChord `Innertube.kt` (`transcript`): `https://github.com/kushagrasinghx/BitChord/blob/main/shared/src/jvmSharedMain/kotlin/com/music/bitchord/data/innertube/Innertube.kt`
17. **Live verification status:** **Live-tested on `2026-12-16` -> UNVERIFIED UPSTREAM PAYLOAD ON LIVE CALL** (all tested requests returned HTTP `400 FAILED_PRECONDITION`; cue parsing is verified via fixture unit tests matching the documented `transcriptCueRenderer` schema).

### Sanitized Response Fixture (`YouTube captions` schema)

```json
{
  "actions": [
    {
      "updateEngagementPanelAction": {
        "content": {
          "transcriptRenderer": {
            "content": {
              "transcriptSearchPanelRenderer": {
                "body": {
                  "transcriptSegmentListRenderer": {
                    "initialSegments": [
                      {
                        "transcriptSegmentRenderer": {
                          "startMs": "27390",
                          "endMs": "30180",
                          "snippet": { "runs": [{ "text": "I been tryna call" }] },
                          "cueGroup": {
                            "transcriptCueGroupRenderer": {
                              "cues": [
                                {
                                  "transcriptCueRenderer": {
                                    "cue": { "simpleText": "I been tryna call" },
                                    "startOffsetMs": "27390",
                                    "durationMs": "2790"
                                  }
                                }
                              ]
                            }
                          }
                        }
                      }
                    ]
                  }
                }
              }
            }
          }
        }
      }
    }
  ]
}
```

---

## 8. YouTube Music

1. **Provider name and priority:** `YouTube Music` (`youtube_music`), Priority **8**.
2. **Endpoint / domain:**
   - `https://music.youtube.com/youtubei/v1/next` (`WEB_REMIX`)
   - `https://music.youtube.com/youtubei/v1/browse` (`ANDROID_MUSIC` for timed lyrics, `WEB_REMIX` fallback for plain description shelf)
3. **API calls required (2–3 calls):**
   1. `POST /youtubei/v1/next` (`WEB_REMIX`) with `{"videoId": "{videoId}", "isAudioOnly": true}` to locate the `Lyrics` `tabRenderer` and its `browseEndpoint` (`browseId` e.g. `MPLYt...`, optional `params`).
   2. `POST /youtubei/v1/browse` (`ANDROID_MUSIC`, client ID `21`, clientVersion `7.21.50`, anonymous without account cookies) with `browseId` & `params` to retrieve `timedLyricsData`.
   3. Optional plain-text fallback (`musicDescriptionShelfRenderer`) — **explicitly flagged as unsynced (`PLAIN`), therefore excluded from Gratia's timed-lyrics fallback chain**, and only usable if a caller explicitly asks for plain lyrics outside the timed chain.
4. **HTTP method:** `POST`
5. **Query parameters:** `prettyPrint=false` (plus `hl`).
6. **Required headers:**
   - Step 1 (`WEB_REMIX`): `X-Origin: https://music.youtube.com`, `Origin: https://music.youtube.com`, `X-YouTube-Client-Name: 67`, `X-YouTube-Client-Version: <webRemixVersion>`, `Content-Type: application/json`.
   - Step 2 (`ANDROID_MUSIC`, **anonymous — NO user Cookies/Authorization**): `X-Origin: https://music.youtube.com`, `Origin: https://music.youtube.com`, `X-YouTube-Client-Name: 21`, `X-YouTube-Client-Version: 7.21.50`, `Content-Type: application/json`.
7. **API key required:** No public developer API key required.
8. **Authentication / token required:** No (and `ANDROID_MUSIC` `browseMobile` MUST NOT carry web session cookies alongside mobile client context).
9. **Exact response structure:**
   - Step 1 (`next`): `contents.singleColumnMusicWatchNextResultsRenderer.tabbedRenderer.watchNextTabbedResultsRenderer.tabs[]` containing `tabRenderer` with title `"Lyrics"` and `endpoint.browseEndpoint.browseId` (prefixed `MPLYt...`).
   - Step 2 (`browse` mobile): `contents.elementRenderer.newElement.type.componentType.model.timedLyricsModel.lyricsData.timedLyricsData[]`, each element containing `lyricLine` (String) and `cueRange` (`startTimeMilliseconds`, `endTimeMilliseconds` as string or number).
10. **Response fields used:** `tabRenderer` -> `browseEndpoint.browseId` / `params`; `timedLyricsData[].lyricLine`, `cueRange.startTimeMilliseconds`, `cueRange.endTimeMilliseconds`.
11. **How parsed:**
    - Only executed when `videoId` matches strict 11-char YouTube ID `[A-Za-z0-9_-]{11}` (no fuzzy title search).
    - `timedLyricsData` items parsed with millisecond timestamps (`startTimeMilliseconds`, optional `endTimeMilliseconds`), blank lines filtered, sorted ascending -> `LyricLine(startMs, text, endMs)` -> formatted to canonical LRC (`SyncLevel.LINE`). Note rows containing only `"♪"` become instrumental break markers / preserved gaps where appropriate rather than sung words.
    - If `ANDROID_MUSIC` only returns `musicDescriptionShelfRenderer` (no `timedLyricsData`), it is plain untimed text (`PLAIN`), NOT returned as timed lyrics in the 10-provider timed chain.
12. **Timing granularity provided:** **Line-synced** (`timedLyricsData`) when provided by `ANDROID_MUSIC`; plain untimed (`musicDescriptionShelfRenderer`) on tracks without synced lyrics (rejected for timed chain).
13. **Error / non-happy-path handling:**
    - Non-YouTube `videoId` -> skipped (`SKIPPED: NO_VIDEO_ID`).
    - No Lyrics tab or missing `browseId` or HTTP `4xx`/`5xx` -> miss -> next provider (#9 KuGou).
    - Response contains only `musicDescriptionShelfRenderer` (no `timedLyricsData`) -> rejected for timed chain -> next provider (#9 KuGou).
14. **Next provider attempted:** **KuGou** (#9).
15. **Known limitations & instability:** Mobile client `ANDROID_MUSIC` (`clientId = 21`, `version = 7.21.50`) is specifically required to receive `timedLyricsModel`; `WEB_REMIX` returns plain text only. Not every YouTube Music track has timed lyrics.
16. **Reference links:**
    - BitChord `YouTubeLyrics.kt` (`YouTubeMusicLyrics`) & `YouTubeMusicLyricsTest.kt`: `https://github.com/kushagrasinghx/BitChord/blob/main/shared/src/jvmSharedMain/kotlin/com/music/bitchord/data/lyrics/YouTubeLyrics.kt`
    - BitChord `Innertube.kt` (`browseMobile`): `https://github.com/kushagrasinghx/BitChord/blob/main/shared/src/jvmSharedMain/kotlin/com/music/bitchord/data/innertube/Innertube.kt`
17. **Live verification status:** **Live-tested on `2026-12-16`**.
    - `next` (`J7p4bzqLvCw`): HTTP `200` (`469 ms`) returned `browseId: "MPLYt_4U7yfKKFZLv-1"`.
    - `browse` (`ANDROID_MUSIC 7.21.50`): HTTP `200` (`4717 ms`) returned valid `timedLyricsData` array.

### Request Flow Diagram (`YouTube Music`)

```text
Playing videoId matches [A-Za-z0-9_-]{11}?
  ├── NO ──► Skip (not a YouTube video)
  └── YES ─► POST /youtubei/v1/next (WEB_REMIX) ─► find "Lyrics" tab browseEndpoint.browseId
               └── POST /youtubei/v1/browse (ANDROID_MUSIC 7.21.50 anonymous)
                     ├─► timedLyricsData present ──► Parse line-synced (ms) ──► LINE-SYNCED RESULT
                     └─► plain shelf only / none ─► Reject from timed chain ─► Priority #9 KuGou
```

### Sanitized Fixture (`YouTube Music` mobile browse)

*(Sanitized: `visitorData` and tracking parameters omitted.)*
```json
{
  "contents": {
    "elementRenderer": {
      "newElement": {
        "type": {
          "componentType": {
            "model": {
              "timedLyricsModel": {
                "lyricsData": {
                  "timedLyricsData": [
                    {
                      "lyricLine": "I've been tryna call",
                      "cueRange": {
                        "startTimeMilliseconds": "27370",
                        "endTimeMilliseconds": "30200",
                        "metadata": { "id": "3" }
                      }
                    }
                  ]
                }
              }
            }
          }
        }
      }
    }
  }
}
```

---

## 9. KuGou

1. **Provider name and priority:** `KuGou` (`kugou`), Priority **9**.
2. **Endpoints / domains:**
   - Song search: `https://mobileservice.kugou.com/api/v3/search/song`
   - Lyrics search: `https://lyrics.kugou.com/search`
   - Lyrics download: `https://lyrics.kugou.com/download`
3. **API calls required (3 sequential calls + 1 fallback search):**
   1. `GET https://mobileservice.kugou.com/api/v3/search/song?version=9108&plat=0&pagesize=8&showtype=0&keyword={title - artist}` -> returns matching songs with `hash` & `duration` (seconds). Filter within `DURATION_TOLERANCE_SECONDS` (`8s`), sort closest duration first.
   2. `GET https://lyrics.kugou.com/search?ver=1&man=yes&client=pc&hash={hash}` (or if hash search yields no candidate, fallback search by `keyword={keyword}&duration={durationMs}`).
   3. `GET https://lyrics.kugou.com/download?fmt=lrc&charset=utf8&client=pc&ver=1&id={candidate.id}&accesskey={candidate.accesskey}` -> returns Base64-encoded LRC inside JSON `"content"`.
4. **HTTP method:** `GET`
5. **Query parameters:**
   - Step 1: `version=9108`, `plat=0`, `pagesize=8`, `showtype=0`, `keyword` (cleaned `title - artist`).
   - Step 2: `ver=1`, `man=yes`, `client=pc`, plus `hash` (preferred) OR `keyword` + `duration` (in **milliseconds**!).
   - Step 3: `fmt=lrc`, `charset=utf8`, `client=pc`, `ver=1`, `id`, `accesskey`.
6. **Required headers:**
   - `User-Agent`: `Gratia/<versionName> (https://github.com/theonlyhussain/gratia)`
   - `Accept`: `application/json` (note KuGou returns `Content-Type: text/html; charset=utf-8` even for JSON bodies — decode body as JSON regardless of `Content-Type` header).
7. **API key required:** No.
8. **Authentication / token required:** No user authentication; candidate `accesskey` returned in Step 2 is passed to Step 3.
9. **Exact response structure:**
   - Step 1: `{"status": 1, "errcode": 0, "data": {"info": [{"hash": "...", "duration": 200, "songname": "...", "singername": "...", "album_name": "..."}]}}` (`duration` in **seconds**).
   - Step 2: `{"candidates": [{"id": "...", "accesskey": "...", "duration": 200097, "song": "...", "singer": "...", "score": 60}]}` (`duration` in **milliseconds**!).
   - Step 3: `{"content": "<Base64 UTF-8 LRC>"}`.
10. **Response fields used:** `data.info[].hash`, `data.info[].duration`, `data.info[].songname`, `candidates[].id`, `candidates[].accesskey`, `candidates[].duration`, `candidates[].song`, `candidates[].singer`, `content`.
11. **How parsed:**
    - Candidate songs checked against title/artist/version-modifier parity and duration tolerance (`<= 8s` vs track duration).
    - `candidates` validated against duration and identity before selecting best candidate.
    - Step 3 `content` Base64-decoded as UTF-8.
    - Leading/trailing credit lines (e.g., `Lyrics by：...`, `Composed by：...`, `词：...`, `曲：...`) stripped via `stripCredits()`.
    - Instrumental placeholder notices (`纯音乐，请欣赏`) rejected cleanly so KuGou never sings an instrumental notice.
    - Remaining LRC parsed via standard `[mm:ss.xx]` LRC parser -> canonical line-synced lines (`SyncLevel.LINE`).
12. **Timing granularity provided:** **Line-synced** (`fmt=lrc`), `SyncLevel.LINE`.
13. **Error / non-happy-path handling:**
    - `404` / `429` / `5xx` / empty `info` / empty `candidates` / invalid Base64 / credit-only or instrumental-notice file -> treated as miss -> advance to LRCLIB (#10).
14. **Next provider attempted:** **LRCLIB** (#10).
15. **Known limitations & instability:** `mobileservice.kugou.com` returns JSON labeled `Content-Type: text/html`; Base64 LRC routinely embeds header credits with `[00:00.00]` / `[00:01.75]` timestamps and Chinese instrumental placeholders; occasional regional latency/filtering outside Asia.
16. **Reference links:**
    - BitChord `KuGou.kt`: `https://github.com/kushagrasinghx/BitChord/blob/main/shared/src/jvmSharedMain/kotlin/com/music/bitchord/data/lyrics/KuGou.kt`
17. **Live verification status:** **Live-tested on `2026-12-16`**.
    - Step 1 (`search/song`): HTTP `200` (`1030 ms`, 343 total hits).
    - Step 2 (`lyrics/search` by hash): HTTP `200` (`2039 ms`, 20 candidates).
    - Step 3 (`lyrics/download`): HTTP `200` (`595 ms`), valid Base64 LRC (`2092` chars decoded).

### Request Flow Diagram (`KuGou`)

```text
GET mobileservice.kugou.com/api/v3/search/song?keyword=...
  ├─► Filter hits by title/artist/version & |dur - expected| <= 8s (sort closest)
  │     └── For each hash: GET lyrics.kugou.com/search?hash=...
  └── (If no hash hit) GET lyrics.kugou.com/search?keyword=...&duration={ms}
        │
        └─► Best candidate(id, accesskey)
              └── GET lyrics.kugou.com/download?fmt=lrc&id=...&accesskey=...
                    └── Base64 decode -> stripCredits() -> reject instrumental -> Parse LRC
```

### Sanitized Fixtures (`KuGou`)

Step 2 (`GET https://lyrics.kugou.com/search?ver=1&man=yes&client=pc&hash=...`):
```json
{
  "candidates": [
    {
      "id": "821332897",
      "accesskey": "<REDACTED_ACCESS_KEY>",
      "duration": 200097,
      "song": "Blinding Lights",
      "singer": "The Weeknd",
      "score": 60
    }
  ]
}
```

Step 3 decoded excerpt (`GET https://lyrics.kugou.com/download?...`):
```lrc
[00:01.75]Lyrics by：Max Martin/Oscar Holter/Abel "The Weeknd" Tesfaye
[00:27.39]I've been tryna call
```

---

## 10. LRCLIB

1. **Provider name and priority:** `LRCLIB` (`lrclib`), Priority **10 (FINAL fallback)**.
2. **Endpoint / domain:** `https://lrclib.net/api`
3. **API calls required (1–2 calls):**
   1. Exact match lookup: `GET https://lrclib.net/api/get`
   2. Search fallback (only when `/api/get` returns 404 or unusable/missing `syncedLyrics`): `GET https://lrclib.net/api/search`
4. **HTTP method:** `GET`
5. **Query parameters:**
   - `/api/get`:
     - Required: `track_name`, `artist_name`, `duration` (integer **seconds**, when `> 0`)
     - Optional: `album_name` (if non-blank)
   - `/api/search`:
     - `track_name` & `artist_name` (or fallback `q` query when cleaned title+artist needed).
6. **Required headers:**
   - `User-Agent`: **`Gratia/<versionName> (https://github.com/theonlyhussain/gratia)`** (explicitly documented by LRCLIB API guidelines).
   - `Accept`: `application/json`
7. **API key required:** No. Ordinary public read access (`/api/get`, `/api/search`) does not require an API key, and no LRCLIB key is embedded in the Android client.
8. **Authentication / token required:** No.
9. **Exact response structure:**
   - `/api/get`: Single JSON object `{ "id": ..., "trackName": "...", "artistName": "...", "albumName": "...", "duration": 200.0, "instrumental": false, "plainLyrics": "...", "syncedLyrics": "[mm:ss.xx] ...", ... }`.
   - `/api/search`: JSON array of those objects.
10. **Response fields used:** `id`, `trackName`, `artistName`, `albumName`, `duration` (**seconds** as float/double), `instrumental`, `syncedLyrics`.
    - **`plainLyrics` is IGNORED / REJECTED** in Gratia's timed-lyrics chain! Only non-blank, valid LRC in `syncedLyrics` is accepted.
11. **How parsed:**
    - Reject if `instrumental == true`.
    - Validate recording match (`trackName`, `artistName`, version-modifier parity such as Remix/Live/Acoustic/Remastered, and duration difference within tolerance; `/api/search` picks highest-scoring valid match closest to duration, never blindly taking `hits[0]`).
    - Reject if `syncedLyrics` is null/blank (even when `plainLyrics` is non-blank!).
    - Parse `syncedLyrics` using standard LRC parser (`LrcLib.parseLrc` / `EnhancedLrc` if enhanced stamps appear, though LRCLIB is classified as line-synced fallback `SyncLevel.LINE` unless verified valid word stamps exist).
12. **Timing granularity provided:** **Line-synced** (`[mm:ss.xx]` LRC via `syncedLyrics`). (`plainLyrics` is excluded from timed lookup.)
13. **Error / non-happy-path handling:**
    - `404`: Clean miss -> if `/api/get` 404s, falls back to `/api/search`; if `/api/search` yields no synced valid match, returns `null` (chain ends cleanly with "no timed lyrics found").
    - `429`: Reads HTTP `Retry-After` response header (`delta-seconds` or HTTP-date), installs per-host cooldown in `LyricsHttp`, skips further `lrclib.net` calls until `Retry-After` expires, and returns miss cleanly without crashing.
    - `5xx` / timeout / malformed JSON / empty or instrumental response -> returns `null` cleanly.
14. **Next provider attempted:** **None** (LRCLIB is provider #10, final provider in the chain; falls back to earlier saved highest-priority line-synced result if one exists, otherwise reports no timed lyrics found).
15. **Known limitations & instability:** No word-level timings in standard `syncedLyrics`; public community server enforces rate limits (`429` + `Retry-After`) and requires descriptive `User-Agent`. Search results frequently mix remixes, acoustic covers, and album edits of similarly named tracks, requiring strict candidate validation.
16. **Reference links:**
    - LRCLIB Official Documentation: `https://lrclib.net/docs`
    - BitChord `LrcLib.kt`: `https://github.com/kushagrasinghx/BitChord/blob/main/shared/src/jvmSharedMain/kotlin/com/music/bitchord/data/lyrics/LrcLib.kt`
17. **Live verification status:** **Live-tested on `2026-12-16`**.
    - Exact lookup (`/api/get`): HTTP `200` (`904 ms`), valid `syncedLyrics` (`[00:27.39]I been tryna call ...`), `duration: 200.0`.
    - Search (`/api/search`): HTTP `200` (`905 ms`), JSON array of candidate recordings.
    - Miss lookup (`/api/get` unknown track): HTTP `404` (`304 ms`).

### Request Flow Diagram (`LRCLIB`)

```text
GET https://lrclib.net/api/get?track_name=...&artist_name=...&album_name=...&duration={sec}
  ├─► 429? ─► Record Retry-After cooldown for lrclib.net ─► Return null
  ├─► 200 with valid recording + non-blank syncedLyrics ─► Parse LRC (LINE-SYNCED)
  └─► 404 / plain-only / mismatch
        └── GET https://lrclib.net/api/search?track_name=...&artist_name=...
              └── Filter (not instrumental + valid recording + non-blank syncedLyrics)
                    ├── Valid match ─► Closest duration ─► Parse LRC (LINE-SYNCED)
                    └── None / only plainLyrics ─► Return null (chain exhausted)
```

### Sanitized Fixture (`LRCLIB`)

```json
{
  "id": 390,
  "name": "Blinding Lights",
  "trackName": "Blinding Lights",
  "artistName": "The Weeknd",
  "albumName": "After Hours",
  "duration": 200.0,
  "instrumental": false,
  "plainLyrics": "I been tryna call...",
  "syncedLyrics": "[00:27.39]I been tryna call \n[00:30.18]I've been on my own for long enough"
}
```

---

## Revision History

| Date | Pipeline | Notes |
|---|---|---|
| `2026-12-16` | `v2` | Initial complete specification covering all 10 providers in strict priority order, live verification probes, sanitized fixtures, and word-first fallback rules. |
