# Design Document: Add Book Details Feature

**Group:** openRefine-group-mia-1  
**Members:** Andy, Kaley, Lucien, Nicole  

---

## Overview

"Add book details…" is a new column menu item in OpenRefine that looks up each row's ISBN or book title on the free Open Library API and writes author, publisher, year published, page count, and subjects into new columns, plus book title (ISBN mode) or ISBN-13 (title mode), with an optional status column and an inline review dialog for invalid ISBNs.

---

## Book Dialog Design Decisions (`book-dialog` branch, owner: Nicole)

The following decisions were made by Nicole through a question-by-question design review on 2026-11-17. Each decision includes the rationale and who made it.

---

### Overview and code structure

**What this part does.** Nicole's `book-dialog` branch is the entire UI layer for the feature. It adds:

- the "Add book details…" menu item in the Edit column submenu,
- the configuration dialog the user fills in before the fetch begins,
- client-side ISBN validation with an inline warning and review flow,
- submission to either the backend operation (ISBN mode) or the title picker (title mode).

**Files changed:**

| File | Function / element | Purpose |
|---|---|---|
| `main/webapp/modules/core/scripts/views/data-table/menu-edit-column.js` | `doAddBookDetails()`, menu item registration (line 889) | Main dialog logic: populates controls, wires event handlers, submits the operation |
| `main/webapp/modules/core/scripts/dialogs/book-details-dialog.html` | HTML template | Dialog layout: source column selector, ISBN/Title mode radios, Edition + Language dropdowns, contact email input, field checkboxes with column name inputs, status column option, invalid ISBN warning row |
| `main/webapp/modules/core/langs/translation-en.json` | 32 new `core-views/book-details-*` keys + `core-views/add-book-details` | All visible strings in the dialog and menu item |
| `main/tests/cypress/cypress/e2e/project/grid/column/edit-column/book_details.cy.js` | 12 Cypress tests (Nicole wrote the first 5; the rest were added with later features) | Nicole's 5: dialog open, cancel without submit, no-fields-selected error, invalid ISBN warning on open, title mode hides warning |

**Key functions in `doAddBookDetails()`:**

- `validateIsbns(colName)` — loops `theProject.rowModel.rows` (the visible page), calls `InvalidIsbnReview.kind()` per cell, and returns the list of invalid rows.
- `updateIsbnWarning()` — calls `validateIsbns` and shows or hides the warning row with the count. Called on dialog open, on mode switch, and on source column change.

**Data flow:**

1. User clicks the column's dropdown arrow → Edit column → "Add book details…" → `doAddBookDetails()` runs.
2. The dialog loads; `validateIsbns` runs immediately and the warning appears if any visible row has an invalid ISBN.
3. Mode switch (ISBN ↔ Title) updates the hint, shows or hides the Edition and Language dropdowns, and swaps the Book Title field row (ISBN mode) for the ISBN-13 field row (title mode).
4. On submit, the contact email is saved to preferences (`openlibrary.contact`) via `set-preference` — not in the operation parameters, so it never appears in project history.
5. **ISBN mode:** `Refine.postCoreProcess("add-book-details", params)` — dialog closes when the operation starts.
6. **Title mode:** dialog closes first, then `BookTitlePicker.start(params)` runs the search and opens the picker if any title is ambiguous, then the picker calls `Refine.postCoreProcess` with the title → editionKey mapping appended.

---

### Diagram

```mermaid
sequenceDiagram
    actor User
    participant Menu as Column menu (menu-edit-column.js)
    participant JS as doAddBookDetails()
    participant HTML as book-details-dialog.html
    participant Pref as get/set-preference
    participant Picker as BookTitlePicker
    participant Op as BookDetailsOperation

    User->>Menu: Right-click, Edit column, Add book details...
    Menu->>JS: doAddBookDetails()
    JS->>HTML: DOM.loadHTML + DOM.bind
    JS->>Pref: get-preference(openlibrary.contact)
    Pref-->>JS: saved email (pre-fills input)
    JS->>JS: validateIsbns() then updateIsbnWarning()
    Note over HTML: Warning shown if invalid ISBNs on visible page

    opt User switches mode (ISBN / Title)
        User->>HTML: radio button change
        HTML->>JS: mode change handler
        JS->>JS: updateIsbnWarning() or hide warning
        Note over HTML: Edition and Language rows shown in title mode only
    end

    User->>HTML: Click "Fetch details"
    JS->>Pref: set-preference(openlibrary.contact, email)

    alt ISBN mode
        JS->>Op: Refine.postCoreProcess("add-book-details", params)
        Op-->>User: Native progress bar
    else Title mode
        JS->>Picker: BookTitlePicker.start(params)
        Picker-->>User: Picker dialog (if ambiguous titles)
        Picker->>Op: Refine.postCoreProcess("add-book-details", params + titleEditions)
        Op-->>User: Native progress bar
    end
```

---

### 1. Menu item location

**Decision:** Place "Add book details…" inside the "Edit column" submenu.

**Rationale:** Consistent with OpenRefine conventions. "Add column based on column…" and "Add column by fetching URLs…" already live in "Edit column". The tutor is evaluating whether we follow OpenRefine conventions, so matching existing patterns is the right call.

**Alternatives considered:**
- *Bottom of menu as standalone item with divider* — maximum visibility, but breaks the menu's logical flow and is inconsistent with where other "add column" actions live.
- *Between "Edit column" and "Reconcile" as a top-level item* — conceptually similar to Reconcile (both enrich from an external source), but adds top-level clutter and would look presumptuous next to a core OpenRefine feature.

**Decision maker:** Nicole

---

### 2. Source column selector

**Decision:** Default to the column the user right-clicked, but allow changing it via a dropdown showing all columns.

**Rationale:** Pre-filling saves the user a step in the common case (they clicked that column for a reason), but letting them change it avoids a frustrating "wrong column, have to close and reopen" situation. This matches how "Add column by fetching URLs…" handles its base column.

**Alternatives considered:**
- *Lock to the clicked column, no dropdown* — simpler UI, but too rigid; forces the user to close and reopen if they clicked the wrong column.
- *Show all columns with no pre-selection* — loses the convenience of pre-filling the obvious choice.

**Decision maker:** Nicole

---

### 3. ISBN vs Title mode control

**Decision:** Radio buttons. Switching modes updates a hint line under the source column dropdown, hides the invalid ISBN warning section, shows or hides the Edition and Language dropdowns (title mode only), and swaps the identifier field row between Book title (ISBN mode) and ISBN-13 (title mode).

**Rationale:** Radio buttons are consistent with how OpenRefine handles on-error choices in similar dialogs. The hint line ("this column should contain ISBNs" vs "this column should contain book titles") improves usability for users who may have picked the wrong column or mode. The invalid ISBN warning is ISBN-specific and has no meaning in Title mode, so it hides on switch.

**Alternatives considered:**
- *Dropdown instead of radio buttons* — cleaner if a third mode were added later, but adds an extra click to see options and is less consistent with OpenRefine's existing patterns.
- *Nothing changes on mode switch* — simpler, but leaves the invalid ISBN warning visible in Title mode where it is meaningless, and gives the user no hint about what kind of data the column should contain.
- *Only hide the warning, no hint text* — a viable middle ground, but the hint text costs little and meaningfully helps users who picked the wrong column or mode.

**Decision maker:** Nicole

---

### 4. Fields checked by default

**Decision:** Author, Publisher, Year published checked by default. Page count and Subjects unchecked by default.

**Rationale:** OpenRefine's custom tabular exporter and SQL exporter both default commonly-used options to checked. Author, Publisher, and Year are the most universally useful fields. Page count is moderately useful. Subjects is niche and returns a long list, so it is opt-in.

**Alternatives considered:**
- *All fields checked* — maximises data returned but may overwhelm users who only want one or two fields, and Subjects in particular returns a long comma-separated list that is noisy by default.
- *No fields checked* — forces the user to explicitly select everything, which adds friction for the common case and is inconsistent with OpenRefine's convention of defaulting common options to checked.

**Decision maker:** Nicole

---

### 5. Column name inputs

**Decision:** Pre-filled with defaults (`author`, `publisher`, `year`, `page_count`, `subjects`). Submitting with a blank column name blocks the form and shows an error.

**Rationale:** No reason to make the user type things we already know good defaults for. Blocking on blank is the standard form validation pattern in OpenRefine — "Add column based on column…" uses the same approach with `alert()`.

**Alternatives considered:**
- *Leave inputs blank* — forces the user to name every field they want, adding unnecessary friction for the common case.
- *Auto-generate a name on blank submission* — silently falling back to a default is unexpected behavior; the user may not notice the column was named something they didn't choose. Blocking with an error is more transparent.

**Decision maker:** Nicole

---

### 6. All fields unchecked

**Decision:** Block submission with an error if no fields are selected.

**Rationale:** Allowing a fetch with no fields selected would be a confusing no-op — the operation would run, hit the API, and add nothing. Blocking with a clear error ("Select at least one field to fetch") is the right behavior.

**Alternatives considered:**
- *Allow it* — the operation would succeed but add zero columns, leaving the user confused about whether anything happened. No useful case exists for fetching with no fields selected.

**Decision maker:** Nicole

---

### 7. When invalid ISBN warning appears

**Decision:** Validate ISBNs immediately when the dialog opens (not on submit).

**Rationale:** ISBN check-digit validation is pure math — no network call required. The information is available instantly, so there is no reason to withhold it until the user clicks Fetch. This departs from "Add column by fetching URLs…" which validates on submit, but that dialog defers because URL validity requires a network call. Our case is technically different and the upfront validation is a justified improvement. This distinction will be noted in the journal.

**Alternatives considered:**
- *Validate on submit* — consistent with "Add column by fetching URLs…", but that dialog defers validation because checking a URL requires a network call. ISBN check-digit validation is instant math, so deferring it to submit is unnecessary friction with no technical justification.
- *Validate live as the source column changes* — re-validates whenever the user switches source columns. This was also implemented: `sourceColumnSelect.on('change', updateIsbnWarning)` in `menu-edit-column.js` re-validates whenever the user switches the source column.

**Decision maker:** Nicole

---

### 8. "Review before fetching" behavior

**Decision:** Opens a separate dialog listing invalid rows (row number + cell value). The user can edit invalid ISBNs inline. Edits write back to the actual project cell before the fetch runs.

**Rationale:** A librarian may spot a typo in an ISBN (e.g. a missing digit) and want to fix it permanently, not just for this one fetch. Writing back to the project is the more useful behavior. The write-back is handled by Kaley's review dialog (`invalid-isbn-review.js`) using OpenRefine's existing `edit-one-cell` command; each fix is a separate history entry the user can undo. The fetch runs after the review dialog closes.

**Alternatives considered:**
- *Close the dialog and highlight invalid rows in the main grid* — requires the user to close the dialog, switch context to the grid, make edits, then reopen the dialog. Clunky UX.
- *Separate dialog, view only (no editing)* — shows the list but gives the user no way to fix anything from within the dialog. Not meaningfully more useful than just showing the count in the warning.
- *Per-row skip/keep checkboxes, no editing* — a middle ground that avoids the write-back complexity, but doesn't serve the librarian use case of fixing a typo mid-flow.
- *Stub "Review" for checkpoint, implement later* — the cut order in the plan lists "review" as the second item to cut if time runs short. This option remains available as a fallback.

**Decision maker:** Nicole

---

### 9. Dialog behavior after "Fetch details"

**Decision:** Dialog closes immediately. OpenRefine's native progress bar (top of screen) handles progress and cancel.

**Rationale:** Consistent with how "Add column by fetching URLs…" works — it closes on submit and OpenRefine's built-in progress indicator takes over. This also cleanly separates responsibilities: the dialog owns configuration, the operation (`book-operation`, Lucien) owns progress and cancel. No overlap between branches.

**Alternatives considered:**
- *Dialog stays open with a custom progress bar and cancel button* — keeps the user in context but means the dialog owns progress UI that is really the operation's responsibility. Creates overlap with Lucien's `book-operation` branch and more complexity for no clear gain over the native progress bar.

**Decision maker:** Nicole

---

### 10. Failure handling — status column

**Decision:** An optional "On failure" section appears below the field checkboxes with a checkbox: "Add status column → new column: [book_status]". Unchecked by default. When enabled, a `book_status` column is added with values `OK` (success), `Not found`, `Network error`, or `Invalid ISBN` per row.

**Rationale:** Blank cells alone give the user no way to distinguish "not found on Open Library" from "network error" after the fact. A status column keeps data columns clean (no error strings mixed with author names) while giving users a single column to filter and diagnose failures. Making it opt-in avoids adding an unexpected column for users who just want the data. Placing it in its own "On failure:" section — separate from the field checkboxes — prevents users from mistaking it for a book data field.

