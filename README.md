# Add Book Details from Open Library: an OpenRefine Feature

A new OpenRefine feature that automatically fills in book details (author, publisher, publication year, page count, and subjects) from the free [Open Library API](https://openlibrary.org/developers/api), using a column of ISBNs or book titles.

Built by **Group Mia #1** (Andy, Kaley, Lucien, Nicole) as the Group Project for **CSE 190: Working with Large Codebases** at UC San Diego, Fall 2026. Shared publicly with permission as a portfolio copy.

---

## Why

Book lists in OpenRefine often have only an ISBN or a title, so details like the author and publisher have to be looked up by hand, one row at a time. **Add book details…** looks them all up at once.

**Who it's for:** librarians and bookstore owners, students and researchers, and anyone organizing a reading list.

## What it does

From a column menu, choose **Edit column → Add book details…** and pick:

- **Lookup mode:** by ISBN, or by title (title mode opens a picker so you can choose the right book when a title matches several)
- **Fields to add:** each one becomes a new column (author, publisher, publication year, page count, subjects, title, ISBN-13)

Then click **Fetch details**. The new columns appear when it's done, and **one Undo** removes all of them.

## How it works

| Layer | What it does | Main files |
|---|---|---|
| Dialog (browser) | Menu item, options, ISBN warnings | `menu-edit-column.js`, `book-details-dialog.html` |
| Title picker | Title mode only: search, then choose a book when a title has several matches | `book-title-picker.js`, `SearchBookTitlesCommand.java`, `TitleNormalizer.java` |
| Command | Receives the request and builds the operation | `AddBookDetailsCommand.java` |
| Operation | Runs in the background, checks ISBNs, batches lookups, saved in project history | `BookDetailsOperation.java`, `IsbnCleaner.java` |
| API client | Calls Open Library, with a shared cache | `OpenLibraryClient.java`, `OpenLibraryCache.java`, `HttpClient.java` |

**Key design decisions**

- **50 ISBNs per request** instead of one per row, since Open Library allows only 1–3 requests a second. Progress and Cancel still work.
- **Every ISBN is checked before sending** (format and check digit). Bad ones are skipped and marked "Invalid ISBN."
- **A failure never stops the run.** A failed batch gets "Network error," and the next batch runs.
- **One Undo removes every new column:** one history entry, not one per column.
- **Reuses OpenRefine's HttpClient,** which already retries on 429/503, with a 30-second timeout added.
- **The contact email is a preference,** not a dialog field, so it never ends up in project history or exports.

## Testing

| Metric | Result |
|---|---|
| Java tests (client, operation, commands, HttpClient) | **254** |
| Cypress browser tests (dialog, title picker, ISBN review) | **25** |
| Mutants killed, Open Library client (PIT) | **176 / 179** |
| Lines covered, Open Library client (JaCoCo) | **309 / 309** |

Tests run against a **fake Open Library server** with 7 saved real responses, so no test calls the real API. We also spot-checked the live Open Library site.

## Who built what

| Member | Area | PRs |
|---|---|---|
| Andy | Open Library client: batched ISBN lookup, error handling, HttpClient fixes, cache and title-search design | #27 |
| Lucien | Command and operation: ISBN checks, batching, status, Undo; title mode search and picker | #28 #30 #31 |
| Nicole | Menu item and dialog: fields, ISBN warning, edition and language options; dialog Cypress tests | #25 |
| **Kaley** | **Title picker design** (when it opens, matching, what replay saves); **"Review invalid ISBNs" dialog** and its Cypress tests; sample data and setup notes | **#29 #35** |

Everyone contributed to the design doc and journal, and reviewed each other's PRs.

## How we used AI

This project was built with an AI coding agent, as the course required. We had the agent plan before coding, wrote the spec first, and had fresh agents write tests from the spec alone, without seeing the code. We checked the agent's claims against the live Open Library API and used mutation testing to make sure the tests actually catch bugs. Every change was reviewed by a teammate before merging. The agent wrote most of the code; its own design calls are marked in `design.md`.

## Run it

```bash
./refine        # Mac / Linux
refine.bat      # Windows
```

Requires JDK 11+, Apache Maven, and Node.js 18+. Open a project with a column of ISBNs or titles, then use **Edit column → Add book details…**

---

## About OpenRefine

This feature is built on [OpenRefine](https://github.com/OpenRefine/OpenRefine), a Java-based power tool for loading, cleaning, reconciling, and augmenting data from a web browser.

- Official website: https://openrefine.org
- Community forum: https://forum.openrefine.org
- User manual: https://openrefine.org/docs

OpenRefine was created by Metaweb Technologies, Inc. and originally written and conceived by [David Huynh](https://github.com/dfhuynh). Since 2020, it has been fiscally sponsored by [Code for Science and Society](https://www.codeforsociety.org/).

## License

OpenRefine is open source software licensed under the BSD license in [LICENSE.txt](LICENSE.txt). See the `licenses` folders under `/main/webapp/` and within each `/extensions` folder for the open source libraries OpenRefine depends on.
