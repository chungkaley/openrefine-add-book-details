# Setup notes: "Add book details…"

## 1. Overview

"Add book details…" looks up each row's **ISBN** or **title** on the
[Open Library](https://openlibrary.org) API and adds new columns for:

- author
- publisher
- year
- page count
- subjects
- book title (offered in ISBN mode)
- ISBN-13 (offered in title mode)

Open Library is free and needs **no API key, no account and no credit card**, so the
feature has no secrets to commit. The only identifying value we send is a contact email
in the `User-Agent` header. It's optional, and each person sets their own as the
`openlibrary.contact` preference (see section 3).

## 2. Endpoints we use

> Describes `project` after PRs #25, #27–#32 and #35 were merged (2026-12-07).

Base URL: the client reads the Java system property `-Drefine.openlibrary.url` and falls
back to `https://openlibrary.org` if it isn't set.

### Books API (ISBN lookups, and title mode's chosen editions; batched)

One request can carry several ISBNs (at most 50, see section 4):

```
GET https://openlibrary.org/api/books?bibkeys=ISBN:9780140328721,ISBN:9780261103573&format=json&jscmd=data
```

In title mode the same API is called with the editions chosen in the picker, as `OLID:`
bibkeys (for example `bibkeys=OLID:OL6363476M`), so title rows get the same columns as
ISBN rows.

We always send `format=json`. Without it the API returns JavaScript
(`var _OLBookInfo = …`) instead of plain JSON.

The response is an object keyed by bibkey. Fields we read: `authors[].name`,
`publishers[].name`, `publish_date`, `number_of_pages`, `subjects[].name`, `title`, and
`identifiers.isbn_13` / `identifiers.isbn_10`.

Sample response (shortened):

```json
{
  "ISBN:9780140328721": {
    "title": "Fantastic Mr. Fox",
    "identifiers": { "isbn_10": ["0140328726"], "isbn_13": ["9780140328721"] },
    "authors":    [{ "name": "Roald Dahl" }],
    "publishers": [{ "name": "Puffin" }],
    "publish_date": "October 1, 1988",
    "number_of_pages": 96,
    "subjects":   [{ "name": "Foxes" }]
  }
}
```

- An ISBN that isn't found is simply **missing** from the response. It is not an error.
- `publish_date` is free text. For example, ISBN 9780140328721 returned
  `"October 1, 1988"`. The client takes the first 4-digit year from 1000 to 2099 and
  leaves the cell blank if there isn't one.
- **Book title:** the `title` text with spaces at both ends removed. `subtitle` is not
  added.
- **ISBN-13:** the first valid entry of `identifiers.isbn_13`. If there is none, the first
  valid `identifiers.isbn_10`, converted to ISBN-13. An entry with a wrong check digit is
  skipped. Old editions can have no ISBN at all (the 1937 *Hobbit*, `OL6363476M`), so that
  cell stays blank. The ISBN-13 is written as text, not as a number.
- Any of these fields can be missing for a given book.

### Search API (title lookups)

The title search sends one request per distinct title (case and extra spaces ignored),
asking for up to 5 works, each with the one edition that the edition preference picks:

```
GET https://openlibrary.org/search.json?title=the+hobbit&fields=key,title,author_name,first_publish_year,edition_count,readinglog_count,editions,editions.key,editions.publish_date,editions.publisher,editions.language&editions.sort=old&language=eng&limit=5
```

- `editions.sort` is `new` for "Newest", `old` for "Oldest", and left out for "Best match".
- `language` is the dialog's MARC code (`eng`, `chi` for Chinese, …), and left out for
  "Any language".

Fields we read from each result in `docs` (shortened, from
`main/tests/data/openlibrary/search-the-hobbit-best-match.json`):

```json
{
  "docs": [
    {
      "key": "/works/OL27482W",
      "title": "The Hobbit",
      "author_name": ["J.R.R. Tolkien"],
      "first_publish_year": 1937,
      "edition_count": 482,
      "readinglog_count": 5405,
      "editions": {
        "docs": [
          {
            "key": "/books/OL51709286M",
            "publish_date": ["1984"],
            "publisher": ["Houghton Mifflin Company"],
            "language": ["eng"]
          }
        ]
      }
    }
  ]
}
```

The edition's `key` (`OL51709286M`) is what the picker stores and what the Books API is
then asked about.

Kaley's first exploration, tested with `q=dracula`: these fields came back: `key`, `title`, `author_name`,
`first_publish_year`, `edition_count`, `number_of_pages_median`, `subject`, `publisher`,
`isbn`.

Search returns **work-level** data, so `isbn` and `publisher` cover every edition
(Dracula: 1,920 editions). In title mode, publisher and page count come from a Books API
call on the chosen edition, not from the search results.

A title can match several works (`"dracula"` returned 2,583). When there are several, the
user picks one in the title picker. Titles with no match are marked not found. ISBN is
still the more reliable input when a row has one.

## 3. Rate limits and User-Agent

From Open Library's guidance (<https://openlibrary.org/developers/api>):

| Request type | Limit |
|---|---|
| Unidentified | 1 request per second |
| Identified (`User-Agent` with app name + contact email) | 3 requests per second |

What our client sends depends on the OpenRefine preference `openlibrary.contact`:

| `openlibrary.contact` | `User-Agent` | Gap between requests |
|---|---|---|
| set | `OpenRefine/<version> (<contact>)` | about 350 ms |
| not set | `OpenRefine/<version>` | 1,000 ms |

**Each person should set their own contact email** as the `openlibrary.contact`
preference to get the higher limit. The email is **never saved** into the operation's
JSON, so it won't end up in exported operation history.

The dialog has a "Contact email" field. When you click **Fetch details**, it's saved as
the `openlibrary.contact` preference.

Spaces around the email are trimmed. An email with accents or other non-ASCII characters,
`(`, `)` or `\`, or more than 200 characters is **not sent at all** (removing characters
could turn it into someone else's address), so requests use the 1,000 ms gap. The client
logs a warning when this happens.

Open Library asks people **not to use the API for bulk downloads**. This feature is for
enriching a project's rows. It is not for harvesting the catalogue. If you need a large
dataset, use their data dumps instead (linked from the developer page above).

## 4. How our client stays polite

- **Batching:** ISBN rows (and title rows, by their chosen edition) are grouped into Books
  API requests of at most `MAX_BATCH_SIZE = 50` each, not one request per row. Rows with
  the same ISBN or title share one lookup.
- **Throttling:** about 350 ms between requests with a contact set, or 1,000 ms without
  one (see section 3). The gap holds across runs and between a title search and a running
  operation: all clients with the same rate share one `HttpClient`.
- **Caching:** one app-wide cache (`OpenLibraryCache`, up to 10,000 entries, 1-hour
  expiry) keeps found and not-found results, never errors. Running the operation again, or
  searching the same title again, sends no request for what is cached. Restarting
  OpenRefine empties it.
- **Retries:** the client reuses OpenRefine's `HttpClient`. That retries HTTP 429 and 503
  up to 3 times. It waits 1 s, 2 s, then 4 s without a contact, or 0.35 s, 0.7 s, then
  1.4 s with one (or the `Retry-After` value if the server sends one). A `Retry-After` over
  60 s isn't waited for: that 429/503 fails at once. Each request has a 30 s timeout.
- **Failures don't stop the run:** a lookup that fails (not found, error, retries used up)
  leaves a **blank cell**, and the next row is processed. One failed batch can leave up to
  50 rows blank. The optional `book_status` column says what happened to each row: `OK`,
  `Not found`, `Network error` or `Invalid ISBN`.
- **Nothing to look up:** if no row (among the rows that match the facets) has a valid ISBN,
  nothing is sent. The run stops with "No matching row has a valid ISBN in column …" and
  adds no columns. In title mode the message is "No matching row has a title with a chosen
  book in column …".
- **Title search failures:** a title whose search fails is reported in the picker ("Titles
  whose search failed, which stay blank") and the other titles are still searched.
- **No early stop:** the run never stops because Open Library is down. Every batch is
  tried, and the rows of each failed batch get "Network error". Andy proposed stopping
  after 3 failed batches in a row; this release keeps trying every batch (design.md,
  book-operation open question 2).

## 5. Running it locally

**Prerequisites** (from `AGENTS.md`):

- JDK 21–26
- Apache Maven
- Node.js 24+ (npm 11.16.0+)
- Git

Team machine used for testing (Lucien's): Windows 11 Home, `java version "26.0.1"
2026-04-21` (Oracle JDK), Apache Maven 3.9.16, Node.js 24.15.0.

**Get our branch:**

```bash
git fetch origin
git switch project   # our integration branch
```

**Build and run:**

```bash
# macOS / Linux
./refine build
./refine

# Windows (Command Prompt)
refine.bat build
refine.bat

# Windows (PowerShell)
.\refine.bat build
.\refine.bat
```

On Windows, use `refine.bat` also from Git Bash: `./refine` there does not detect
Windows (it only checks for Cygwin).

Then open <http://127.0.0.1:3333>.

**Try the feature:**

1. **Create Project** → **This Computer** → choose
   `GroupProject/sample-data/sample-books.csv` → **Next**. Leave **Parse cell text into
   numbers** off, or the ISBN-10s lose their leading zeros and become "Invalid ISBN".
   Then click **Create Project**.
2. **ISBN mode & invalid ISBN review:** set **Show** to **25 rows** (or page to page 2,
   where rows 14–16 are invalid). On the `isbn` column, open the column menu and choose
   **Edit column** → **Add book details…**. Keep **ISBN** selected; the warning flags the
   3 invalid ISBNs on the visible page. Optionally click **Review invalid ISBNs** to fix
   (e.g. `9780141439840` → `9780141439846`) or skip them one by one — each saved fix is
   its own Undo entry and updates the warning count on close. Optionally tick **Book title**
   (column `book_title`) and **Add status column**, then click **Fetch details**.
3. Check that the author, publisher and year columns appear (and the others you ticked),
   and that the status column shows `OK`, `Not found`, `Network error` or `Invalid ISBN` for
   each row.
4. **Title mode:** on the `title` column, choose **Edit column** → **Add book details…** →
   **Title**. Choose an **Edition** (best match, newest, oldest) and a **Language**.
   Optionally tick **ISBN-13** (column `isbn_13`). Click **Fetch details**.
5. The picker ("Choose the books") opens if a title matches several books. Choose a book or
   **Skip this title** for each title, then click **Fetch details**. A choice applies to
   every row with the same title. A title with one match is already chosen; a title with
   no match is not found.
6. Check that the new columns appear. Undo removes all of them in one step.

Notes on `sample-books.csv`:

- A blank `title_mode` cell means that row isn't a title-mode test.
- Three valid ISBNs (*1984*, *A Brief History of Time*, *The Catcher in the Rye*) have no
  `number_of_pages` in Open Library, so their page count stays blank.

## 6. Testing

Java tests use **TestNG** with **OkHttp MockWebServer** replaying **saved real responses**
from Open Library, or a Mockito mock of the client. They never call the live API, so they
work offline and don't use up Open Library's rate limit.

- Client tests: `main/tests/server/src/com/google/refine/openlibrary/`
- Operation tests: `main/tests/server/src/com/google/refine/operations/column/BookDetails*Tests.java`
- Command tests: `main/tests/server/src/com/google/refine/commands/column/`
- Saved responses: `main/tests/data/openlibrary/`

```bash
./refine test        # Windows: refine.bat test
```

To run only our tests:

```bash
mvn -pl modules/core,main test -Dtest='HttpClientTests,OpenLibrary*Tests,IsbnCleanerTests,TitleNormalizerTests,BookDetails*Tests,AddBookDetailsCommandTests,SearchBookTitlesCommandTests' -Dsurefire.failIfNoSpecifiedTests=false
```

It includes `modules/core` so that core is built from the source too. With `-pl main`
alone, Maven can use an old core jar from the local Maven repository, and then
`OpenLibraryClientTests.twoThreadsWithProductionClientsKeepTheSpacing` fails.

When adding a test case, save the response it needs in `main/tests/data/openlibrary/`.
Don't point the test at `openlibrary.org`.

**Cypress tests** (`main/tests/cypress/cypress/e2e/project/grid/column/edit-column/`):
`book_details.cy.js` (the dialog, 12 tests), `book_title_picker.cy.js` (the picker, 4 tests),
and `invalid_isbn_review.cy.js` (the invalid ISBN review dialog, 9 tests). They need
OpenRefine running on port 3333. `book_details.cy.js` and `book_title_picker.cy.js` stub
`add-book-details` and `search-book-titles`; `invalid_isbn_review.cy.js` runs real
`edit-one-cell` edits and Undo against OpenRefine (no Open Library calls).

```powershell
cd main/tests/cypress
# Windows only: Yarn's default Plug'n'Play mode fails with Node 24 (EBADF), and VS Code's
# terminal sets ELECTRON_RUN_AS_NODE, which stops Cypress from starting
$env:YARN_NODE_LINKER = 'node-modules'; Remove-Item Env:ELECTRON_RUN_AS_NODE
corepack yarn install
corepack yarn cypress run --browser electron --headless --spec "cypress/e2e/project/grid/column/edit-column/book_details.cy.js,cypress/e2e/project/grid/column/edit-column/book_title_picker.cy.js,cypress/e2e/project/grid/column/edit-column/invalid_isbn_review.cy.js"
```
