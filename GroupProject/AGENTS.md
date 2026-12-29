# AGENTS.md — Book Details Feature (openRefine-group-mia-1)

This file is for AI agents picking up work on this feature mid-session.
Read this before exploring the codebase.

---

## What we are building

A new column-menu item — **"Add book details…"** — that looks up each row's ISBN
or book title on the free Open Library API and writes author, publisher, year,
page count, and subjects into new columns, plus the book's title (ISBN mode) or
ISBN-13 (title mode).

External service: Open Library (no key, no credit card).
- Books API (ISBN lookup, batchable): `https://openlibrary.org/api/books?bibkeys=ISBN:…&format=json&jscmd=data`
- Search API (title lookup): `https://openlibrary.org/search.json?title=…`

---

## Branches and owners

| Branch | Owner | Scope |
|---|---|---|
| `ol-client` | Andy | HTTP client, Books API, throttle, 429 backoff, error types, mock-server tests (PR #27) |
| `feat/book-operation` | Lucien | Operation class, registration, JSON/undo, progress/cancel, ISBN-10/13 validation, status column, blank cells on failure (PR #28) |
| `book-dialog` | Nicole | Menu item, main dialog, field checkboxes, column name inputs, invalid-ISBN warning, contact email, i18n strings (PR #25) |
| `book-title-picker` | Kaley | Title picker design (K1–K13), sample data, setup notes, shared journal skeleton (PR #29) |
| `ol-client-pr2` / `title-mode` | Lucien | PR 2 of Open Library client (from Andy's decisions 12–14, 22) + `search-book-titles` command, `TitleNormalizer`, and title picker UI from Kaley's K1–K13 (PR #30) |
| `book-title-isbn-fields` | Lucien | "Book title" field in ISBN mode, "ISBN-13" field in title mode (design.md book-operation decision 16, PR #31) |
| `invalid-isbn-review` | Kaley | "Review invalid ISBNs" dialog (`InvalidIsbnReview`), shared ISBN check, and `Refine.postProcess` `onCancel` hook (design.md K14–K18, PR #35) |

Integration branch: `project`. All sub-feature branches merge into `project` via PR.
Final PR goes from `project` into `master` (do not merge it).

---

## Architecture: three-phase title lookup

Title lookup cannot happen entirely inside a background operation (the picker
needs the user to answer questions mid-run). The phases are:

1. **Search** (read-only, no history entry): send distinct titles to `/search.json`,
   return candidates per title.
2. **Picker**: user resolves multi-match titles. "Apply to all identical titles" is
   free because we searched distinct titles only. Titles with no match → not found.
3. **Apply**: normal background operation runs with a stored `title → chosenBook`
   mapping. Fetches details, adds columns, supports undo and replay.

ISBN mode skips phases 1 and 2.

---

## `add-book-details` parameters (dialog → command)

These are the GET parameters Nicole's dialog sends via `Refine.postCoreProcess`. Lucien's
`AddBookDetailsCommand` accepts all of them; the last column says what it does with each.

| Parameter | Type | Description | Used by the command |
|---|---|---|---|
| `baseColumnName` | string | Name of the source column containing ISBNs or titles | Yes |
| `lookupMode` | `"isbn"` \| `"title"` | Which lookup strategy to use | Yes; `"title"` is refused unless `titleEditions` is sent |
| `titleEditions` | JSON string | Title mode only, sent by Kaley's picker: `{ normalized title: edition key }`, e.g. `{"the great gatsby":"OL1M"}`. Keys must already be normalized with `TitleNormalizer.normalizeTitle`; a title with no match or skipped has no entry. Leave it out in ISBN mode | Yes: stored in the operation's JSON for replay (design.md book-operation decision 15) |
| `fields` | JSON string | Array of `{ field, column }` objects, e.g. `[{"field":"author","column":"author"},{"field":"year","column":"year"}]`. Field keys: `author`, `publisher`, `year`, `pageCount`, `subjects`, `title`, `isbn13`. The dialog offers `title` only in ISBN mode and `isbn13` only in title mode (design.md book-operation decision 16); the operation accepts both in either mode | Yes |
| `invalidIsbnAction` | `"skip"` | What to do with rows whose ISBN fails validation. Always `"skip"`: the dialog's "Review invalid ISBNs" button (`InvalidIsbnReview` in `scripts/dialogs/invalid-isbn-review.js`, design.md K14–K18) fixes cells with `edit-one-cell` before the fetch, so the operation never gets a `"review"` value; ISBNs still invalid are skipped | Yes: `"skip"` or no value; anything else is refused with an error, so rows are never skipped without saying so |
| `addStatusColumn` | boolean string | Whether to write a status column on failure | Yes |
| `statusColumnName` | string | Column name for the status column (empty string if `addStatusColumn` is false) | Yes |
| `editionPreference` | `"best-match"` \| `"newest"` \| `"oldest"` | Edition selection strategy for title mode (ignored in ISBN mode) | No: only Kaley's title search uses it; the chosen editions arrive in `titleEditions` |
| `language` | ISO 639-2/B (MARC) code, or `""` | Preferred language filter for title mode, e.g. `"eng"`, `"chi"` for Chinese (Open Library has no `"zho"`); `""` means any language (ignored in ISBN mode) | No: only Kaley's title search uses it |
| `columnInsertIndex` | number | Zero-based index to insert the first new column at (source column index + 1) | No: the new columns always go right after the source column, which is the same place |

### `search-book-titles` (title picker → command, `title-mode` branch)

POST with a CSRF token. Read-only: no history entry.

| Parameter | Description |
|---|---|
| `project` | Project id (in the URL) |
| `columnName` | Column with the titles |
| `editionPreference` | `"best-match"` (default), `"newest"` or `"oldest"` |
| `language` | MARC code such as `"eng"`, or `""` for any language |
| `engine` | Engine config JSON: the row filter. Send the same one as to `add-book-details` |

Answer: `{"code": "ok", "titles": [{"title", "text", "rows", "candidates", "error"?}]}`, one entry per distinct title in row order. `title` is the normalized title (the `titleEditions` key), `text` the first spelling found, `rows` the number of matching rows, `candidates` up to 5 `BookCandidate`s as JSON (relevance order; empty: no match), `error` the `OpenLibraryException` kind if that title's search failed.

---

## Agreed interfaces

These are real classes in `main/src/com/google/refine/openlibrary/` (from the `ol-client` branch, PR 1 and PR 2).
Read their Javadoc for the full contract. Signatures are final. PR 2 (`ol-client-pr2`) implements
`searchByTitle` and `fetchByEditionKeys` and adds the app-wide cache.

### `BookDetails` (immutable, returned by the client)

```java
String getAuthor();        // first listed author, or "" if unknown
String getPublisher();     // first listed publisher, or ""
String getYearPublished(); // four-digit year, or ""
Integer getPageCount();    // null if unknown (CHANGED from int/0: write a blank cell for null)
List<String> getSubjects(); // never null, may be empty, unmodifiable
String getTitle();         // the edition's title, trimmed, or "" (added on book-title-isbn-fields)
String getIsbn13();        // 13 digits, no hyphens: first valid identifiers.isbn_13, else a converted isbn_10, or ""
```

`new BookDetails(author, publisher, year, pageCount, subjects)` still works and gives `""` for the title and ISBN-13.
The seven-argument constructor adds `title, isbn13` at the end.

### `OpenLibraryClient`

```java
static final int MAX_BATCH_SIZE = 50;     // the operation does the batching

new OpenLibraryClient();                  // production: base URL + contact from configuration (below)
new OpenLibraryClient(baseUrl, contact);  // production-like, e.g. against a mock server
// Both share the app-wide cache and one HttpClient per request rate (350 ms with a contact, 1000 ms without).
new OpenLibraryClient(baseUrl, contact, httpClient); // tests: pass new HttpClient(0, 1, 30) for no delay; no cache
new OpenLibraryClient(baseUrl, contact, httpClient, new OpenLibraryCache()); // tests of caching: a cache of its own

// One request per call. Pass CLEAN ISBNs only: digits, uppercase X last in an ISBN-10,
// no hyphens/spaces, at most 50 entries (counted before duplicates are removed).
// Returns an unmodifiable map in input order with an entry for EVERY ISBN passed:
// BookDetails if found, null if Open Library has no record. Empty input → empty map, no request.
// Bad input → IllegalArgumentException (a caller bug, not a network error).
Map<String, BookDetails> fetchByIsbns(List<String> isbns) throws OpenLibraryException;

// One Search API request. Candidates in relevance order, each a work plus the edition the preference picks;
// works without a usable edition are left out. Unmodifiable, empty if nothing matches.
// Title: spaces round it ignored; null/blank → IllegalArgumentException. Language: three lowercase letters
// ("eng", "chi"), or null/"" for any. Limit: 1 to MAX_SEARCH_LIMIT (100). Errors as for fetchByIsbns, batch size 1.
List<BookCandidate> searchByTitle(String title, EditionPreference preference,
                                  String languageCode /* e.g. "eng", null = any */, int limit)
        throws OpenLibraryException;
// Exactly like fetchByIsbns, with OLID: bibkeys. Clean keys only: "OL", digits, "M" (e.g. "OL6363476M"),
// no "/books/" prefix. Same map, same errors, same BookDetails for the same record.
Map<String, BookDetails> fetchByEditionKeys(List<String> editionKeys)
        throws OpenLibraryException;
```

With a cache (the production constructors), all three calls keep found and not-found results for an hour, never
errors. A batch asks only for the identifiers that are not cached. A cancel is still reported as `INTERRUPTED` when
everything is cached.

### `OpenLibraryException` (checked; the whole batch failed)

`getKind()` is one of `TIMEOUT`, `CONNECTION_FAILED`, `RATE_LIMITED`, `SERVER_ERROR`, `HTTP_ERROR`,
`BAD_RESPONSE`, `INTERRUPTED`. It also carries `getStatusCode()` (or null), `getUrl()`,
`getBatchSize()` and `getResponseSnippet()`. The client already logs every failure at WARN.
`isServiceUnavailable()` is true for `TIMEOUT`, `CONNECTION_FAILED` and `SERVER_ERROR`.
`INTERRUPTED` means the user cancelled: the thread's interrupt flag is preserved; it is not a failure.

### `EditionPreference` and `BookCandidate` (title search, for the picker)

- `EditionPreference`: `BEST_MATCH` (Open Library's pick), `NEWEST`, `OLDEST`.
- `BookCandidate` (immutable): work fields `getWorkKey()`, `getTitle()`, `getAuthorNames()`,
  `getFirstPublishYear()`, `getEditionCount()`, `getReaderCount()` (popularity of the work), plus the
  edition that would be fetched: `getEditionKey()` (never blank), `getEditionPublishDate()`,
  `getEditionPublisher()`, `getEditionLanguage()`. Store `title → editionKey` and fetch details with
  `fetchByEditionKeys`, so title rows get the same columns as ISBN rows.

---

## Configuration

| Setting | Where | Default | Used for |
|---|---|---|---|
| `refine.openlibrary.url` | Java system property, e.g. `JAVA_OPTIONS=-Drefine.openlibrary.url=http://localhost:9999` in `refine.ini` | `https://openlibrary.org` | Pointing a running OpenRefine at a mock server (demos, Cypress) |
| `openlibrary.contact` | User preference (Preferences page, or later the dialog) | none | Contact email in the User-Agent; with it requests go every ~350 ms instead of 1000 ms |

The contact email must **never** be an operation parameter: operation JSON is saved in project
history and exports.

An unusable `refine.openlibrary.url` (no `http://`/`https://`, a space in the host, an invalid port) makes
`new OpenLibraryClient()` throw `IllegalArgumentException` naming the setting, before any request.

---

## Handoffs

Things one branch needs from another. Update the status when you act on a row.

| From → To | What | Status |
|---|---|---|
| Andy → Lucien | Batch with `OpenLibraryClient.MAX_BATCH_SIZE`; pass clean ISBNs and keep your own row → ISBN mapping; remove duplicates up front so progress counts are right | Done (book-operation) |
| Andy → Lucien | Map results: `null` → "Not found"; any `OpenLibraryException` except `INTERRUPTED` → "Network error"; `getPageCount() == null` → blank cell | Done (book-operation) |
| Andy → Lucien | Create the client through a small factory method in the operation so its tests can pass a Mockito mock or a client pointed at `MockWebServer` | Done (book-operation) |
| Andy → Lucien + group | Proposed: stop fetching after 3 batches in a row where `isServiceUnavailable()` is true and mark the remaining rows "Network error" (bends "failures never stop the run"; needs group agreement) | Deferred (not implemented in this release; run tries every batch per "failures never stop the run") |
| Andy → Nicole | Answer to the open `BookDetails` question: types are as above; `pageCount` is now a nullable `Integer` | Done (this file) |
| Andy → Nicole | Suggestion: optional "Contact email" field in the dialog, prefilled with `Refine.getPreference("openlibrary.contact")` and saved with `set-preference`, never sent as an operation parameter | Done (book-dialog) |
| Andy → Kaley | Code the picker against `BookCandidate` / `EditionPreference`; `readerCount` can rank candidates; suggestion: language dropdown defaulting to English (`"eng"`) | Done on `title-mode`: the picker shows the `BookCandidate` fields in Open Library's order, with `readerCount` shown as "readers" (K5). The dialog's language dropdown defaults to English (K9) |
| Andy → Kaley | `searchByTitle` / `fetchByEditionKeys` arrive in PR 2 with the same signatures | Implemented on `ol-client-pr2` (PR 2): same signatures; input rules in the comments above |
| Andy → Lucien | Cancel while a request is in flight returns only when that request ends (normally 1–2 s, at most the 30 s timeout); results of that batch are discarded and `INTERRUPTED` is thrown. PR 2 does not add a prompt abort | Info |
| Andy (PR 2) | Share one `HttpClient` app-wide so the request spacing holds across runs (with the shared cache); consider abort-on-cancel for in-flight requests | Implemented on `ol-client-pr2` (PR 2): one `HttpClient` per request rate, thread-safe throttle in core. Abort-on-cancel not done |
| Andy (PR 2) → Lucien + Kaley | Tests: `(baseUrl, contact, httpClient)` has no cache, so request counts stay as before. `new OpenLibraryClient()` and `(baseUrl, contact)` share the app-wide cache: a second run against the same mock server gets the cached answer and sends no request. To test caching, pass `new OpenLibraryCache()` | Info |
| Kaley → Lucien | `BookDetailsOperation` accepts the picker's mapping as `titleEditions` (normalized title → edition key) and enables title mode (Kaley's design K11) | Done (book-operation): agreed by Lucien 2026-11-22. Real title-mode runs work on `title-mode`, which has PR 2's `fetchByEditionKeys` |
| Lucien → Kaley | Use `TitleNormalizer.normalizeTitle(Object cellValue)` (`main/src/com/google/refine/openlibrary/TitleNormalizer.java`) in `search-book-titles`, so the search and the operation agree on identical titles (K6). Send its results as `titleEditions` keys | Done on `title-mode`: `SearchBookTitlesCommand` uses it and sends each title's key |
| Kaley → Nicole | In title mode, "Fetch details" starts the title picker instead of calling `add-book-details` directly (K1) | Done on `title-mode`: `doAddBookDetails` in `menu-edit-column.js` calls `BookTitlePicker.start` |
| Lucien → Andy | `book-title-isbn-fields` adds `getTitle()` and `getIsbn13()` to `BookDetails` and reads `title` and `identifiers` in `parseBookDetails`. The saved fixtures `books-api-two-isbns.json` and `books-api-two-edition-keys.json` now include each record's real `identifiers` | Info |
| Lucien → Nicole | `book-title-isbn-fields` adds two rows to the dialog's field list (`bookTitleRow`, `isbn13Row`), each shown only in its mode, both unchecked by default | Info |

---

## Key files to know

> Class and file names come from reading the codebase. Verify paths before editing.
> (Paths corrected on the `ol-client` branch; earlier versions of this list had a few wrong ones.)

**Menu item (JS):**
- Column dropdown menu: `main/webapp/modules/core/scripts/views/data-table/column-header-ui.js`
- "Edit column" submenu items (where "Add column by fetching URLs…" lives): `main/webapp/modules/core/scripts/views/data-table/menu-edit-column.js`
- i18n strings (English): `main/webapp/modules/core/langs/translation-en.json`

**Dialog (JS):**
- Pattern to copy: "Add column by fetching URLs" — `doAddColumnByFetchingURLs` in `menu-edit-column.js`
  loads `main/webapp/modules/core/scripts/views/data-table/add-column-by-fetching-urls-dialog.html`.
  (There is no `UrlFetchingDialog` class.)
- Main dialog: `doAddBookDetails` in `main/webapp/modules/core/scripts/views/data-table/menu-edit-column.js`,
  template `main/webapp/modules/core/scripts/dialogs/book-details-dialog.html`,
  Cypress test `main/tests/cypress/cypress/e2e/project/grid/column/edit-column/book_details.cy.js`.
- Invalid ISBN review (`invalid-isbn-review` branch, PR #35):
  `main/webapp/modules/core/scripts/dialogs/invalid-isbn-review.js` and `.html` (`InvalidIsbnReview`),
  optional `onCancel` callback in `main/webapp/modules/core/scripts/project.js` (`Refine.postProcess` / `_confirmHistoryErasure`),
  Cypress test `main/tests/cypress/cypress/e2e/project/grid/column/edit-column/invalid_isbn_review.cy.js`.
- New JS files must also be added to the script list in `main/webapp/modules/core/MOD-INF/controller.js`.

**Operation (Java):**
- Reference: `ColumnAdditionByFetchingURLsOperation.java` in `main/src/com/google/refine/operations/column/`
- New operation: same package, `BookDetailsOperation.java`
- Built by `book-operation`: `BookDetailsOperation` — `main/src/com/google/refine/operations/column/BookDetailsOperation.java`;
  `IsbnCleaner` — `main/src/com/google/refine/openlibrary/IsbnCleaner.java`;
  `TitleNormalizer` (shared with the title search) — `main/src/com/google/refine/openlibrary/TitleNormalizer.java`;
  `AddBookDetailsCommand` — `main/src/com/google/refine/commands/column/AddBookDetailsCommand.java`
- Title mode (`title-mode` branch): `SearchBookTitlesCommand` — `main/src/com/google/refine/commands/column/SearchBookTitlesCommand.java`;
  the picker — `main/webapp/modules/core/scripts/dialogs/book-title-picker.js` and `.html` (`BookTitlePicker.start`);
  its Cypress test — `main/tests/cypress/cypress/e2e/project/grid/column/edit-column/book_title_picker.cy.js`
- `OperationRegistry` class: `modules/core/src/main/java/com/google/refine/operations/OperationRegistry.java`;
  the actual registration call (`OR.registerOperation`, and `RS.registerCommand` for commands) is in
  `main/webapp/modules/core/MOD-INF/controller.js`.

**Open Library client (Java):**
- `main/src/com/google/refine/openlibrary/` — `OpenLibraryClient`, `OpenLibraryCache`, `BookDetails`,
  `BookCandidate`, `EditionPreference`, `OpenLibraryException`
- Built on `modules/core/src/main/java/com/google/refine/util/HttpClient.java` (throttle, 429/503 retries,
  proxies). `ol-client` changed it, for every caller:
  - new `HttpClient(delay, retryInterval, timeoutSeconds)` constructor (the others keep 60 s);
  - an interrupt (cancel) during the wait between requests, or while a connection is being leased, throws
    `InterruptedIOException` with the interrupt flag kept, instead of being swallowed or surfacing as an unchecked
    `CancellationException`;
  - a `Retry-After` longer than 60 s (`HttpClient.MAX_RETRY_AFTER_SECONDS`) is not retried: the 429/503 goes back to
    the caller at once;
  - a blank or invalid `http.proxyHost` / `http.proxyPort` means "no proxy" instead of a crash;
  - (PR 2) the throttle is thread-safe: threads that share one client take turns, and each request keeps the delay
    after the one before it.

**Tests:**
- Tests for `main`: `main/tests/server/src/…` (same package as the code). Fixture files: `main/tests/data/…`
  (on the test classpath, e.g. `openlibrary/books-api-two-isbns.json`).
- Tests for core: `modules/core/src/test/java/…`
- Framework: TestNG, with Mockito available.
- Mock HTTP server: OkHttp `MockWebServer` (`mockwebserver3` package). WireMock is not in the codebase.
  See `main/tests/server/src/com/google/refine/openlibrary/OpenLibraryClientTests.java` for examples.

---

## Decisions already made

- **Batching**: one Books API request carries several ISBNs to stay inside rate limits.
- **Politeness**: User-Agent header with app name + contact email unlocks 3 req/s (vs 1).
  Exponential backoff on 429 (done by OpenRefine's `HttpClient`). Caching: a shared, app-wide cache
  (1 hour, found and not-found results, never errors), `OpenLibraryCache`, added in PR 2 of `ol-client`.
- **Failures never stop the run**: a failed lookup writes a blank cell; the operation continues.
- **Subjects separator**: a book's subjects are joined into one cell with `| `
  (`BookDetailsOperation.SUBJECTS_SEPARATOR`; design.md book-operation decision 14).
- **ISBN validation happens client-side** before any network call (check digits for ISBN-10 and ISBN-13).
- **Cut order if time is short**: edition preference → "review" half of invalid-ISBN handling →
  subjects field → "apply to all identical titles".
- **Do not cut**: failure handling, mock tests, setup notes (explicit grading criteria).

---

## Checkpoints and deadlines

| Date | Milestone |
|---|---|
| Mon 11/23 – Wed 11/25 | Checkpoint: ISBN path works end-to-end, author column appears, invalid ISBNs skipped |
| Wed 12/9, 11:59pm | Final PR (`project` → `master`, do not merge) |
| Thu 12/10, 3–6pm | Final presentation, DIB 122 |

---

## What must be in the final PR

- Working feature with tests, following OpenRefine conventions (`./refine lint` before commit)
- `GroupProject/design.md` — decisions, who owned what, human vs agent attribution
- `GroupProject/journal.md` — A3 sections + individual reflections
- `GroupProject/chats/[github-username]/` — each member's exported agent chats
- PR description from the A3 template: How to Run, screenshots, demo video link (≤5 min)
- Sample dataset, setup notes for Open Library, no secrets committed

---

## Rules for agents

- Run `./refine lint` before finishing any Java or JS edit.
- Never commit secrets. Open Library needs no key.
- Keep commits small with clear messages — the tutor reads the history.
- Every member needs their own commits. Do not commit on behalf of another member.
- Tests are required. Use a mock server so tests run without hitting the real API.
