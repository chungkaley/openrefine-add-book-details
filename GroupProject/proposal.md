# Group Project Proposal: Book Details by ISBN or Title

**Group:** openRefine-group-mia-1                   
**Members:** Andy, Kaley, Lucien, Nicole

---

## The Feature

### What it does and who uses it

Many datasets about books contain only identifiers (ISBNs, catalog numbers, or bare titles) with little or no accompanying metadata. A librarian cataloging a donated collection, a researcher building a reading list corpus, or a data curator cleaning up a library system export might have thousands of rows where each row is just an ISBN. To get the author, publisher, publication year, page count, or subject tags they need, they currently have to look each book up by hand, write a custom script, or pay for a commercial data service. That is slow, error-prone, and out of reach for non-programmers.

**What the feature does:** "Add book details…" is a new menu item in every column's dropdown inside OpenRefine. When a user clicks it on a column of ISBNs or book titles, a dialog opens that lets them choose which fields to fetch (author, publisher, year published, page count, subjects) and what to name the resulting new columns. OpenRefine then calls the free Open Library API in the background (batching several ISBNs per request to stay within rate limits) and appends the requested columns to the right of the source column. Invalid ISBNs are caught before any network call is made, and the user can choose to skip bad rows or review them first. For title searches, when multiple editions match the same title, a picker dialog lets the user select the right one. Failed lookups are written as a blank cell so the rest of the dataset is not held up.

**Who uses it:** The primary users are librarians, archivists, and library-system data curators who maintain spreadsheets or exported catalog records and need to bulk-enrich them without writing code. Secondary users are academic researchers and digital-humanities students who assemble reading-list datasets and want structured metadata (publication year, page count, subjects) for analysis. Both groups already use OpenRefine for cleaning and transforming tabular data, so this feature fits directly into their existing workflow with no new tools to learn.

---

## Diagrams

### User walkthrough example

**Step 1 - Column dropdown menu**

The user clicks the triangle on their ISBN (or title) column header to open the column menu, which now includes an "Add book details…" option:

```
┌─────────────────────────┐
│ ▼ ISBN                  │
├─────────────────────────┤
│  Sort                   │
│  Facet                  │
│  Edit cells          ▶  │
│  Edit column         ▶  │
│  ─────────────────────  │
│  Add book details…  ★   │  ← new menu item
└─────────────────────────┘
```

---

**Step 2 - "Add Book Details" dialog**

A modal lets the user choose which fields to fetch and what to name the new columns. Invalid ISBNs are flagged before the fetch starts.

```
┌──────────────────────────────────────────────────┐
│  Add Book Details from Open Library              │
├──────────────────────────────────────────────────┤
│  Source column:  [ISBN ▼]                        │
│  Look up by:     (•) ISBN   ( ) Title            │
│                                                  │
│  Fields to fetch:                                │
│   ☑ Author          → new column: [author     ]  │
│   ☑ Publisher       → new column: [publisher  ]  │
│   ☑ Year published  → new column: [year       ]  │
│   ☑ Page count      → new column: [page_count ]  │
│   ☐ Subjects        → new column: [subjects   ]  │
│                                                  │
│  ⚠ 2 invalid ISBNs found (rows 4, 11).           │
│    [ Skip them ]  [ Review before fetching ]     │
│                                                  │
│              [ Cancel ]  [ Fetch details ]       │
└──────────────────────────────────────────────────┘
```

---

**Step 3 - Multiple results picker (title search only)**

When a title search returns more than one result, a secondary dialog lets the user pick the right book:

```
┌──────────────────────────────────────────────────────┐
│  Multiple matches for "The Hobbit"  (row 7)          │
├──────────────────────────────────────────────────────┤
│  ( ) The Hobbit – J.R.R. Tolkien, 1937, 310 pp       │
│  ( ) The Hobbit (Illustrated Ed.) – Tolkien, 1997    │
│  ( ) The Hobbit: An Unexpected Journey (film tie-in) │
│                                                      │
│  Apply this choice to all identical titles  [ ]      │
│                                                      │
│              [ Skip row ]   [ Select ]               │
└──────────────────────────────────────────────────────┘
```

---