**Alternatives considered:**
- *Write error message into all data cells (e.g. `[Not found]` in author, publisher, year…)* — consistent with "Add column by fetching URLs…" on-error behavior, and filterable, but pollutes data columns with non-data strings and repeats the same message across every column for one failed row.
- *Just blank cells, no status* — simplest, but gives the user no way to tell "not found" from "network error" after the fact.
- *Group the status checkbox with the field checkboxes* — more compact, but risks the user thinking `book_status` is another book data field rather than an error-handling option.

**Decision maker:** Nicole

---

## Architecture Decisions (shared)

### Three-phase title lookup

**Decision:** Split title lookup into Search → Picker → Apply phases.

**Rationale:** OpenRefine operations run in the background and are recorded in history. The title picker needs the user to answer questions mid-run, which cannot happen inside a background operation. Splitting into three phases keeps the two concerns separate: Search and Picker happen before the operation starts, Apply runs as a normal background operation with a stored title→book mapping.

**Decision makers:** Full group, confirmed with tutor at proposal feedback meeting.

### Batching ISBN requests

**Decision:** Send multiple ISBNs in one Books API request (`/api/books?bibkeys=ISBN:…,ISBN:…`).

**Rationale:** Keeps request count low and stays within Open Library rate limits.

**Decision makers:** Full group.

### Failures write blank cells

**Decision:** A failed lookup writes a blank cell; the operation continues.

**Rationale:** A single bad row should never block the rest of the dataset.

**Decision makers:** Full group.

### Cut order

If time runs short, cut in this order:
1. Edition preference
2. The "review" half of invalid ISBN handling (keep "skip")
3. Subjects field
4. "Apply to all identical titles"

Do not cut: failure handling, mock tests, setup notes.

**Decision makers:** Full group.

---

## Open Questions

- [x] Confirm `BookDetails` object fields and types with Andy once `ol-client` is underway
  - **What the code does now (2026-11-22):** answered by Andy in `GroupProject/AGENTS.md` ("Agreed interfaces" and the Andy → Nicole handoff): author, publisher and year as text (empty when unknown), subjects as a list (never null, may be empty), page count as a nullable `Integer`. `book-title-isbn-fields` added the title and ISBN-13 (book-operation decision 16).
- [x] Confirm cell write-back approach for the review dialog with Lucien (`book-operation`)
  - **What the code does now (2026-12-07):** built in PR #35 (Kaley's K14–K18). The "Review invalid ISBNs" dialog edits cells directly via OpenRefine's `edit-one-cell` command before the fetch runs, so `BookDetailsOperation` never modifies source cells and always receives `invalidIsbnAction = "skip"`. See book-operation open question 3.
- [x] Confirm three-phase title design with tutor at proposal feedback meeting
  - **What the code does now (2026-11-22):** built as designed: search distinct titles (`search-book-titles`), choose in the picker, then run the operation with the stored `titleEditions` (book-operation decision 15, Kaley K1–K13). Whether the tutor confirmed it is not recorded here.

## OL Client Design Decisions (`ol-client` branch, owner: Andy)

The following decisions were made by Andy in a question-by-question design review with Claude (Claude Code) on 2026-11-20. For each question Claude researched the codebase and the live Open Library API, laid out options and made a recommendation; Andy made every decision. The code and tests on the branch were written by Claude from these decisions.

---

### 1. Scope of PR 1 (checkpoint)

**Decision:** PR 1 delivers the ISBN path only: `fetchByIsbns`, parsing into a full `BookDetails`, error types, and mock-server tests. Title search, caching and the remaining work come in PR 2. PR 1 also includes the title-search types and documented placeholder methods so Kaley can code against the real signatures.

**Rationale:** The checkpoint (11/23) only needs valid ISBNs to produce an author column. The client is the critical path for Lucien's operation, so the smallest complete slice ships first. All five fields come back in the same response, so parsing all of them costs almost nothing.

**Alternatives considered:**
- *Whole client by Monday* — more risk for a checkpoint that doesn't need it, and it delays what Lucien is waiting on.
- *Author only* — saves almost nothing and makes Lucien integrate twice.
- *No placeholders in PR 1* — Kaley would code against her own stub until PR 2.

**Decision maker:** Andy

---

### 2. `BookDetails` shape

**Decision:** Keep the group's agreed fields, with one change: `Integer pageCount`, `null` when unknown (was `int`, 0 when unknown). Immutable, `subjects` never null, unknown text fields are empty strings.

**Rationale:** With `0` meaning unknown, forgetting one check fills a column with fake "0"s. `null` cannot be mistaken for data.

**Alternatives considered:**
- *Keep `int pageCount` with 0* — no coordination, but relies on the operation remembering to blank out 0.
- *Return raw Open Library data (lists, raw dates)* — more flexible but rewrites an agreed interface days before the checkpoint.

**Decision maker:** Andy

---

### 3. Who batches

**Decision:** The operation (Lucien) splits ISBNs into batches. `fetchByIsbns` takes one batch of at most `MAX_BATCH_SIZE`, returns an entry for every ISBN passed (`null` = not found), and throws `OpenLibraryException` if the whole batch failed.

