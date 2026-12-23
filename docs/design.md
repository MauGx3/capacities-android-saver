# Share to Capacities: MVP design (approved 2026-12-23)

Android share target. Share a link from any app, stay where you were, and get a Capacities
Weblink with the readable page text in its notes.

## Behaviour
1. Share sheet target (ACTION_SEND text/plain). Extract the first http(s) URL from the text. Show a short "Saving" toast and finish at once. No other taps.
2. Background job: download the page, extract title, author, date, description and body as Markdown.
3. Create one Weblink in the user's space with the text in its notes.
4. Notification: saved (tap opens https://app.capacities.io/{spaceId}/{objectId}) or failed (Retry).

Rules
- A link is never lost: persisted before anything else, queued while offline, retried with backoff. A retry never creates a second copy.
- A page that cannot be read is still saved as a plain link, marked "link only".
- Re-sharing a link already saved by this app asks first (notification with "Save again").
- Notes are cut at 200,000 characters with a line saying so.

One screen: Capacities token (paste, test), Firecrawl settings, recent saves with status,
theme: system / light / dark.

## Reading pages
- Default: on the phone. OkHttp download, then Defuddle (full bundle, Markdown output, `useAsync: false`)
  in a hidden WebView over the downloaded HTML. Page scripts must not run, the WebView must not
  load subresources, and no JavaScript bridge may be reachable by page content.
- Alternative for harder sites: Firecrawl `POST https://api.firecrawl.dev/v2/scrape`
  `{"url":..,"formats":["markdown"],"onlyMainContent":true}`, `Authorization: Bearer fc-...`,
  response `data.markdown`, `data.metadata.{title,description}`.
  - Off until the user enters a Firecrawl key. Setting "Use Firecrawl when the phone cannot read a page"
    (default on once a key exists). Used when local reading fails or yields very little text
    (under about 150 words). Per-save action "Retry with Firecrawl" for link-only saves
    (updates that same object by appending blocks, never creating a second one).
  - Never send localhost, private-network or credential-bearing URLs to Firecrawl.
  - The recent list shows which reader produced each save.

## Capacities API v1 (https://developers.capacities.io/api/reference)
- Base https://api.capacities.io, `Authorization: Bearer cap-api-...` (personal token, one space).
- `GET /space` returns id and title (token test, object links).
- `POST /object/url` body `{"url", "properties":{"title":{"type":"title","title":{"value"}},
  "description":{"type":"text","text":{"value"}}}, "markdown"}`. Returns the object with `id`.
  10 requests/60 s. Header `Idempotency-Key` (<=255 chars) valid 24 h; an in-flight repeat gets 503.
- 429: wait `reset` seconds from the `RateLimit` header. 403 `objectCreationQuotaReached`: stop and tell the user. 401: ask for a new token.
- Retrying after more than 24 h: first `POST /objects/search` `{"query":title,"structureIds":["MediaWebResource"]}` and
  `GET /object?id=` to compare `properties.media_URLReference.url.value`.
- Appending to an existing object: `POST /blocks/append` (check the exact body in the API reference; do not guess).

## Stack
Kotlin, Jetpack Compose, WorkManager, OkHttp. Secrets encrypted with an Android Keystore key;
excluded from backups; never logged. No analytics, no server.
Modules: `:core` pure Kotlin/JVM (URL extraction, note assembly, API clients, retry and dedupe
decisions, fallback choice), unit-tested without the Android SDK; `:app` Android.
CI: GitHub Actions runs tests and builds a debug APK artifact on every push and pull request.

## Not in the MVP
YouTube transcripts, X media, AI summaries, tag/collection picker, adding a note while sharing,
other note apps, iOS, Play Store.

## Done when
A shared article appears in Capacities with readable text; airplane-mode shares arrive after
reconnecting with no duplicates; link-only pages can be retried through Firecrawl.