**Step 4 - Enriched dataset**

After fetching, new columns are appended to the right of the source column:

```
┌──────────────────┬────────────────────┬──────────────┬──────┬────────────┐
│ ISBN             │ author             │ publisher    │ year │ page_count │
├──────────────────┼────────────────────┼──────────────┼──────┼────────────┤
│ 9780261102217    │ J.R.R. Tolkien     │ HarperCollins│ 1999 │ 1178       │
│ 9780743273565    │ F. Scott Fitzgerald│ Scribner     │ 2004 │ 180        │
│ INVALID          │ [not fetched]      │              │      │            │
└──────────────────┴────────────────────┴──────────────┴──────┴────────────┘
```

### How a lookup works

```mermaid
flowchart TD
    A([User clicks column menu]) --> B[Selects 'Add book details…']
    B --> C{Look up by?}

    C -->|ISBN| D[Validate ISBN-10 / ISBN-13\ncheck digits]
    C -->|Title| E[Title search request]

    D -->|Invalid| F[Flag rows - skip or review]
    D -->|Valid| G[Open Library Books API\n/api/books?bibkeys=ISBN:…]

    E --> H[Open Library Search API\n/search.json?title=…]
    H -->|1 result| G
    H -->|Multiple results| I[Multi-match picker dialog]
    I --> G
    H -->|0 results| J[Mark row as not found]

    G -->|Success| K[Parse JSON response\nauthor, publisher, year,\npage count, subjects]
    G -->|Rate limit 429| L[Exponential backoff\n& retry]
    L --> G
    G -->|Not found| J

    K --> M[Column mapping dialog\nchoose fields + output names]
    M --> N[Append new columns\nto OpenRefine project]

    F --> N
    J --> N
```

---

## External Service

**Service:** Open Library API (https://openlibrary.org/developers/api)

**What we use it for:**

Looking up book metadata that is missing from the user's dataset. Given an ISBN or a title, we fetch the author, publisher, year published, page count, and subjects, and write them into new columns.

**How we use it:**

We make HTTP requests from OpenRefine's backend to Open Library's public web server. Nothing runs locally, and no account or API key is needed. We use two endpoints, and both return JSON:

- **ISBN lookup:** the Books API, `https://openlibrary.org/api/books?bibkeys=ISBN:<isbn>&format=json&jscmd=data`. One request can carry several ISBNs, which keeps the number of requests low.
- **Title lookup:** the Search API, `https://openlibrary.org/search.json?title=<title>`. It returns a list of matching books, which is what our multiple-match picker shows.

Open Library allows 1 request per second by default, and 3 per second for requests that identify themselves with a User-Agent header (application name and contact email). We will send that header, batch several ISBNs into one request, cache repeated lookups, and retry after a wait if we are told to slow down. This is enough for our demo and our tests, which use a mock server.

**Cost:** Free, no credit card required.

**Minimal working form by checkpoint:**

We have confirmed that a real call works with no setup. This command returns the title, author, publisher, publish date, page count, and subjects for one ISBN:
```
curl "https://openlibrary.org/api/books?bibkeys=ISBN:9780743273565&format=json&jscmd=data"
```

By the checkpoint, OpenRefine will make this same call from the "Add book details…" menu item and write the author into a new column.

---

## The Plan

### By the checkpoint (Mon 11/23)

- OpenRefine makes real calls to the Open Library Books API, and every member can run it from our setup notes.
- A first version of "Add book details…" works on a column of valid ISBNs and adds one new column (author).
- Invalid ISBNs are skipped and not sent to the API.
- We can show it live on a small sample dataset.

### By the final PR (Wed 12/9)

- The full dialog: choose ISBN or title lookup, pick which fields to fetch, and name the new columns.
- ISBN-10 and ISBN-13 check-digit validation, with a skip-or-review step before fetching.
- Title search, including a picker for titles with several matches and an edition preference (first published or latest edition).
- Handle bad input and failures: books that are not found, empty cells, rate limits, and Open Library being slow or down.
- A progress indicator with a way to cancel a long fetch.
- Tests, including tests that pretend to be Open Library, plus documentation, a design document, sample data, and the demo video.