**Rationale:** Progress and cancel belong to the operation (dialog design decision #9). If the client looped over batches internally, the progress bar couldn't move and Cancel couldn't stop it, and one exception would mark every row as a network error.

**Alternatives considered:**
- *Client batches internally with progress callbacks and per-ISBN errors* — more code and a more complicated interface.
- *Client batches internally and throws on first failure* — one bad batch would stop the whole run.

**Decision maker:** Andy

---

### 4. HTTP layer

**Decision:** Reuse OpenRefine's `com.google.refine.util.HttpClient`.

**Rationale:** It already provides the throttle (minimum delay between requests), retries of 429/503 honouring `Retry-After` with exponential backoff otherwise, timeouts and proxy support, and "Add column by fetching URLs" uses it. Following the codebase's conventions matters for review.

**Alternatives considered:**
- *JDK `java.net.http.HttpClient` with our own throttle and backoff* — more code and tests, and a different pattern from the rest of OpenRefine.
- *Apache HttpClient 5 directly* — mostly duplicates `HttpClient`.

**Decision maker:** Andy

---

### 5. Package

**Decision:** New package `com.google.refine.openlibrary` in `main` (`main/src/com/google/refine/openlibrary/`), tests in `main/tests/server/src/com/google/refine/openlibrary/`.

**Rationale:** Keeps everything about Open Library in one place, separate from operation classes, next to the operation that uses it, where `MockWebServer` and TestNG are already set up.

**Alternatives considered:**
- *`com.google.refine.operations.column`* — that package holds operations only.
- *`modules/core`* — core is general infrastructure, not code for one feature.
- *A separate extension like Wikibase* — most isolated, but the dialog is already built into core's menu and translation files; moving it would rework every branch.

**Decision maker:** Andy

---

### 6. Construction and test seam

**Decision:** One concrete `OpenLibraryClient` class. The no-argument constructor reads the base URL from the Java system property `refine.openlibrary.url` (default `https://openlibrary.org`). Other constructors take the base URL (and an `HttpClient`) directly for tests. Other branches fake the client with Mockito.

**Rationale:** The client's own tests and other branches' unit tests are covered by an injectable base URL and Mockito (already used in 39 test files in `main`). The system property is the only way to point the *running* app at a fake Open Library: Cypress's `cy.intercept` only sees browser requests, not the Java backend's calls. `-Drefine.*` system properties are an existing OpenRefine convention (`refine.ini`, `GetVersionCommand`).

**Alternatives considered:**
- *A Java interface plus an implementation* — easier hand-written fakes, but an extra abstraction with only one real implementation; Mockito already mocks concrete classes.
- *No system property* — no way to run end-to-end tests or demos against a mock server.

**Decision maker:** Andy

---

### 7. Contact email and request rate

**Decision:** The contact email is a user preference, `openlibrary.contact` (Preferences page now; possibly an optional field in the dialog later). It is never stored in an operation's JSON. With a contact, the User-Agent is `OpenRefine/<version> (<contact>)` and requests are at least ~350 ms apart; without one it is `OpenRefine/<version>` at 1000 ms. Spaces around the contact are trimmed. A contact that is not printable ASCII, contains `(`, `)` or `\`, or is longer than 200 characters is not sent at all, and a warning is logged without the contact: removing characters could turn it into someone else's address (e.g. `josé@` → `jos@`, Kaley's review of PR #27). Before that review, such characters were removed and long contacts were cut. With a contact, the waits before the 3 retries of a 429 or 503 without `Retry-After` are about 0.35 s, 0.7 s and 1.4 s (1 s, 2 s and 4 s without one); a test measures them.

**Rationale:** Open Library allows 3 requests/second with a contact and 1 without. No personal email is committed, each OpenRefine user identifies as themselves, and operation JSON (saved in project history and exports that people share) never contains it.

**Alternatives considered:**
- *A dialog field sent as an operation parameter* — simplest, but leaks the email into history and exports.
- *System property only* — only someone editing `refine.ini` could set it.
- *Hard-code a member's or team email* — public in the repo and wrong for every other user.
- *Never send a contact* — breaks a promise in the proposal.

**Decision maker:** Andy

---

### 8. Input contract

**Decision:** Callers pass clean ISBNs (digits only, uppercase `X` allowed last in an ISBN-10, no hyphens or spaces). The client checks the shape (not the checksum), removes duplicates, and returns an ordered, unmodifiable map keyed by exactly the strings passed. Bad input (null, wrong shape, more than 50 entries) throws `IllegalArgumentException`, which is deliberately *not* an `OpenLibraryException`.

**Rationale:** Lucien's branch already owns ISBN validation and cleanup, so doing it twice could disagree. A caller bug shouldn't show up as "Network error" in the status column.

**Alternatives considered:**
- *Client accepts raw cell text and cleans it* — duplicates Lucien's cleanup.
- *Also convert ISBN-10 ↔ 13 and look up both* — Open Library accepts either, so it doubles requests for nothing.

**Decision maker:** Andy

---

### 9. Error detail

**Decision:** One checked `OpenLibraryException` with a `Kind`: `TIMEOUT`, `CONNECTION_FAILED`, `RATE_LIMITED`, `SERVER_ERROR`, `HTTP_ERROR`, `BAD_RESPONSE`, `INTERRUPTED`. It carries the status code, request URL, batch size, the first 500 characters of the body and the cause, plus `isServiceUnavailable()`. The client logs every failure at WARN through SLF4J and never logs request headers (the User-Agent contains the user's email). On interrupt it restores the thread's interrupt flag.

**Rationale:** Andy wanted the backend and logs to be as detailed and precise as possible while users see something simple ("Network error"). Kinds also let tests assert exact failures and let the operation treat a cancel differently from a failure.

**Alternatives considered:**
- *A subclass per kind* — same information, more classes and longer catch blocks.
- *Message-only exception* — tests would match strings, and a cancel would look like a failure.

**Decision maker:** Andy

---

### 10. Mapping Open Library's fields

**Decision:** Use only what Open Library states, never guess:
- author / publisher: first entry with a non-blank `name`, trimmed, else `""`;
- year: first four-digit year from 1000 to 2099 in the free-text `publish_date`, else `""`;
- page count: `number_of_pages` if it is a positive whole number, else `null` (`pagination` is ignored);
- subjects: the non-blank `subjects[].name` values, in order.

**Rationale:** Real records are messy: `publish_date` values include `"2009"`, `"Aug 30, 2012"`, `"1968-01-01"`, `"c1985"`, `"[1999?]"`, and `pagination` can disagree with `number_of_pages` (Gatsby: 208 vs "134"). A librarian would rather see a blank than a confidently wrong value; judgment calls are better made by the user afterwards with OpenRefine's own tools (facets, clustering, GREL, "Split multi-valued cells").

We checked for something to reuse: OpenRefine's `CalendarParser` (behind GREL's `toDate()`) fails on bare years like `"2009"` (the most common Open Library format), `"May 2001"`, `"2004-09"`, `"c1985"` and `"[1999?]"`, because it parses full dates. A simple year pattern handles all of them.

**Alternatives considered:**
- *Fill gaps* (page count from `pagination`, extra subject lists, all authors joined) — more filled cells, some silently wrong.
- *Store `publish_date` as-is* — the "year" column would hold `"Aug 30, 2012"`.

**Decision maker:** Andy

---

### 11. Batch size

**Decision:** `MAX_BATCH_SIZE = 50`, a public constant the operation reads.

**Rationale:** A live check showed Open Library accepts 100 ISBNs in one request (a 1,964-character URL), but real records cost time per ISBN. 50 keeps URLs short, progress and cancel responsive, and a failed batch affects only 50 rows, while 1,000 rows take 20 requests (~20 s without a contact, ~7 s with one).

**Alternatives considered:**
- *100* — half the requests, slower batches, a failure hits 100 rows.
- *20* — very smooth progress but slow without a contact.

**Decision maker:** Andy

---

### 12. Caching (PR 2)

**Decision:** One shared, app-wide cache (Guava): keyed by base URL + ISBN (or title), about 10,000 entries, entries expire after 1 hour, stores found and not-found results but never errors, injected through the constructor so each test gets its own.

**Rationale:** Open Library returns all five fields at once, so running the operation again (e.g. to add Subjects you forgot, or after undo with new column names, or on a second project) is instant. Including the base URL in the key keeps mock and real results apart. This departs from "Add column by fetching URLs", which caches per run; that difference is deliberate.

**Alternatives considered:**
- *Per-run cache* — matches the existing convention and has no shared state, but every re-run fetches everything again.
- *No cache in the client* — the "we cache" promise in the proposal would depend on another branch's loop.

**Decision maker:** Andy

**Implemented in PR 2** (`OpenLibraryCache`, branch `ol-client-pr2`), as decided:
- Keys: base URL + bibkey (`ISBN:…` or `OLID:…`) for records; base URL + trimmed title + preference + language (`""` for any) + limit for searches.
- A batch asks only for the identifiers that are not cached, and still returns an entry for every identifier, in input order. A fully cached batch sends no request.
- Errors are never cached, and neither is a call cancelled while its request was in flight. A cancel is still reported (`INTERRUPTED`) when everything is cached, so a cached call behaves like any other.
- An entry expires one hour after it was stored; reading it does not make it last longer.

One change to how tests get their cache: the constructor that takes an `HttpClient` now has *no* cache, and a new constructor `OpenLibraryClient(baseUrl, contact, httpClient, cache)` takes one. Many existing tests (here and in Lucien's operation tests) call one client twice and count the requests, so a cache per client would break them. The production constructors (`new OpenLibraryClient()` and `(baseUrl, contact)`) use the app-wide instance.

---

### 13. Title search design (PR 2)

**Decision:** `searchByTitle(title, EditionPreference, languageCode, limit)` returns lightweight `BookCandidate`s: work fields (`workKey`, `title`, `authorNames`, `firstPublishYear`, `editionCount`, `readerCount`) and the exact edition that would be fetched (`editionKey`, `editionPublishDate`, `editionPublisher`, `editionLanguage`). `EditionPreference` is `BEST_MATCH`, `NEWEST` (`editions.sort=new`) or `OLDEST` (`editions.sort=old`). Details for the chosen edition come from `fetchByEditionKeys`, which works exactly like `fetchByIsbns` (Books API with `OLID:` keys).

**Rationale:** Live checks showed search results are *works* with summary fields across all editions (228 publishers and 249 mixed-format dates for one Hobbit work), while `editions.sort` picks a specific newest or oldest edition in the same request and the Books API accepts that edition id directly. So title rows get exactly the same columns as ISBN rows, and the picker can show the edition being fetched. Popularity (`readinglog_count`) only exists per work, so `readerCount` helps pick the right work but cannot pick an edition. This makes "edition preference", first on the group's cut list, cheap enough to keep.

**Alternatives considered:**
- *Candidates carry full details, no second fetch* — values wouldn't match the ISBN path and would bloat the operation JSON.
- *Pick an ISBN from the work's `isbn` list* — that list (726 ISBNs for The Hobbit) is in no meaningful order.

**Decision maker:** Andy

**Implemented in PR 2**, as decided. `fetchByEditionKeys` shares its code with `fetchByIsbns`: same input checks (a clean key is `OL`, ASCII digits, `M`), same result map, same errors, with `OLID:` bibkeys. `searchByTitle` sends `GET /search.json` with `title`, `fields`, `editions.sort` (`new` / `old`, none for best match), `language` (only when given) and `limit`.

Input rules, like the ISBN contract (a caller bug is an `IllegalArgumentException`): a null or blank title, a null preference, a language code that is not three lowercase letters, or a limit outside 1–100 (`MAX_SEARCH_LIMIT`). Spaces round the title are ignored. A null or blank language means any language. A work with no edition key that `fetchByEditionKeys` would accept is left out, so fewer than `limit` candidates can come back.

Live checks on 2026-11-22 (6 requests, saved as fixtures in `main/tests/data/openlibrary/`):
- The client asks for `fields=key,title,author_name,first_publish_year,edition_count,readinglog_count,editions,editions.key,editions.publish_date,editions.publisher,editions.language`. In all 12 results we got, each work had exactly one edition under `editions.docs`, with those four edition fields. (We did not try other field lists.)
- Edition fields are lists (`"publisher": ["Norma"]`); the client takes the first non-blank entry. Keys have prefixes (`/works/OL27482W`, `/books/OL6363476M`); the client removes them.
- `editions.numFound` can be lower than `edition_count` (435 vs 482 for The Hobbit).
- Author lists can repeat names and carry spaces (`"Bram Stoker "` in a 30-name Dracula omnibus). Names are trimmed and kept in order, repeats included.
- The Books API accepts `bibkeys=OLID:…` and leaves out unknown keys, as for ISBNs.

One search result (Hobbit, `editions.sort=old&language=eng`):

```json
{"author_name": ["J.R.R. Tolkien"], "edition_count": 482, "first_publish_year": 1937,
 "key": "/works/OL27482W", "title": "The Hobbit", "readinglog_count": 5405,
 "editions": {"numFound": 200, "start": 0, "numFoundExact": true,
   "docs": [{"key": "/books/OL6363476M", "language": ["eng"],
             "publisher": ["G. Allen & Unwin"], "publish_date": ["1937"]}]}}
```

---

### 14. Language restriction (PR 2)

**Decision:** `searchByTitle` takes an optional three-letter language code (`"eng"`, `"spa"`, …; `null` = any), sent as `language=`. Kaley decides what the UI offers (suggested: a dropdown defaulting to English).

**Rationale:** Without it, "newest edition" is often a translation (two of three Hobbit works came back Spanish). A live check showed `language=eng` restricts the chosen edition to English; `lang=en` did not.

**Alternatives considered:**
- *Always English* — wrong for the many non-English OpenRefine users.
- *No restriction* — an automatic single match could quietly be a translation.

**Decision maker:** Andy

**Implemented in PR 2**, as decided. The live check on 2026-11-22 confirmed it: without a language, "newest" gave Spanish editions for two of three Hobbit works again; with `language=eng`, fewer works matched (156 instead of 225) and every chosen edition was English (the oldest is the 1937 Allen & Unwin first edition). Codes are Open Library's MARC codes, e.g. `chi` for Chinese.

---

### 15. Open Library slow or down

**Decision:** Add a backwards-compatible constructor `HttpClient(delay, retryInterval, timeoutSeconds)` to core (existing constructors keep 60 s); the Open Library client uses 30 s. Proposed to the group: the operation stops after 3 batches in a row where `isServiceUnavailable()` is true and marks the remaining rows "Network error".

**Rationale:** With the hard-coded 60 s timeout, a hanging Open Library would stall a 1,000-row run (20 batches) for about 20 minutes, and Cancel may wait for the current timeout. With 30 s plus the stop rule, the worst case is about 1.5 minutes. The stop rule bends the group's "failures never stop the run" decision, so it needs group agreement.

**Alternatives considered:**
- *Only the stop rule, no core change* — worst case about 3 minutes, Cancel can still wait 60 s.
- *Change nothing* — the feature looks broken for 20 minutes when Open Library hangs.

**Decision maker:** Andy

---

### 16. Tests

**Decision:** Saved real Open Library responses, trimmed to the fields we use, in `main/tests/data/openlibrary/`, served by OkHttp `MockWebServer`; the suite never calls the live API. PR 1 covers request format, User-Agent, the result map, field rules, every error kind, input checks, the base-URL setting and the new `HttpClient` timeout. A one-line `curl` against the live API goes in the setup notes instead.

**Rationale:** "Tests that pretend to be Open Library" are an explicit grading criterion and the group agreed not to cut mock tests. Saved real responses stay close to what Open Library actually returns.

**Alternatives considered:**
- *JSON written as strings in the tests* — used only for small edge cases; for whole responses it drifts from reality.
- *An opt-in live test* — nice to have later; someone has to remember to run it.

**Decision maker:** Andy

---

### 17. Branches, PRs and shared docs

**Decision:** Branch `ol-client` from `project` for PR 1; PR 2 comes later from a new branch off `project`. `GroupProject/AGENTS.md` is the living handoff document: anything that needs another member's input or affects their code is recorded there (agreed interfaces, configuration, a Handoffs table). PR 1 creates this `design.md` even though Nicole's PR #25 also creates it; the merge conflict will be resolved when the second PR merges.

**Rationale:** Lucien needs real code in `project` before the checkpoint. Four people work in parallel and their agents read AGENTS.md first.

**Decision maker:** Andy

---

### 18. Build process

**Decision:** Claude implements and commits; then runs `checked-build` at the quick level and fixes what it finds; then Andy runs `checked-build` at a higher level.

**Decision maker:** Andy

---

### 19. Review round: what changed after further testing

A larger `checked-build` run found the following. These were fixed without needing a decision, because the spec or plain sense says what should happen:

- An interrupt that arrives as the connection is being leased surfaced as an unchecked `CancellationException`; `HttpClient` now reports it as `InterruptedIOException` and keeps the interrupt flag.
- A response snippet could end in half an emoji; it is now cut on a character boundary.
- Names made only of no-break spaces (common in data copied from web pages) were returned as authors/publishers/subjects; they now count as blank.
- A base URL with a space in the host or an invalid port was accepted and then failed on the first request with an unchecked exception; it is now rejected when the client is created, and an invalid `refine.openlibrary.url` setting gets a message that names the setting.
- A UTF-8 byte order mark before the JSON is ignored; `number_of_pages` written as `208.0` gives 208; a bad 2xx response reports its real status (e.g. 204) instead of 200.

Later testing and review also found:

- A response whose `Content-Type` names a charset that is not a legal name (e.g. `charset='utf-8'`, in quotes) made `fetchByIsbns` throw an unchecked `IllegalCharsetNameException`; it is now a `BAD_RESPONSE` with the response's status. A legal but unknown charset name is still read as UTF-8.
- An `http.nonProxyHosts` entry with `*` at both ends (e.g. `*.any.*`) dropped the character before the last `*`, so it matched hosts it should not (`*.any.*` also matched `x.anyhost.com`). This bug predates our branch; the fix is one character in `HttpClient`, which PR 1 already changes.

**Decision maker:** Andy (fixes recommended by Claude)

---

### 20. Blank or invalid proxy settings

**Decision:** Fix in PR 1: a blank or unparseable `http.proxyHost` / `http.proxyPort` means "no proxy" (with a warning) instead of making `HttpClient`'s constructor throw.

**Rationale:** A line like `-Dhttp.proxyPort=` in `refine.ini` made every HTTP feature fail, including this one. The bug predates our branch, but our client depends on it and the fix is small.

**Alternatives considered:** *Leave it for a separate fix* — out of PR 1's scope, but the feature would crash in that setup.

**Decision maker:** Andy

---

### 21. Very long `Retry-After`

**Decision:** When a 429/503 asks to wait more than 60 s (`HttpClient.MAX_RETRY_AFTER_SECONDS`), don't retry: the error goes back to the caller at once (`RATE_LIMITED` / `SERVER_ERROR`). Waits up to 60 s are still honoured. This applies to every `HttpClient` user.

**Rationale:** `Retry-After: 3600` made each of the 3 retries wait an hour, so a run looked frozen unless cancelled. Giving up respects the server's request (we don't come back early) and keeps the run moving.

**Alternatives considered:**
- *Cap the wait at 60 s and retry anyway* — retries earlier than the server asked.
- *Keep honouring any wait* — the user can cancel, but nothing shows why it stopped.

**Decision maker:** Andy

---

### 22. Cancel during an in-flight request, and the throttle across runs

**Decision:** Both are documented now and handled in PR 2:
- Cancelling while a request is already in flight waits for the response (normally the 1–2 s a batch takes) or, if the server hangs, the 30 s timeout. PR 2 can add abort-on-cancel.
- Each client has its own throttle, so two runs started back to back (e.g. on two columns) send their first requests about 1 ms apart. PR 2 shares one `HttpClient` app-wide, alongside the shared cache, so the 1 s / 350 ms spacing holds across runs.

**Rationale:** Blocking socket reads ignore interrupts, so prompt abort needs a new mechanism in core. Sharing the client fits naturally with the shared cache already planned for PR 2. Neither affects correctness of results.

**Alternatives considered:** *Abort on cancel now* (a watchdog in `HttpClient`); *share the client now* (needs the throttle made thread-safe).

**Decision maker:** Andy

**The throttle part is implemented in PR 2.** `HttpClient`'s throttle is now thread-safe: a request waits out the delay while it holds a fair lock, so threads that share one client take turns. A thread that finds the lock free takes it at once, so a client used from one thread ("Add column by fetching URLs") behaves exactly as before. A thread that waits for another one's turn can still be cancelled at once. The production Open Library clients share one `HttpClient` per request rate: one for 350 ms (a contact is sent) and one for 1000 ms (none). The no-argument constructor still reads the contact each time, so a changed preference picks the other rate.

Abort-on-cancel for a request in flight is not done: cancel still waits for the response or the 30 s timeout.

---

### Known limitations (`ol-client`)

- Cancel during the wait between requests now stops at once: `ol-client` changed `HttpClient`'s throttle to restore the interrupt flag and throw `InterruptedIOException` instead of silently sending the request (it used to swallow the interrupt). This also makes "Add column by fetching URLs" stop sooner on cancel. Since PR 2 this also holds while a thread waits for another thread's turn. Cancel during a request that is already in flight still waits for the response or the 30 s timeout, because blocking socket reads ignore interrupts; the client then discards the response and reports `INTERRUPTED`.
- Production clients share one throttle per request rate (decision 22). The two rates are separate throttles, so if the contact preference changes while a run is going, a new run at the other rate does not wait for it. A client made with `(baseUrl, contact, httpClient)` uses the `HttpClient` it is given, and no cache.
- One malformed record in a batch (e.g. a record that is not a JSON object) makes the whole batch a `BAD_RESPONSE`, so up to 50 rows get "Network error". The same goes for one malformed result in a search.
- A contact that would have to be changed to fit in the User-Agent header (not printable ASCII, e.g. `josé@example.org`; `(`, `)` or `\`; more than 200 characters) is not sent at all, and requests use the slower rate without a contact. A warning is logged without the contact (since commit c763e18; before that, such characters were removed).
- Results stay cached for an hour, so a record that someone fixes on Open Library shows the fix only after that, or after a restart.
- Two calls for the same uncached identifier at the same moment (e.g. two runs) both send a request; the cache does not make one wait for the other.
- `OLDEST` can pick a later printing whose record stores the work's original publication year (e.g. a Del Rey paperback dated 1937).
- `0000000000` returns a real (junk) Open Library record, so it must not be used as a "not found" example; tests use `9799999999990`.
- The client checks ISBN shape, not checksums; checksum validation is in the operation.

---

## Book Operation Design Decisions (`book-operation` branch, owner: Lucien)

The following decisions come from a design review between Lucien and Claude (Claude Code) on 2026-11-20. Claude read the code on `ol-client` and `book-dialog` and the existing "Add column by fetching URLs" operation, then proposed a design. Lucien described the checkpoint demo and confirmed Claude's proposals for decisions 1–4. Entries marked **Claude's call** were proposed by Claude and later reviewed and approved by Lucien. The current status of each item under "Open questions" is recorded below.

### ISBN mode & operation flow

```mermaid
sequenceDiagram
    actor User
    participant Dialog as Add book details dialog
    participant Review as InvalidIsbnReview
    participant EditCmd as EditOneCellCommand
    participant Cmd as AddBookDetailsCommand
    participant Op as BookDetailsOperation
    participant Client as OpenLibraryClient

    User->>Dialog: Open on ISBN column
    Note over Dialog: Validates visible rows via InvalidIsbnReview.kind
    opt User clicks "Review invalid ISBNs"
        Dialog->>Review: show(invalidRows)
        Review->>User: Step through invalid ISBNs one by one
        User->>Review: Save fix (valid ISBN)
        Review->>EditCmd: POST edit-one-cell (1 Undo per fix)
        Review-->>Dialog: Close and recount warning
    end

    User->>Dialog: Choose fields and click Fetch details
    Dialog->>Cmd: POST add-book-details (fields, engineConfig)
    Cmd->>Op: Create BookDetailsOperation and start LongRunningProcess
    Note over Op: Filter matching rows, tidy/validate with IsbnCleaner, deduplicate
    loop Each batch of up to 50 distinct ISBNs
        Op->>Client: fetchByIsbns(batch)
        Client-->>Op: Map of ISBN to BookDetails or null
    end
    Op-->>User: Apply one MassChange of ColumnAdditionChanges (1 Undo)
```

---

### 1. Checkpoint demo

**Decision:** On an ISBN column, the user opens Edit column → Add book details…, keeps Author checked and clicks Fetch details. The dialog closes, OpenRefine's progress bar runs, and an `author` column appears next to the ISBN column. Undo removes it. Invalid ISBNs are skipped: no lookup, blank cell.

**Rationale:** This is the group's checkpoint goal ("ISBN path works end-to-end, author column appears, invalid ISBNs skipped"). It uses every layer once: Nicole's dialog, this branch's command and operation, and Andy's client.

**Decision maker:** Lucien (demo); group (checkpoint goal)

---

### 2. All five fields from the start

**Decision:** At the checkpoint, the operation already writes every field the dialog asks for (author, publisher, year, page count, subjects), not only author.

**Rationale:** All five fields come back in the same Books API response, so the extra cost is a few lines of mapping. The operation's JSON is saved in project history; settling its format now avoids changing it after the checkpoint.

**Alternatives considered:**
- *Author only for the checkpoint* — a little less code now, but the JSON and the tests change again later.

**Decision maker:** Lucien (proposed by Claude)

---

### 3. Before and after the checkpoint

**Decision:** Build the core ISBN path first (command, operation, registration, ISBN cleanup and validation, batching, progress and Cancel, undo, unit tests), then add the status column (PR #28) and title mode (PR #30).

For the initial checkpoint slice on `feat/book-operation`, title mode was deferred and refused by the command until the `titleEditions` contract with Kaley and `fetchByEditionKeys` (Andy's planned PR 2) were ready. Both were subsequently implemented and merged in PR #30 (see decision 15 and "Title Search and Picker: what was built" below).

**Rationale:** Progress and Cancel come almost for free from copying how "Add column by fetching URLs" runs in the background (`LongRunningProcess`). Deferring title mode until the picker contract was settled avoided guessing operation parameters and rewriting the saved JSON later.

**Decision maker:** Lucien (scope proposed by Claude; title mode deferred for the checkpoint and built in PR #30)

---

### 4. Real Open Library for the demo, mock server for tests

**Decision:** The demo calls the real `https://openlibrary.org`. Automated tests never call it: they use a Mockito mock of `OpenLibraryClient`, or Andy's client pointed at OkHttp `MockWebServer`.

**Rationale:** Open Library needs no key, so the demo needs no setup. "Tests that pretend to be Open Library" are a grading criterion, and tests must not depend on the network.

**Decision maker:** Lucien (proposed by Claude)

---

### 5. ISBN cleanup and validation

**Decision:** Before any request, the operation checks that each ISBN is a valid ISBN-10 or ISBN-13: the right format **and** a correct check digit. For each cell in the source column:

1. Take the cell value as text. This includes numbers, e.g. `9780306406157` imported as a number. Blank cells are not looked up and do not count as invalid.
2. Tidy the text:
   - normalise it to Unicode NFKC, which turns full-width digits (`９７８…`) into ASCII digits;
   - remove a leading `ISBN`, `ISBN-10` or `ISBN-13` label, with or without a colon (`ISBN: 978…`);
   - remove every kind of dash (`\p{Pd}`: hyphen, en dash, …) and every kind of space, including no-break spaces;
   - make a final `x` uppercase.
3. Validate the result with Apache Commons Validator: `ISBNValidator.getInstance(false).validate(...)`. It checks both forms:
   - ISBN-10: nine digits, then a digit or `X`, with a mod-11 check digit;
   - ISBN-13: starts with 978 or 979, thirteen digits, with a mod-10 check digit (weights 1 and 3).

   `commons-validator` 1.11.0 is already a dependency of core. `false` keeps an ISBN-10 as an ISBN-10 instead of converting it.
4. If the ISBN is valid, the result is the lookup key for `fetchByIsbns`. If not, the row is "Invalid ISBN" and is not looked up.

**Rationale:**
- `fetchByIsbns` checks only the shape (10 or 13 characters, digits, uppercase `X` last) and throws `IllegalArgumentException` for anything else (`ol-client` decision 8).
- Open Library itself only removes hyphens from an ISBN (`split_key` in `openlibrary/plugins/books/dynlinks.py`) and does not check the check digit. A live check on 2026-11-20 showed that it finds nothing for a lowercase `x` (`080442957x`) or a space (`978 0743273565`). So step 2 is needed for correct results, not only to satisfy Andy's client.
- The check digit is what catches typos: a mistyped digit still has the right format. Without the check, a typo goes to Open Library and comes back as "Not found", or matches a junk record (`0000000000` does, see `ol-client` known limitations), instead of "Invalid ISBN".
- `ISBNValidator` on its own rejects a lowercase `x`, hyphens in non-standard places (`978-0306406157`), en dashes, no-break spaces, `ISBN:` labels and full-width digits (tested 2026-11-20), so step 2 runs first.
- The dialog's own check (Nicole) is only a warning: it sees only the rows on the current page, and the operation must also work when it is replayed from history without the dialog.

**Alternatives considered:**
- *Check the format only (length and characters)* — misses typos, which then show up as "Not found".
- *Write the ISBN-10 and ISBN-13 check-digit code ourselves* — about 30 lines plus tests that repeat a library already on the classpath.
- *Convert every ISBN-10 to ISBN-13 (`getInstance(true)`)* — Open Library already matches either form to the same record. A live check on 2026-11-20 found Gatsby's record (which stores only its ISBN-13) from its ISBN-10, and Tom Sawyer's record (which stores only its ISBN-10) from its ISBN-13. Converting would only save a batch slot when a dataset lists one book in both forms. Keeping the form in the cell makes error logs easier to match to rows.
- *Rely on the dialog's check* — misses rows that are not on screen, and does not run on replay.

**Decision maker:** Lucien (check both ISBN-10 and ISBN-13, format and check digit, before any lookup); Claude's call (tidying rules, `ISBNValidator`, not converting to ISBN-13); group (the operation owns validation, `ol-client` decision 8)

---

### 6. Command and operation

**Decision:** Follow the structure of "Add column by fetching URLs":

- `AddBookDetailsCommand extends EngineDependentCommand` in `main/src/com/google/refine/commands/column/`, registered in `main/webapp/modules/core/MOD-INF/controller.js` as `add-book-details` (the name Nicole's dialog posts to).
- `BookDetailsOperation extends EngineDependentOperation` in `main/src/com/google/refine/operations/column/`, registered in the same file with `OR.registerOperation(module, "add-book-details", …)`.
- The lookup runs in a `LongRunningProcess` subclass, like `ColumnAdditionByFetchingURLsProcess`.

The dialog sends `baseColumnName`, `lookupMode`, `fields` (JSON), `addStatusColumn`, `statusColumnName`, `invalidIsbnAction`, `columnInsertIndex`, and the engine configuration. The command uses `baseColumnName`, `lookupMode`, `fields`, `addStatusColumn`, `statusColumnName` and the engine configuration. It accepts `invalidIsbnAction` only as `"skip"` (or no value) and refuses anything else, so a future `"review"` never skips rows without saying so; it ignores `columnInsertIndex` (see decisions 7 and 8). In title mode it also reads `titleEditions`, the books chosen in Kaley's picker (decision 15). The dialog's `editionPreference` and `language` are only for Kaley's title search, so the command does not read them.

**Rationale:** Reviewers already know this structure, and Nicole's dialog already posts in this shape.

**Decision maker:** Claude's call (class names from `GroupProject/AGENTS.md`; command name from Nicole's dialog)

---

### 7. Operation JSON

**Decision:** The operation is saved in history as:

```json
{
  "op": "core/add-book-details",
  "engineConfig": { "facets": [], "mode": "row-based" },
  "baseColumnName": "isbn",
  "lookupMode": "isbn",
  "fields": [
    { "field": "author", "column": "author" },
    { "field": "pageCount", "column": "page_count" }
  ],
  "addStatusColumn": false,
  "statusColumnName": ""
}
```

`field` is one of `author`, `publisher`, `year`, `pageCount`, `subjects`, `title`, `isbn13` (the last two: decision 16): the keys the dialog sends. These are never stored: the user's contact email (`ol-client` decision 7), `invalidIsbnAction` (see open question 3) and `columnInsertIndex` (see decision 8). In title mode the JSON also has `"titleEditions": {"the great gatsby": "OL1M", …}` (decision 15), so title rows are replayed without searching again. ISBN-mode JSON has no `titleEditions` key.

The operation also implements `getColumnsDiff()`, `getColumnDependenciesWithoutEngine()` and `renameColumns()`, as `ColumnAdditionByFetchingURLsOperation` does, so that history and saved recipes handle renamed columns.

**Rationale:** The keys match what the dialog already sends, so the command copies them through.

**Decision maker:** Claude's call

---

### 8. Adding several columns in one step

**Decision:** One `ColumnAdditionChange` per new column, wrapped in one `MassChange`. This makes one history entry: one Undo removes all the new columns. The columns go directly after the source column, in the dialog's order (book title or ISBN-13 from decision 16, author, publisher, year, page count, subjects, then the status column). The process works out the positions when the run finishes (source column position + 1, + 2, …). The command ignores `columnInsertIndex`, which the dialog sets to the same "source + 1" anyway.

**Rationale:** `ColumnAdditionChange` is the change "Add column by fetching URLs" already uses. It stores only the new cells and keeps column groups correct. `MassChange` applies a list of changes as one history entry and undoes them in reverse order; `RowStarOperation` already uses it this way. Working out the positions at run time means a replayed operation puts the columns next to its source column, even in a project where that column is somewhere else.

**Alternatives considered:**
- *`ColumnSplitChange` with `removeOriginalColumn = false`* — one change and it places the columns itself, but it keeps a full copy of every affected row before and after (in memory and in the history file), where `ColumnAdditionChange` keeps only the new cells.
- *Several `ColumnAdditionChange`s without `MassChange`* — one history entry, and one Undo, per column.
- *A new `Change` class* — more code to test for the same behaviour.
- *`DataExtensionChange` (used by reconciliation)* — it can add rows for multi-valued results, which we do not need.

**Decision maker:** Claude's call

---

### 9. Rows, batching, progress and Cancel

**Decision:**

- Only rows that match the current facets are processed, as in "Add column by fetching URLs".
- The operation collects the distinct cleaned ISBNs first, splits them into batches of `OpenLibraryClient.MAX_BATCH_SIZE` (50), and sends one batch per `fetchByIsbns` call. Rows with the same ISBN share one lookup.
- Progress is the number of batches done divided by the total number of batches. The process checks `_canceled` between batches.
- On Cancel, `LongRunningProcess.cancel()` interrupts the thread, and Andy's client throws `OpenLibraryException` with kind `INTERRUPTED`. The process stops, writes nothing and adds no history entry. Cancel during a request can take up to 30 s (the client's timeout).
- A `protected` factory method creates the client, so tests can substitute a Mockito mock or a client pointed at `MockWebServer`. Each run uses one client.

**Rationale:** These follow Andy's handoffs in `GroupProject/AGENTS.md`: the operation owns batching so that progress and Cancel work (`ol-client` decision 3), duplicates are removed first so counts are right, and a factory method makes the client replaceable in tests.

**Decision maker:** Claude's call, following Andy's handoffs

---

### 10. Writing results

**Decision:**

| Result for a row | Data cells | Status column |
|---|---|---|
| Found | Author, publisher, title and ISBN-13 as text; year and page count as numbers; subjects joined into one cell with `| ` (decision 14). A missing value, e.g. `getPageCount() == null`, gives a blank cell. | `OK` |
| Not in Open Library (`null`) | Blank | `Not found` |
| Its batch failed (`OpenLibraryException`, not `INTERRUPTED`) | Blank; the run continues | `Network error` |
| Invalid ISBN | Blank; never looked up | `Invalid ISBN` |
| Blank source cell | Blank | Blank |

**Rationale:** The group decided that failures never stop the run. The status values come from `book-dialog` decision 10, and the mapping comes from Andy's handoffs. Year and page count are stored as numbers so that numeric facets and sorting work without `toNumber()`.

**Alternatives considered:**
- *Store year and page count as text* — simpler, but forces users to run `toNumber()` before numeric facets or range sorting work.
- *Write `"Blank"` in the status column for blank source cells* — noisier when filtering for real failures (`Not found`, `Network error`, `Invalid ISBN`).

**Decision maker:** group (failures, status values); Claude's call (numbers; blank status for a blank source cell)

---

### 11. Errors that stop the run before it starts

**Decision:** The process fails with a message, and adds no columns, when:

- the source column does not exist;
- a new column name already exists, or two new columns (fields or status) have the same name;
- no field is selected;
- no row that matches the facets has a valid ISBN (each one is blank or invalid). The message is "No matching row has a valid ISBN in column …". The status column is not added either, and nothing is sent to Open Library;
- `refine.openlibrary.url` is set to an unusable value (`new OpenLibraryClient()` throws `IllegalArgumentException`).

The operation refuses `lookupMode = "title"` without `titleEditions` ("Title lookup is not available yet"), so title mode requires the picker's mapping (built in PR #30). If `fetchByIsbns` throws `IllegalArgumentException`, that is a bug in this branch, so the run fails instead of writing "Network error".

**Rationale:** "Add column by fetching URLs" also fails on a name clash. The dialog does not check names, and a replayed operation never sees the dialog. A run with no valid ISBN used to add empty columns and a history entry without a message (Kaley's review of PR #28); a message tells the user why nothing happened.

**Alternatives considered:**
- *Add empty columns when no matching row has a valid ISBN* — silently creates empty columns and a history entry when the user likely selected the wrong column.

**Decision maker:** Claude's call; Lucien (fail when no row has a valid ISBN, 2026-11-22)

---

### 12. Tests

**Decision:** TestNG tests in `main/tests/server/src/com/google/refine/…`:

- ISBN cleanup and validation: hyphens, spaces, lowercase `x`, wrong check digit, wrong length, numeric cell values, blank cells.
- The operation with a mocked client: the columns appear with the right values; not found, network error and invalid ISBN give blank cells and the run continues; 120 distinct ISBNs make 3 calls; duplicate ISBNs are looked up once; Cancel adds no history entry; Undo removes all new columns; name clashes fail; a run with no valid ISBN fails and adds no columns; title mode looks up each chosen edition once and marks unmapped titles "Not found".
- `TitleNormalizer`: spaces, case, Unicode spaces, number cells, blank cells.
- JSON: the operation is written and read back, like the other operation tests.
- The command: dialog parameters build the expected operation; title mode without `titleEditions` is refused.
- One test through Andy's real client against `MockWebServer`, with `main/tests/data/openlibrary/books-api-two-isbns.json`.

Cypress end-to-end tests live in `main/tests/cypress/cypress/e2e/project/grid/column/edit-column/`: `book_details.cy.js` (12 tests) and `book_title_picker.cy.js` (4 tests) drive the dialog and title picker while stubbing `add-book-details` and `search-book-titles` with `cy.intercept`, and `invalid_isbn_review.cy.js` (9 tests) exercises the real `edit-one-cell` command and Undo against OpenRefine (see open question 4 for `-Drefine.openlibrary.url`).

**Decision maker:** Claude's call (that tests use a mock server: group)

---

### 13. Branches

**Decision:** On 2026-11-20, `origin/ol-client` was merged into `feat/book-operation` with a merge commit (`a744d17`) so the operation was built against Andy's real client, and `origin/book-dialog` was merged in (`9e01ec6`) so the menu item existed for the demo. Merging the branches conflicted in this file because both `ol-client` and `book-dialog` created it; every section was kept. PR #28 (`feat/book-operation`) was merged into `project` right after PR #27 (`ol-client`), followed by PR #25 (`book-dialog`), PR #30 (`title-mode`), and PR #29 (`book-title-picker`).

**Decision maker:** Lucien (merging both branches); Claude's call (a merge commit instead of a fast-forward; PR order)

---

### 14. Subjects separator

**Decision:** The subject names of a book are joined into one cell with `| ` (a vertical bar and a space), e.g. `Modern fiction| Traffic accidents| Classics`. The constant is `BookDetailsOperation.SUBJECTS_SEPARATOR`. To get one subject per row, use "Split multi-valued cells" with the separator `| `.

**Rationale:** Open Library subject names often contain commas (e.g. "Detective and mystery stories, American"), so a comma separator would break "Split multi-valued cells".

**Alternatives considered:**
- *`, `* — breaks subject names that contain a comma. (`book-dialog` decision 4 describes subjects in passing as "a long comma-separated list"; it does not set the separator.)
- *`; `* — the provisional value used until this decision.

**Decision maker:** group (2026-11-21)

---

### 15. Title mode: the `titleEditions` parameter

**Decision:** The operation takes the mapping Kaley proposed in her decision K11: `titleEditions`, a JSON object from normalized title to the Open Library edition key chosen in the picker. In title mode:

- Each row's title is normalized with `TitleNormalizer.normalizeTitle` (new, in `com.google.refine.openlibrary`, next to `IsbnCleaner`): spaces at both ends removed, runs of spaces collapsed, lower case, punctuation kept (Kaley's K6). A number cell such as `1984` is read as text.
- A row whose title has an entry is looked up by its edition key with `fetchByEditionKeys`, in batches of 50, with duplicates removed, exactly like ISBNs. The results are written as in decision 10.
- A title with no entry (no match, or skipped in the picker) gets blank cells and `Not found` in the status column (Kaley's K3 and K10). A blank title gets blank cells and a blank status.
- If no matching row has a title with an entry, the run fails with "No matching row has a title with a chosen book in column …" and adds no columns, as in ISBN mode (decision 11).
- `validate()` refuses title mode without `titleEditions`, a key that is not already normalized, a blank edition key, and `titleEditions` in ISBN mode.

Both `fetchByEditionKeys` (Andy's planned PR 2, built on `ol-client-pr2`) and the title picker (`title-mode`) were implemented and merged in PR #30.

**Rationale:** Storing the chosen edition keys makes undo and replay give the same result with no picker and no new searches (K11). One normalize helper for the search and the operation keeps their idea of "the same title" identical (K6).

**Decision maker:** Kaley (the mapping, K11); Lucien (agreed to `titleEditions`, 2026-11-22); Claude's call (the helper's name and package, the validation rules).

---

### 16. Book title and ISBN-13 fields (`book-title-isbn-fields` branch)

**Decision:** "Fields to fetch" offers one more field, the identifier that the source column does not have:

- In ISBN mode: **Book title**. The column name defaults to `book_title`.
- In title mode: **ISBN-13**. The column name defaults to `isbn_13`.

Each row shows only in its mode, at the top of the field list. A checked box in the hidden row is not sent. Both boxes are unchecked when the dialog opens. The new column goes first, before author.

The operation has two new field keys, `title` and `isbn13`. They come from the same Books API response as the other fields, so they add no requests:

| Field | Value | From the Books API record (`jscmd=data`) |
|---|---|---|
| `title` | Text | `title`, trimmed. `subtitle` is not added. Spaces inside the title are kept as Open Library has them. |
| `isbn13` | Text, 13 digits, no hyphens | The first entry of `identifiers.isbn_13` that `IsbnCleaner` finds valid. If there is none, the first valid entry of `identifiers.isbn_10`, converted to ISBN-13 (`IsbnCleaner.toIsbn13`). If there is none, a blank cell. |

`BookDetails` has two new values, `getTitle()` and `getIsbn13()`, which are empty strings when unknown. The five-argument constructor is kept and gives empty values for both.

**Rationale:**
- In ISBN mode the user has the ISBN but not the title, so the title tells them which book each row is. In title mode it is the opposite: the ISBN-13 identifies the chosen edition exactly, and other tools can use it.
- Unchecked by default: runs that do not use the new fields add the same columns as before, and the existing tests and saved recipes are unchanged.
- `book_title`, not `title`: book data often already has a `title` column, and the run fails when a new column name already exists (decision 11).
- Converting an ISBN-10 to ISBN-13: older editions often list only an ISBN-10, and the user asked for ISBN-13. A live check on 2026-11-22 showed that the Hobbit's record lists both forms and Gatsby's lists only the ISBN-13. The 1937 Hobbit edition (`OL6363476M`) has no ISBN, so it gets a blank cell.
- Skipping an entry with a wrong check digit: Open Library does not check the ISBNs it stores. The same `IsbnCleaner` rules as for the source column (decision 5) decide what is valid.
- Text, not a number: an ISBN is an identifier, not a quantity, and must not be shown as `9.78E12` or summed.

**Alternatives considered:**
- *Title with subtitle (`The Hobbit: or There and Back Again`)* — longer, and many records have no subtitle, so the column would be inconsistent.
- *Only `identifiers.isbn_13`, no conversion* — blank cells for every edition that lists only an ISBN-10.
- *Refuse `title` in title mode and `isbn13` in ISBN mode on the server* — the dialog already offers only the right field. Both fields work in both modes on the server, so a saved recipe can, for example, add the ISBN-13 form to an ISBN column. This needs no extra validation code.

**Decision maker:** Lucien (the two fields, each in its mode); Claude's call (unchecked by default, the column names, the position in the list, the ISBN-10 conversion, skipping invalid entries, text values, the title without its subtitle, the server accepting both fields in both modes).

---

### Open questions (`book-operation`)

1. **Subjects separator.** Decided by the group on 2026-11-21: `| `. See decision 14.

   **What the code does now (2026-11-22):** joins subject names with `BookDetailsOperation.SUBJECTS_SEPARATOR = "| "`.
2. **Stopping after repeated outages.** Andy's proposal (`ol-client` decision 15): stop after 3 batches in a row where `isServiceUnavailable()` is true, and mark the remaining rows "Network error".

   **What the code does now (2026-12-07):** for this release, the operation keeps the group's "failures never stop the run" rule and never stops early. Every batch is tried. A batch that fails with any `OpenLibraryException` except `INTERRUPTED` (the user's Cancel) marks its rows "Network error", and the run goes on (`BookDetailsOperation.BookDetailsProcess`). Each request still gets `HttpClient`'s retries of 429/503 and the 30 s timeout, so a full outage on a large column takes a long time (stopping early after repeated outages remains a future option). The title search does the same: a title whose search fails gets an `error` in the answer, and the other titles are still searched (`SearchBookTitlesCommand`). The picker then reports "Titles whose search failed, which stay blank".
3. **"Review before fetching" write-back** (`book-dialog` decision 8). Proposal: the review dialog saves corrected ISBNs with OpenRefine's existing `edit-one-cell` or `mass-edit` commands before it posts `add-book-details`. Then this operation never edits source cells, and `invalidIsbnAction` has no meaning on the server.

   **What the code does now (2026-12-07):** resolved and built in PR #35 (Kaley's K14–K18) using this exact proposal. The dialog's **Review invalid ISBNs** button opens `InvalidIsbnReview` (`invalid-isbn-review.js`), which fixes invalid ISBNs on the current page one at a time via OpenRefine's `edit-one-cell` command (one Undo per fix) and recounts the warning on close. `AddBookDetailsCommand` continues to accept `invalidIsbnAction` only as `skip` or empty and refuses any other value; the operation never edits source cells, and any remaining invalid ISBNs are skipped (with `"Invalid ISBN"` in the status column if enabled).
4. **Fake Open Library for the Cypress test.** The running app's backend calls Open Library itself, so `cy.intercept` cannot fake it. Wiring a mock HTTP server into CI via `-Drefine.openlibrary.url` (e.g. `JAVA_OPTIONS` in `refine.ini` for `.github/workflows/pull_request_e2e.yml`) would change the end-to-end setup for every member.

   **What the code does now (2026-12-07):** no mock server is used in the Cypress run, and no workflow sets `-Drefine.openlibrary.url`. `book_details.cy.js` and `book_title_picker.cy.js` stub the replies of OpenRefine's own `add-book-details` and `search-book-titles` commands with `cy.intercept`, so they test the dialog and the picker without calling Open Library. `invalid_isbn_review.cy.js` exercises the real `edit-one-cell` command and Undo against OpenRefine (no Open Library calls needed). The real client and the operation are tested together in Java against `MockWebServer` with saved responses (`BookDetailsProcessTests.fillsEveryFieldFromARealBooksApiResponse` and `fillsTitleFromARealBooksApiResponse`). The system property exists (`OpenLibraryClient.BASE_URL_PROPERTY`) for pointing a running OpenRefine at a mock.

---

### Known limitations (`book-operation`)

- An ISBN-10 that starts with `0` and was imported as a number has lost its leading zero (e.g. `306406152`). The operation reports it as invalid; it does not guess the missing digit.
- The ISBN-10 and ISBN-13 of the same book are sent as two separate ISBNs. Open Library returns the same record for both, so the result is the same; it only uses one more slot in a batch (see decision 5).
- A failed batch gives blank cells for up to 50 rows.
- The dialog's invalid-ISBN warning and **Review invalid ISBNs** dialog (`InvalidIsbnReview`, PR #35) share decision 5's rules and read cells by `cellIndex`, but they still see only the rows on the current page of the grid, so off-page invalid ISBNs are not included in the warning or review and are skipped by the operation. The operation does not depend on the dialog's check.

---

## Title Search and Picker Design Decisions (`book-title-picker` branch, owner: Kaley)

> Status: built. Building title mode is assigned to Lucien, who built it with Claude Code
> from this design (K1 to K13), together with Andy's planned PR 2 of the client. Both merged
> into `project` with #30. The next section, "Title Search and Picker: what was built", lists
> the choices that this design didn't cover.

### Overview and code structure

**What my part does.** In title mode, my part:

- finds the matching Open Library book for each title,
- lets the user pick when there are several matches,
- hands a **title → editionKey** mapping to Lucien's operation.

**The three phases of title lookup** (agreed by the group):

| Phase | What happens | History entry? |
|---|---|---|
| 1. Search | A read-only command sends the **distinct** titles to `/search.json` and returns candidates per title. | No |
| 2. Picker | The user resolves titles with several matches. No match means not found. "Apply to all identical titles" comes for free, because we only searched distinct titles. | No |
| 3. Apply | Lucien's background operation runs with the stored mapping and supports undo and replay. | Yes (one) |

ISBN mode skips phases 1 and 2.

**Why the picker is needed.** `search.json?q=dracula` returned `numFound` 2,583.

- The top 3 results were different works: *Dracula*, *Bram Stoker's Dracula* (omnibus) and
  *Dracula's Guest*.
- *Dracula* alone has 1,920 editions.
- Search results are **works**, not editions. So we can't just take the first result.
  Publisher and page count must come from the chosen **edition**, not from the search
  results.

**Files, classes and functions:**

| File | Class / function | Status | Purpose |
|---|---|---|---|
| `main/src/com/google/refine/commands/column/SearchBookTitlesCommand.java` | `SearchBookTitlesCommand extends Command`, `doPost(...)` | built on `title-mode` (167a544) | Phase 1: read-only search (POST + CSRF token). Returns candidates per distinct title as JSON. Gets its `OpenLibraryClient` through a small factory (a `Supplier<OpenLibraryClient>`), so tests can pass a mock. |
| `main/tests/server/src/com/google/refine/commands/column/SearchBookTitlesCommandTests.java` | TestNG tests | built on `title-mode` (167a544), 8 tests | Command tests with a Mockito-mocked client that returns canned `BookCandidate`s. |
| `main/webapp/modules/core/scripts/dialogs/book-title-picker.js` and `book-title-picker.html` | `BookTitlePicker.start(options)`, `BookTitlePicker.show(titles, onRun)` | built on `title-mode` (cc77a0b, 1103a34) | Phase 2: one combined list. `start` runs the search, and `show` opens the list. Returns the title → editionKey mapping. |
| `main/src/com/google/refine/openlibrary/TitleNormalizer.java` | `TitleNormalizer.normalizeTitle(Object cellValue)`, `TitleNormalizer.cleanTitle(Object cellValue)` | `normalizeTitle` on `feat/book-operation` (d5f9ed0); `cleanTitle` added on `title-mode` (73b20f6) | `normalizeTitle`: trim, collapse spaces, ignore case; null for a blank cell. The command and the operation both use it. `cleanTitle` does the same but keeps the case: it gives the text that the command searches for and the picker shows. Claude Code chose the name and the package, next to `IsbnCleaner`, in Lucien's session. |
| `main/webapp/modules/core/MOD-INF/controller.js` | `RS.registerCommand(module, "search-book-titles", …)` and the script list | changed on `title-mode` (cc77a0b) | Register the command and add the picker script. |
| `main/webapp/modules/core/langs/translation-en.json` | `core-views/book-title-picker-*` keys | changed on `title-mode` (cc77a0b, 1103a34) | Picker text (i18n). |
| Cypress test for the picker | | built on `title-mode` (cc77a0b, 1103a34), 4 tests | `main/tests/cypress/cypress/e2e/project/grid/column/edit-column/book_title_picker.cy.js`. Open Library's answers are stubbed. |

The command reads the titles from the project column on the server, so the browser only
sends the column name, edition preference, language and the current engine config (row
filter). This keeps requests small for large columns, and my search uses the same filtered
rows as Lucien's operation.
Lucien confirmed the row filter (2026-11-22): the operation only looks at the rows that match
the engine config sent with `add-book-details`, so the search gets the same rows if it is sent
the same engine config.
Checked in the code (2026-11-22): Nicole's dialog sends `add-book-details` with
`Refine.postCoreProcess`, which adds the current engine config (`ui.browsingEngine.getJSON()`).
The picker sends the same config to `search-book-titles`, so the search and the operation see
the same rows.

**Handoffs** (other people's code my part needs):

| To | What | Status |
|---|---|---|
| Nicole (`book-dialog`) | In Title mode, "Fetch details" calls my picker flow, not the operation directly. Nicole's dialog file on her branch is `main/webapp/modules/core/scripts/dialogs/book-details-dialog.html`, and her `doAddBookDetails` is in `menu-edit-column.js`. | Built on `title-mode` (cc77a0b): in Title mode, "Fetch details" closes the dialog, saves the contact email, then calls `BookTitlePicker.start`. ISBN mode is unchanged. |
| Nicole (`book-dialog`) | Two dropdowns shown only in Title mode: edition preference (default `BEST_MATCH`) and language (default English, `eng`). The dialog should send the MARC code `chi` for Chinese, not `zho`, and add the "Any language" option. | Done on `book-dialog` (246765d): `chi`, and "Any language" sends an empty value (no filter). English stays the default. |
| Lucien (`book-operation`) | `BookDetailsOperation` accepts the mapping as a new JSON parameter, e.g. `titleEditions`. Enable title mode: today `validate()` rejects `lookupMode` `"title"` with "Title lookup is not available yet". | Done on `feat/book-operation` (065a48e): Lucien agreed to `titleEditions` on 2026-11-22. Title mode runs when the picker sends it; without it, title mode is still refused. Keys must be `normalizeTitle` output. |

**How I use Andy's client.** It's in `com.google.refine.openlibrary`, on `origin/ol-client`.

- `searchByTitle(title, EditionPreference, languageCode, limit)` returns `BookCandidate`s:

  | Group | Fields |
  |---|---|
  | Work | `workKey`, `title`, `authorNames`, `firstPublishYear`, `editionCount`, `readerCount` |
  | Edition that would be fetched | `editionKey`, `editionPublishDate`, `editionPublisher`, `editionLanguage` |

- `EditionPreference` is `BEST_MATCH`, `NEWEST` or `OLDEST`.
- `fetchByEditionKeys(List<String>)` fetches details for the chosen editions (OLID keys).
  Lucien's operation calls it in phase 3.
- In PR #27, both methods threw `UnsupportedOperationException`. Lucien built them with
  Claude Code on `ol-client-pr2` (Andy's planned PR 2), which merged into `project` with #30.
  The command tests still use a Mockito stub, so they run without the network.

**Data flow in title mode:**

1. The user picks Title mode in Nicole's dialog, with edition preference and language, and
   clicks **Fetch details**. The dialog closes and saves the contact email.
2. `search-book-titles` normalises the titles and removes duplicates. It then calls
   `searchByTitle(title, preference, language, 5)` once per distinct title.
3. Every title now has 0, 1 or several candidates:
   - **0:** not found. It gets no mapping entry.
   - **1:** auto-selected.
   - **Several:** the picker is needed.
4. If any title has several candidates, the picker opens with one combined list. Single
   matches are listed pre-selected. The user chooses a book or "Skip" for every title.
   - **Continue** builds the mapping. In the built picker this button says "Fetch details".
   - **Cancel** stops everything, and nothing changes.
5. If no title has several candidates, the mapping is built straight away.
6. `BookDetailsOperation` runs with `lookupMode = "title"` and the mapping. It:
   - calls `fetchByEditionKeys` in batches,
   - fills the new columns,
   - leaves cells blank for unmapped titles.

   This is one history entry, so undo removes everything.

### Diagrams

**Classes (title lookup).** All of these are built on the `title-mode` branch.

```mermaid
classDiagram
    class SearchBookTitlesCommand {
        +doPost(request, response)
    }
    class BookTitlePicker {
        <<JS>>
        +start(options)
        +show(titles, onRun)
    }
    class TitleEditionMapping {
        <<titleEditions JSON>>
        normalisedTitle : editionKey
    }
    class TitleNormalizer {
        +normalizeTitle(cellValue) String
        +cleanTitle(cellValue) String
    }
    class OpenLibraryClient {
        +searchByTitle(title, EditionPreference, languageCode, limit) List~BookCandidate~
        +fetchByEditionKeys(List~String~) Map~String, BookDetails~
    }
    class BookCandidate {
        workKey, title, authorNames
        firstPublishYear, editionCount, readerCount
        editionKey, editionPublishDate
        editionPublisher, editionLanguage
    }
    class EditionPreference {
        <<enumeration>>
        BEST_MATCH
        NEWEST
        OLDEST
    }
    class BookDetailsOperation {
        lookupMode
        titleEditions
    }

    Command <|-- SearchBookTitlesCommand
    SearchBookTitlesCommand --> OpenLibraryClient : searchByTitle
    SearchBookTitlesCommand ..> EditionPreference : uses
    SearchBookTitlesCommand ..> TitleNormalizer : distinct titles
    BookDetailsOperation ..> TitleNormalizer : row to mapping key
    OpenLibraryClient ..> BookCandidate : returns
    BookTitlePicker --> SearchBookTitlesCommand : POST search-book-titles
    BookTitlePicker ..> TitleEditionMapping : builds
    BookDetailsOperation --> TitleEditionMapping : stores in JSON
    BookDetailsOperation --> OpenLibraryClient : fetchByEditionKeys
```

Owners:

- Andy: `OpenLibraryClient`, `BookCandidate`, `EditionPreference`
- Lucien: `BookDetailsOperation` (accepts `titleEditions` on `feat/book-operation`) and `TitleNormalizer`
- Kaley: the rest

Lucien built Kaley's parts with Claude Code on `title-mode`, from this design.

**Title mode, step by step:**

```mermaid
sequenceDiagram
    actor User
    participant Dialog as Nicole's dialog
    participant Picker as Title picker
    participant Cmd as SearchBookTitlesCommand
    participant Client as OpenLibraryClient
    participant Op as BookDetailsOperation

    User->>Dialog: Title mode, edition pref, language, Fetch details
    Note over Dialog: closes, saves the contact email
    Dialog->>Picker: start(column, pref, language)
    Picker->>Cmd: search-book-titles (column, pref, language, engine config)
    loop each distinct normalised title
        Cmd->>Client: searchByTitle(text, pref, language, 5)
        Client-->>Cmd: 0..5 BookCandidates
    end
    Cmd-->>Picker: candidates per title

    alt no match
        Note over Picker: not found, no mapping entry
    else one match
        Note over Picker: auto-selected
    else several matches
        Picker->>User: combined list (single matches pre-selected)
        User->>Picker: choose or Skip, then Continue
    end

    alt user cancels the picker
        Picker-->>User: nothing changes, no history entry
    else continue
        Picker->>Op: run with title → editionKey mapping
        Op->>Client: fetchByEditionKeys(chosen keys, batches)
        Client-->>Op: BookDetails per edition
        Op-->>User: new columns (blank for unmapped titles), one history entry
    end
```

### Decisions

In a question-by-question interview, the agent (Claude Code) laid out the options with pros
and cons and made a recommendation. Kaley made every decision.

#### K1. When the picker appears

- **Problem:** the user has to choose between matches before the operation runs. Nicole's
  dialog closes on "Fetch details", and OpenRefine's progress bar takes over.
- **Options considered:**
  - *After "Fetch details" in title mode.* The dialog closes, the search runs, and the picker
    opens only if it's needed. Then the operation runs.
    - Pros: one flow from Nicole's existing button. ISBN mode is unchanged. The picker is its
      own file.
    - Cons: the search wait isn't shown in the native progress bar.
  - *A "Find matches" button inside Nicole's dialog.*
    - Pros: the user sees matches before committing.
    - Cons: changes Nicole's dialog and her close-on-fetch flow. Mixes two owners' code in one
      file.
  - *A separate "Match titles…" menu item.*
    - Pros: matches could be reused across runs.
    - Cons: two steps for the user. The mapping has to be stored somewhere between them.
- **Tradeoffs:** the first option keeps each owner's code in separate files, which is better
  for **maintainability** and readability. The cost is a short wait outside the progress bar.
- **Decision:** the picker appears after "Fetch details" in title mode, before the operation
  runs. It's the simplest flow for the user, and it doesn't change Nicole's dialog behaviour.
- **Decision maker:** Kaley, taking the agent's recommendation.

#### K2. A title with exactly one match

- **Problem:** should a single match be used automatically, or confirmed by the user?
- **Options considered:**
  - *Auto-select, and list it pre-selected when the picker opens for other titles.*
    - Pros: no extra clicks. The user can still change it.
    - Cons: if the picker never opens, a wrong single match goes through unseen.
  - *Always confirm.*
    - Pros: every match is checked. One code path.
    - Cons: tedious for large columns, and the picker always opens.
  - *Auto-select silently.*
    - Pros: the least UI.
    - Cons: no chance to correct a match before the run.
- **Tradeoffs:** user effort against catching rare wrong matches. Pre-selected rows reuse the
  same picker row component, which keeps the code **readable** and avoids a special case.
- **Decision:** auto-select. If any title needs the picker, single matches appear in it
  pre-selected. If no title needs the picker, it doesn't open: single matches are used
  automatically and the operation runs straight away. Most single matches will be right, so
  asking every time would be tedious. Showing them when the picker is open still lets the
  user catch a wrong one. If one slips through, undo fixes it.
- **Decision maker:** Kaley, taking the agent's recommendation.

#### K3. A title with no match

- **Problem:** what happens when the search finds nothing?
- **Options considered:**
  - *Mark it not found.* It gets no mapping entry, so its cells are blank (and "Not found" in
    the status column if that's on).
    - Pros: matches the group's agreed rule. Simple.
    - Cons: after fixing a typo, the user has to re-run.
  - *Retry with edited search text in the picker.*
    - Pros: fixes typos in the flow.
    - Cons: extra searches (rate limit) and more UI and state. Replay would also need to store
      the edited text. It contradicts the agreed rule.
  - *Not found now, retry later as an extra.*
    - Pros: leaves the door open.
    - Cons: the picker has to be designed around a feature that may never come.
- **Tradeoffs:** fewer features against less state. Reusing the existing not-found path means
  one outcome fewer to maintain and test (**maintainability**).
- **Decision:** mark it not found. It follows the group's rule, and the user can fix the data
  with OpenRefine's own tools and run the feature again.
- **Decision maker:** Kaley, taking the agent's recommendation.

#### K4. Number of candidates and fields shown

- **Problem:** how many candidates per title, and what the user needs to see to choose.
- **Options considered:**
  - *5 candidates, with work and edition fields.* Each row shows title, authors, first
    published year, and the edition that will be fetched (publisher, publish date, language).
    - Pros: enough to find the right work. The user sees what will actually be fetched.
    - Cons: a right work in 6th place or lower can't be picked (the user skips instead).
  - *10 candidates.*
    - Pros: more coverage.
    - Cons: a longer picker. The right answer is usually near the top.
  - *3 candidates, work fields only.*
    - Pros: quickest to scan.
    - Cons: hides the edition, so publisher and year can surprise the user. 3 may miss the
      right work.
- **Tradeoffs:** coverage against **readability** of the picker. The limit is one parameter
  passed to `searchByTitle`, so it's easy to change later (**extensibility**).
- **Decision:** 5 candidates, showing work and edition fields. Showing the edition makes the
  new columns predictable. This also matches `limit=5` in `setup.md`.
- **Decision maker:** Kaley, taking the agent's recommendation.

#### K5. Sort order

- **Problem:** in what order should candidates be listed?
- **Options considered:**
  - *Open Library's relevance order*, as `searchByTitle` returns it.
    - Pros: no extra logic. Predictable and easy to test.
    - Cons: a less popular work can sit above the famous one.
  - *Sort by `readerCount`* (Andy's suggestion).
    - Pros: the famous work is likely first.
    - Cons: popularity can beat a better title match. Needs a rule for null counts. More code.
  - *Relevance with a `readerCount` tiebreak.*
    - Pros: keeps Open Library's order.
    - Cons: Open Library doesn't return relevance scores, so ties can't be detected.
- **Tradeoffs:** possibly better ordering against extra sorting code to maintain and test.
  Keeping Open Library's order is the most **maintainable** option.
- **Decision:** Open Library relevance order. Show `readerCount` as a small "readers" number
  next to each candidate. It helps the user choose between similar results without changing
  the order. Books with no count show nothing.
- **Decision maker:** Kaley, taking the agent's recommendation.

#### K6. What counts as an "identical" title

- **Problem:** "Apply to all identical titles" and the distinct-title search both depend on
  when two cells count as the same title.
- **Options considered:**
  - *Ignore case and extra spaces:* trim, collapse spaces, compare case-insensitively.
    - Pros: matches what users mean. Fewer searches. One small helper.
    - Cons: the operation must use the same helper. Punctuation still counts.
  - *Exact match.*
    - Pros: simplest, and the key is a plain string.
    - Cons: messy data asks the same question several times and sends extra searches.
  - *Also ignore punctuation.*
    - Pros: catches more duplicates.
    - Cons: can merge titles that really differ. More rules to explain.
- **Tradeoffs:** one shared normalise helper used by both the command and the operation keeps
  the rule in one place (**maintainability**), and the rule is easy to explain
  (**readability**). Stricter or looser rules can be added later by changing only that helper
  (**extensibility**).
- **Decision:** ignore case and extra spaces. It catches the common messy-data cases without
  merging titles that really differ.
- **Decision maker:** Kaley, taking the agent's recommendation.

#### K7. Several ambiguous titles

- **Problem:** how should the picker present many titles that need a choice?
- **Options considered:**
  - *One combined list:* a section per title, with its row count and candidates as radio
    buttons, and one "Continue" button.
    - Pros: the user sees everything left and can change earlier answers. One dialog to build
      and test.
    - Cons: long for big columns.
  - *One title at a time*, with Next and Back.
    - Pros: focused.
    - Cons: many clicks. Back and progress state to manage.
  - *Combined list with pages.*
    - Pros: readable for huge columns.
    - Cons: paging code that the demo sizes don't need.
- **Tradeoffs:** a single list is the least state and the least code (**maintainability**). It
  stays **readable** if each section is clearly laid out. Paging could be added later if large
  columns need it (**extensibility**).
- **Decision:** one combined list.
- **Decision maker:** Kaley, taking the agent's recommendation.

#### K8. Edition preference

- **Problem:** which edition to fetch (`BEST_MATCH`, `NEWEST` or `OLDEST`), and where the user
  sets it. `searchByTitle` takes the preference, so it must be known before the search runs.
  It's also first on the cut list.
- **Options considered:**
  - *Default `BEST_MATCH`, set in a dropdown in Nicole's dialog (Title mode only).*
    - Pros: set before the search, so nothing is re-searched. Easy to cut.
    - Cons: Nicole has to add a control.
  - *Set in the picker; changing it re-runs the search.*
    - Pros: all the UI is in my file.
    - Cons: repeats every search, can reset answers, and adds state.
  - *Always `BEST_MATCH`, no UI.*
    - Pros: nothing to build.
    - Cons: no choice for the user.
- **Tradeoffs:** a cross-branch handoff against extra searches and state. Keeping the value an
  enum passed to the client means cutting it is just "always send `BEST_MATCH`", and new
  preferences need no picker changes (**extensibility**).
- **Decision:** default `BEST_MATCH`, set in Nicole's dialog. It's chosen before the search,
  and it's easy to cut.
- **Decision maker:** Kaley, taking the agent's recommendation.

#### K9. Language filter

- **Problem:** without a language filter, the chosen edition is often a translation. In Andy's
  live check, 2 of 3 Hobbit works came back Spanish.
- **Options considered:**
  - *Dropdown defaulting to English (`eng`)*, with "Any language" and a few common languages,
    next to the edition preference in Nicole's dialog.
    - Pros: avoids translations. "Any" still works for non-English data. One handoff covers
      both dropdowns.
    - Cons: a fixed short list. The default is wrong for some users.
  - *Dropdown defaulting to "Any".*
    - Pros: no bias.
    - Cons: picks translations more often.
  - *No filter.*
    - Pros: nothing to build.
    - Cons: translations get picked, and the edition shown can surprise the user.
- **Tradeoffs:** a small fixed list is easy to read and maintain. Adding a language is one
  entry in the list (**extensibility**).
- **Decision:** yes, a dropdown defaulting to English. Open Library uses 3-letter MARC
  language codes, e.g. `eng`, `spa`, and `chi` for Chinese (not `zho`:
  `/languages/zho.json` is a 404, and `language=zho` finds 0 results).
- **Decision maker:** Kaley, taking the agent's recommendation.

#### K10. "Skip" and cancelling the picker

- **Problem:** what do "Skip" (per title) and closing or cancelling the picker do?
- **Options considered:**
  - *Skip means not found; Cancel does nothing.* A skipped title gets no mapping entry, so its
    rows end up blank. Closing or Cancel stops the run: no operation, no history entry.
    - Pros: reuses the not-found path. Cancel is clearly safe, like other OpenRefine dialogs.
    - Cons: Cancel discards the choices made so far. Skipped and not found look the same in the
      status column.
  - *Cancel runs with what's been chosen so far.*
    - Pros: no lost work.
    - Cons: a "Cancel" that still changes the project is surprising and easy to trigger by
      accident.
  - *A separate "Skipped" status value.*
    - Pros: the user can tell skipped from not found.
    - Cons: needs a new status value in Lucien's operation and Nicole's list.
- **Tradeoffs:** reusing an existing outcome keeps the code smaller and avoids changes in other
  branches (**maintainability**). The behaviour is easy to understand (**readability**).
- **Decision:** Skip means not found, and Cancel changes nothing.
- **Decision maker:** Kaley, taking the agent's recommendation.

#### K11. What the operation stores for undo and replay

- **Problem:** Lucien's operation needs something in its JSON so title mode can be undone and
  replayed. It has `lookupMode` `"title"` but no mapping parameter yet.
- **Options considered:**
  - *Normalised title → editionKey*, as a new JSON parameter such as `titleEditions`. Skipped
    and not-found titles are left out.
    - Pros: replay is deterministic, with no picker and no new searches. Small JSON.
      `fetchByEditionKeys` works straight from the values.
    - Cons: replay on another project only fills titles that are in the map. The operation
      must use the same normalise helper.
  - *Search settings only*, re-searching on replay.
    - Pros: tiny JSON.
    - Cons: not reproducible, and it would need the picker during a background replay, which
      isn't possible.
  - *Title → full `BookCandidate`.*
    - Pros: self-describing history.
    - Cons: bloats the JSON, and the fetch only needs `editionKey`.
- **Tradeoffs:** a plain string-to-string map is easy to read in the history JSON
  (**readability**) and easy to test. It depends on only one field of Andy's class, so changes
  to `BookCandidate` don't affect it (**maintainability**).
- **Decision:** store normalised title → editionKey. Replay gives the same result as the
  original run.
- **Decision maker:** Kaley, taking the agent's recommendation.

#### K12. Where the search command lives and its name

- **Problem:** the phase 1 command needs a home and a name.
- **Options considered:**
  - *`SearchBookTitlesCommand extends Command` in `com.google.refine.commands.column`*,
    registered as `search-book-titles` (POST + CSRF token). The picker goes in
    `scripts/dialogs/book-title-picker.js` and `.html`.
    - Pros: next to Lucien's `AddBookDetailsCommand`, following OpenRefine's command layout.
      The names say what the code does.
    - Cons: the column package grows. The normalise helper needs a shared home.
  - *Andy's `com.google.refine.openlibrary` package.*
    - Pros: all the Open Library code is together.
    - Cons: mixes a command into Andy's client package, and creates merge friction.
  - *A new `com.google.refine.commands.openlibrary` package.*
    - Pros: room for future commands.
    - Cons: a new package for one class, and inconsistent with Lucien's placement.
- **Tradeoffs:** following the existing command layout makes the code easy to find and
  **readable** for OpenRefine reviewers. Extending `Command`, not `EngineDependentCommand`, keeps
  the search out of history.
- **Decision:** `SearchBookTitlesCommand` in `com.google.refine.commands.column`, registered as
  `search-book-titles`.
- **Decision maker:** Kaley, taking the agent's recommendation.

#### K13. Working before Andy's PR 2

- **Problem:** `searchByTitle` and `fetchByEditionKeys` throw `UnsupportedOperationException`
  until Andy's PR 2.
- **Options considered:**
  - *A client factory plus a Mockito stub.* The command gets its client through a small factory
    (the same pattern as Lucien's operation). Tests pass a mock that returns canned
    `BookCandidate`s.
    - Pros: I code against the real signatures, so PR 2 drops in unchanged. No temporary code
      ships.
    - Cons: no live demo in the running app until PR 2.
  - *A temporary stub client class in `main`.*
    - Pros: a demo in the running app now.
    - Cons: temporary code in the product that's easy to forget to remove.
  - *Wait for PR 2.*
    - Pros: no stubs.
    - Cons: a late start, which is risky for the 12/9 deadline.
- **Tradeoffs:** a demo now against nothing temporary to clean up later. The factory pattern is
  already used in the codebase, so it's familiar to reviewers (**maintainability**), and it
  makes the command testable without the network.
- **Decision:** a client factory plus a Mockito stub.
- **Decision maker:** Kaley, taking the agent's recommendation.

### Invalid ISBN review (`invalid-isbn-review` branch)

The review that Nicole's dialog decision 8 describes, built on 2026-12-06. The agent (Claude Code)
read Nicole's dialog and Lucien's `IsbnCleaner`, proposed a plan with recommendations and open
questions, and Kaley answered each one. The code is in
`main/webapp/modules/core/scripts/dialogs/invalid-isbn-review.js` and `.html`, tested by Cypress
`invalid_isbn_review.cy.js`.

#### K14. Which button opens the review

- **Problem:** Nicole's dialog already had a "Review before fetching" button that only said the
  review was not available yet.
- **Options considered:**
  - *Reuse her button, renamed "Review invalid ISBNs".*
    - Pros: one button where users already look. No dead button left behind.
    - Cons: changes Nicole's code (the button's handler, label and the "not available" notice).
  - *Add a second button next to it.*
    - Pros: Nicole's code stays as it is.
    - Cons: two review buttons, one of which does nothing.
- **Tradeoffs:** a small change to another owner's file against a confusing dialog. The change is
  a few lines, and the review itself lives in its own file (**maintainability**).
- **Decision:** reuse Nicole's button with the new label. The review dialog opens on top of the
  Add book details dialog, so the user's settings stay, and the warning is counted again when it
  closes. The ISBN check (`isbnKind`) moved from the dialog into `InvalidIsbnReview.kind`, so the
  warning and the review use one copy of the rules.
- **Decision maker:** Kaley.

#### K15. The reasons shown

- **Problem:** the review says why each ISBN is invalid. The plan had three reasons: wrong length,
  bad characters, wrong check digit. Lucien's `IsbnCleaner` (Commons `ISBNValidator`) also refuses
  13 digits that don't start with 978 or 979.
- **Options considered:**
  - *Three reasons.* Simpler, but 13 digits with a wrong prefix would be reported as a "wrong
    check digit", which is misleading.
  - *A fourth reason: "An ISBN-13 must start with 978 or 979."*
- **Decision:** four reasons, checked in this order: a valid shape with a bad check digit; bad
  characters (anything but digits, or an X anywhere but last in an ISBN-10); wrong length (hyphens
  and spaces don't count); the 978/979 prefix.
- **Decision maker:** Kaley.

#### K16. The value saved by "Save fix"

- **Problem:** save what the user typed, or the cleaned digits?
- **Options considered:**
  - *As typed, trimmed.* Keeps the user's hyphens. The operation ignores them anyway.
  - *The cleaned digits.* Uniform cells, but changes more than the user asked.
- **Decision:** as typed, trimmed. The new value is checked first with the same rules; a value
  that is still invalid (or blank) is not saved, and the dialog says why. The review checks
  that a value is a valid ISBN, not that it's the right book: another real ISBN is accepted.
  The title column next to it is how the user checks.
- **Decision maker:** Kaley.

#### K17. Which rows are reviewed

- **Problem:** the dialog's warning only checks the rows on the current page of the grid
  (`theProject.rowModel`).
- **Options considered:**
  - *The current page, said clearly.* Matches the warning's count.
  - *Every row.* Needs a new server command to find them.
- **Decision:** the current page only. The dialog's title is "Review invalid ISBNs on this page",
  and its text says rows on other pages are not included.
- **Known limitation:** invalid ISBNs on other pages are not reviewed and are skipped by the
  fetch. To fix them, page through the grid and review each page, or facet on the column first.
- **Staying on the page:** saving a fix tells OpenRefine that no rows moved, so the grid stays on
  the page being reviewed, and when the review closes the warning counts the same rows again.
  (Before a code review on the PR, the grid went back to page 1 after each fix, and the warning
  then counted page 1's rows.)
- **Decision maker:** Kaley.

#### K18. Undo

- **Problem:** how should fixes appear in the project history?
- **Decision:** each "Save fix" is one OpenRefine `edit-one-cell` call, so each fix is one history
  entry that Undo reverts on its own. Skip and Next change nothing.
- **Known limitation:** if a fix can't reach the server at all (network error or HTTP error), the
  review's buttons stay disabled until the page is reloaded, because OpenRefine's
  `Refine.postProcess` has no failure callback; this affects every OpenRefine operation, not just
  the review.
- **Decision maker:** Kaley.

**Choices the agent made while building** (not decided by Kaley): an ISBN passed over with Next
counts as skipped in the summary; Skip is disabled for an ISBN already fixed; Enter in the "New
value" box saves; Escape closes only the review, not the dialog under it (OpenRefine's dialog
system would otherwise close both).

After a code review on the PR, the agent also chose: a Close button as the first step button, which
leaves early like "Back to Add book details" (the warning is counted again) and is disabled while a
fix is saving; Escape does nothing while a fix is saving or while another dialog (the history
confirmation, the busy spinner) is on top of the review; the review turns OpenRefine's Escape
handling off while it is open and back on when it closes; for an ISBN already fixed, the "Why it
is invalid" row is labelled "Status", and saving the same value again moves on without a second
edit.

**Decided by Kaley after the code review:** going back to a fixed ISBN shows "Fixed (was <old
value>)"; if the user cancels OpenRefine's "Confirm deletion of project history" dialog, the
review becomes usable again, through a new optional `onCancel` callback in `Refine.postProcess`
(a small change to core `project.js` that existing callers don't notice).

---

## Title Search and Picker: what was built (`title-mode` branch)

Kaley designed title mode (decisions K1 to K13 in the section above, from PR #29). Building it is assigned to Lucien, who built it with Claude on the `title-mode` branch, together with Andy's planned PR 2 of the client (`ol-client-pr2`). This section records what was built and the choices made while building it.

### What was built

| Piece | Where | Follows |
|---|---|---|
| `search-book-titles` command | `main/src/com/google/refine/commands/column/SearchBookTitlesCommand.java` | K12, K13 |
| Title picker | `main/webapp/modules/core/scripts/dialogs/book-title-picker.js` and `.html` | K1 to K10 |
| Dialog → picker in title mode | `doAddBookDetails` in `main/webapp/modules/core/scripts/views/data-table/menu-edit-column.js` | K1 |
| Shared title rule | `TitleNormalizer.normalizeTitle` / `cleanTitle` in `main/src/com/google/refine/openlibrary/` | K6 |
| `titleEditions` in the operation | `BookDetailsOperation` (book-operation decision 15) | K11 |
| Tests | `SearchBookTitlesCommandTests`, `TitleNormalizerTests`, `BookDetailsProcessTests`, Cypress `book_title_picker.cy.js` | |

### Choices made while building

K1 to K13 didn't cover these choices. Claude made them while building, in Lucien's session; Kaley didn't make them.

- **The command's answer.** `{"code": "ok", "titles": [{"title", "text", "rows", "candidates", "error"?}]}`. `title` is the normalized title, which the picker uses as the `titleEditions` key; `text` is the first spelling found, which is searched and shown; `rows` is the number of matching rows with that title. Each candidate carries every `BookCandidate` field.
- **The same rows as the operation.** The picker sends the current engine config to the command, and `add-book-details` gets the same one, so the search and the operation see the same rows.
- **A failed search** is reported for its title only (`error` is the `OpenLibraryException` kind), and the other titles are still searched. The picker counts such titles and leaves them out of the mapping, so their rows stay blank and get "Not found".
- **Every title needs an answer.** For a title with several matches, nothing is pre-selected: the user picks a book or "Skip this title" before "Fetch details" works. A single match is pre-selected (K2) and can still be skipped.
- **The button text.** The picker's Continue button says "Fetch details", like the dialog's button, because it starts the run.
- **The contact email first.** In title mode the search starts after the dialog has saved the contact email, so it already uses the faster rate when there is one.
- **Counts as labels** ("rows: 2", "readers: 120"), to keep the strings concise without plural templates (OpenRefine's i18n does support `{{plural:...}}`, as used later in `invalid-isbn-review`).
- **At most 3 authors per candidate**, repeats left out, then "and N more". A live search showed Open Library author lists that repeat names and run to dozens (50 names for one *Dracula* omnibus), which made the picker hard to read.

### Known limitations (`title-mode`)

- The search runs in one request: about 1 s per distinct title without a contact email (0.35 s with one), before the picker opens. A column with hundreds of distinct titles waits minutes behind the "Searching" message. The client's cache makes a second search of the same titles fast.
- The picker shows at most 5 candidates per title (K4). If the right book is not among them, the user can skip the title, fix the cell, and run title mode again for those rows.
- Skipped titles and titles with no match look the same in the status column ("Not found"), as K10 decided.
