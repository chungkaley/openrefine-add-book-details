/*******************************************************************************
 * Copyright (C) 2026, OpenRefine contributors
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * 1. Redistributions of source code must retain the above copyright notice,
 *    this list of conditions and the following disclaimer.
 *
 * 2. Redistributions in binary form must reproduce the above copyright notice,
 *    this list of conditions and the following disclaimer in the documentation
 *    and/or other materials provided with the distribution.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
 * AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
 * IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
 * ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE
 * LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
 * CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
 * SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
 * INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN
 * CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
 * ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE
 * POSSIBILITY OF SUCH DAMAGE.
 ******************************************************************************/

package com.google.refine.operations.column;

import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertTrue;

import java.io.InputStream;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;

import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import org.mockito.ArgumentCaptor;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.BeforeTest;
import org.testng.annotations.Test;

import com.google.refine.RefineTest;
import com.google.refine.browsing.Engine;
import com.google.refine.browsing.EngineConfig;
import com.google.refine.expr.MetaParser;
import com.google.refine.grel.Parser;
import com.google.refine.model.Project;
import com.google.refine.openlibrary.BookDetails;
import com.google.refine.openlibrary.OpenLibraryClient;
import com.google.refine.openlibrary.OpenLibraryException;
import com.google.refine.openlibrary.OpenLibraryException.Kind;
import com.google.refine.operations.OperationRegistry;
import com.google.refine.operations.column.BookDetailsOperation.BookField;
import com.google.refine.operations.column.BookDetailsOperation.FieldColumn;
import com.google.refine.process.Process;
import com.google.refine.util.HttpClient;

public class BookDetailsProcessTests extends RefineTest {

    static final String GATSBY = "9780743273565", HOBBIT = "9780261102217", UNKNOWN = "9799999999990";
    // Open Library edition keys, as the title picker chooses them; UNKNOWN_EDITION has no record
    static final String GATSBY_EDITION = "OL1M", UNKNOWN_EDITION = "OL9M";
    static final BookDetails GATSBY_DETAILS = new BookDetails("F. Scott Fitzgerald", "Scribner", "2004", 180,
            List.of("Fiction", "Classics"));
    static final BookDetails HOBBIT_DETAILS = new BookDetails("J.R.R. Tolkien", "HarperCollins", "2009", 310,
            List.of("Fantasy"));
    static final EngineConfig ALL_ROWS = new EngineConfig(Collections.emptyList(), Engine.Mode.RowBased);

    OpenLibraryClient client;
    Map<String, BookDetails> catalog;
    Project project;

    @BeforeTest
    public void register() {
        OperationRegistry.registerOperation(getCoreModule(), "add-book-details", BookDetailsOperation.class);
    }

    @BeforeMethod
    public void setUp() throws Exception {
        MetaParser.registerLanguageParser("grel", "GREL", Parser.grelParser, "value"); // for the facet test
        client = mock(OpenLibraryClient.class);
        catalog = new HashMap<>(Map.of(GATSBY, GATSBY_DETAILS, HOBBIT, HOBBIT_DETAILS,
                GATSBY_EDITION, GATSBY_DETAILS));
        // answers like Open Library: an entry for every ISBN or edition key passed, null when unknown
        when(client.fetchByIsbns(anyList())).thenAnswer(inv -> answer(inv.getArgument(0)));
        when(client.fetchByEditionKeys(anyList())).thenAnswer(inv -> answer(inv.getArgument(0)));
    }

    @AfterMethod
    public void tearDown() {
        MetaParser.unregisterLanguageParser("grel");
    }

    Map<String, BookDetails> answer(List<String> isbns) {
        Map<String, BookDetails> m = new LinkedHashMap<>();
        isbns.forEach(i -> m.put(i, catalog.get(i)));
        return Collections.unmodifiableMap(m);
    }

    BookDetailsOperation op(EngineConfig engine, List<FieldColumn> fields, boolean status) {
        return new BookDetailsOperation(engine, "isbn", "isbn", fields, status, status ? "book_status" : "", null,
                () -> client);
    }

    /** Title mode on column "title", with the picker's choices: normalized title -> edition key. */
    BookDetailsOperation titleOp(Map<String, String> titleEditions, boolean status) {
        return new BookDetailsOperation(ALL_ROWS, "title", "title", AUTHOR, status, status ? "book_status" : "",
                titleEditions, () -> client);
    }

    /** Starts the process and waits up to 5 s for it to end (RefineTest.runAndWait races with a fast mock). */
    void runToEnd(Process process) throws InterruptedException {
        process.startPerforming(project.getProcessManager());
        for (int i = 0; i < 1500 && !process.isDone(); i++) {
            Thread.sleep(20);
        }
        assertTrue(process.isDone(), "process did not finish");
    }

    /** Runs a successful operation and checks that the added columns match getColumnsDiff(). */
    void run(BookDetailsOperation op) throws Exception {
        op.validate();
        List<String> before = new ArrayList<>(project.columnModel.getColumnNames());
        runToEnd(op.createProcess(project, new Properties()));
        List<String> added = project.columnModel.getColumnNames().stream().filter(n -> !before.contains(n)).toList();
        assertEquals(added, op.getColumnsDiff().get().getAddedColumnNames());
    }

    List<Object> values(String column) {
        int index = project.columnModel.getColumnByName(column).getCellIndex();
        return project.rows.stream().map(r -> r.getCellValue(index)).toList();
    }

    @SuppressWarnings("unchecked")
    List<List<String>> requests() throws Exception {
        ArgumentCaptor<List<String>> captor = ArgumentCaptor.forClass(List.class);
        verify(client, atLeastOnce()).fetchByIsbns(captor.capture());
        return captor.getAllValues();
    }

    /** "978" + 9-digit zero-padded n + ISBN-13 check digit (weights 1, 3). */
    static String isbn13(int n) {
        String body = "978" + String.format("%09d", n);
        int sum = 0;
        for (int i = 0; i < 12; i++) {
            sum += (body.charAt(i) - '0') * (i % 2 == 0 ? 1 : 3);
        }
        return body + (10 - sum % 10) % 10;
    }

    static final List<FieldColumn> AUTHOR = List.of(new FieldColumn(BookField.AUTHOR, "author"));
    static final List<FieldColumn> ALL_FIVE = List.of(new FieldColumn(BookField.AUTHOR, "author"),
            new FieldColumn(BookField.PUBLISHER, "publisher"), new FieldColumn(BookField.YEAR, "year"),
            new FieldColumn(BookField.PAGE_COUNT, "page_count"), new FieldColumn(BookField.SUBJECTS, "subjects"));

    @Test
    public void addsAuthorColumnNextToIsbnColumn() throws Exception { // the checkpoint demo
        project = createProject(new String[] { "isbn", "title" },
                new Serializable[][] { { GATSBY, "Gatsby" }, { "978-0-261-10221-7", "Hobbit" } });
        run(op(ALL_ROWS, AUTHOR, false));
        assertEquals(project.columnModel.getColumnNames(), List.of("isbn", "author", "title"));
        assertEquals(values("author"), List.of("F. Scott Fitzgerald", "J.R.R. Tolkien"));
        assertEquals(project.history.getLastPastEntries(0).size(), 1);
    }

    @Test
    public void writesEverySelectedField() throws Exception {
        project = createProject(new String[] { "isbn" }, new Serializable[][] { { GATSBY } });
        run(op(ALL_ROWS, ALL_FIVE, false));
        assertEquals(project.columnModel.getColumnNames(),
                List.of("isbn", "author", "publisher", "year", "page_count", "subjects"));
        assertEquals(project.rows.get(0).cells.stream().skip(1).map(c -> c.value).toList(),
                List.of("F. Scott Fitzgerald", "Scribner", 2004L, 180L, "Fiction| Classics"));
    }

    @Test
    public void invalidBlankAndNotFoundRowsGetNoCellAndOnlyValidIsbnsAreSent() throws Exception {
        project = createProject(new String[] { "isbn" },
                new Serializable[][] { { GATSBY }, { "9780306406158" }, { "" }, { null }, { UNKNOWN } });
        run(op(ALL_ROWS, AUTHOR, false));
        assertEquals(values("author"), Arrays.asList("F. Scott Fitzgerald", null, null, null, null));
        assertEquals(requests(), List.of(List.of(GATSBY, UNKNOWN)));
    }

    @Test
    public void sendsDistinctIsbnsInBatchesOfMaxBatchSize() throws Exception {
        Serializable[][] grid = new Serializable[130][];
        for (int i = 0; i < 130; i++) {
            grid[i] = new Serializable[] { isbn13(i % 120) }; // 120 distinct, the first 10 twice
        }
        project = createProject(new String[] { "isbn" }, grid);
        run(op(ALL_ROWS, AUTHOR, false));
        assertEquals(requests().stream().map(List::size).toList(), List.of(50, 50, 20));
    }

    @Test
    public void failedBatchLeavesItsRowsBlankAndTheRunContinues() throws Exception {
        Serializable[][] grid = new Serializable[60][];
        for (int i = 0; i < 60; i++) {
            grid[i] = new Serializable[] { isbn13(i) };
            catalog.put(isbn13(i), GATSBY_DETAILS);
        }
        project = createProject(new String[] { "isbn" }, grid);
        when(client.fetchByIsbns(anyList()))
                .thenThrow(new OpenLibraryException(Kind.TIMEOUT, null, "u", 50, null, "timeout", null))
                .thenAnswer(inv -> answer(inv.getArgument(0)));
        run(op(ALL_ROWS, AUTHOR, false));
        assertTrue(values("author").subList(0, 50).stream().allMatch(Objects::isNull));
        assertTrue(values("author").subList(50, 60).stream().allMatch("F. Scott Fitzgerald"::equals));
    }

    @Test
    public void sameIsbnWrittenTwoWaysIsLookedUpOnce() throws Exception { // Review Focus 1
        project = createProject(new String[] { "isbn" }, new Serializable[][] { { "978-0-7432-7356-5" }, { GATSBY } });
        run(op(ALL_ROWS, AUTHOR, false));
        assertEquals(requests(), List.of(List.of(GATSBY)));
        assertEquals(values("author"), List.of("F. Scott Fitzgerald", "F. Scott Fitzgerald"));
    }

    @Test
    public void whitespaceOnlyCellsAreBlankAndNotSent() throws Exception { // Review Focus 2
        project = createProject(new String[] { "isbn" }, new Serializable[][] { { "   " }, { "\u00a0" }, { GATSBY } });
        run(op(ALL_ROWS, AUTHOR, true));
        assertEquals(requests(), List.of(List.of(GATSBY)));
        assertEquals(values("author"), Arrays.asList(null, null, "F. Scott Fitzgerald"));
        assertEquals(values("book_status"), Arrays.asList(null, null, "OK")); // blank, not "Invalid ISBN"
    }

    @Test
    public void numericCellIsLookedUp() throws Exception { // Review Focus 3
        project = createProject(new String[] { "isbn" }, new Serializable[][] { { 9780743273565L } });
        run(op(ALL_ROWS, AUTHOR, false));
        assertEquals(values("author"), List.of("F. Scott Fitzgerald"));
    }

    /** Only the rows whose "group" cell is "a". */
    static EngineConfig groupA() {
        return EngineConfig.deserialize("{\"facets\":[{\"type\":\"list\",\"name\":\"group\","
                + "\"columnName\":\"group\",\"expression\":\"value\",\"omitBlank\":false,\"omitError\":false,"
                + "\"selection\":[{\"v\":{\"v\":\"a\",\"l\":\"a\"}}],\"selectBlank\":false,\"selectError\":false,"
                + "\"invert\":false}],\"mode\":\"row-based\"}");
    }

    @Test
    public void onlyFacetedRowsAreLookedUp() throws Exception { // Review Focus 4
        project = createProject(new String[] { "isbn", "group" },
                new Serializable[][] { { GATSBY, "a" }, { HOBBIT, "b" } });
        run(op(groupA(), AUTHOR, false));
        assertEquals(requests(), List.of(List.of(GATSBY)));
        assertEquals(values("author"), Arrays.asList("F. Scott Fitzgerald", null));
    }

    @Test
    public void undoRemovesAllColumnsAndRedoRestoresThemWithoutRefetching() throws Exception { // Review Focus 5
        project = createProject(new String[] { "isbn" }, new Serializable[][] { { GATSBY } });
        run(op(ALL_ROWS, List.of(new FieldColumn(BookField.AUTHOR, "author"),
                new FieldColumn(BookField.YEAR, "year")), false));
        long entryId = project.history.getLastPastEntries(1).get(0).id;
        project.history.undoRedo(0);
        assertEquals(project.columnModel.getColumnNames(), List.of("isbn"));
        project.history.undoRedo(entryId);
        assertEquals(project.columnModel.getColumnNames(), List.of("isbn", "author", "year"));
        assertEquals(values("year"), List.of(2004L));
        verify(client, times(1)).fetchByIsbns(anyList());
    }

    String failureMessage() {
        return project.getProcessManager().getJsonExceptions().get(0).message;
    }

    void assertNothingAdded(String... columns) {
        assertEquals(project.columnModel.getColumnNames(), List.of(columns));
        assertEquals(project.history.getLastPastEntries(0).size(), 0);
    }

    @Test
    public void cancelBetweenBatchesStopsAndAddsNoHistoryEntry() throws Exception {
        Serializable[][] grid = new Serializable[60][];
        for (int i = 0; i < 60; i++)
            grid[i] = new Serializable[] { isbn13(i) };
        project = createProject(new String[] { "isbn" }, grid);
        Process process = op(ALL_ROWS, AUTHOR, false).createProcess(project, new Properties());
        when(client.fetchByIsbns(anyList())).thenAnswer(inv -> {
            process.cancel(); // the user clicks Cancel while batch 1 is in flight
            return answer(inv.getArgument(0));
        });
        runToEnd(process);
        verify(client, times(1)).fetchByIsbns(anyList());
        assertNothingAdded("isbn");
    }

    @Test
    public void interruptedLookupFailsTheRunAndAddsNoHistoryEntry() throws Exception {
        project = createProject(new String[] { "isbn" }, new Serializable[][] { { GATSBY } });
        when(client.fetchByIsbns(anyList()))
                .thenThrow(new OpenLibraryException(Kind.INTERRUPTED, null, "u", 1, null, "interrupted", null));
        runToEnd(op(ALL_ROWS, AUTHOR, false).createProcess(project, new Properties()));
        assertNothingAdded("isbn");
        assertTrue(failureMessage().contains("INTERRUPTED"));
    }

    @Test
    public void cancelDuringARequestStopsSilently() throws Exception {
        project = createProject(new String[] { "isbn" }, new Serializable[][] { { GATSBY } });
        Process process = op(ALL_ROWS, AUTHOR, false).createProcess(project, new Properties());
        when(client.fetchByIsbns(anyList())).thenAnswer(inv -> {
            process.cancel(); // Cancel interrupts the thread; the client then reports INTERRUPTED
            throw new OpenLibraryException(Kind.INTERRUPTED, null, "u", 1, null, "interrupted", null);
        });
        runToEnd(process);
        assertNothingAdded("isbn");
        assertNull(project.getProcessManager().getJsonExceptions());
    }

    @Test
    public void unexpectedExceptionFailsTheRunWithItsMessage() throws Exception {
        project = createProject(new String[] { "isbn" }, new Serializable[][] { { GATSBY } });
        when(client.fetchByIsbns(anyList())).thenThrow(new IllegalStateException("parser exploded"));
        runToEnd(op(ALL_ROWS, AUTHOR, false).createProcess(project, new Properties()));
        assertNothingAdded("isbn");
        assertTrue(failureMessage().contains("parser exploded"));
    }

    @Test
    public void failsBeforeStartWhenSourceColumnIsMissing() throws Exception {
        project = createProject(new String[] { "other" }, new Serializable[][] { { GATSBY } });
        runToEnd(op(ALL_ROWS, AUTHOR, false).createProcess(project, new Properties()));
        assertEquals(failureMessage(), "No column named isbn");
        assertNothingAdded("other");
        verify(client, never()).fetchByIsbns(anyList());
    }

    @Test
    public void failsBeforeStartWhenANewColumnNameExists() throws Exception {
        project = createProject(new String[] { "isbn", "author" }, new Serializable[][] { { GATSBY, "x" } });
        runToEnd(op(ALL_ROWS, AUTHOR, false).createProcess(project, new Properties()));
        assertEquals(failureMessage(), "Another column already named author");
        assertNothingAdded("isbn", "author");
    }

    @Test
    public void failsWithoutAddingColumnsWhenNoRowHasAValidIsbn() throws Exception {
        project = createProject(new String[] { "isbn" },
                new Serializable[][] { { "9780306406158" }, { "" }, { null }, { "   " } });
        runToEnd(op(ALL_ROWS, AUTHOR, true).createProcess(project, new Properties()));
        assertEquals(failureMessage(), "No matching row has a valid ISBN in column isbn");
        assertNothingAdded("isbn"); // not even the status column
        verify(client, never()).fetchByIsbns(anyList());
    }

    @Test
    public void failsWhenTheOnlyValidIsbnsAreOutsideTheFacet() throws Exception {
        project = createProject(new String[] { "isbn", "group" },
                new Serializable[][] { { "not an isbn", "a" }, { GATSBY, "b" } });
        runToEnd(op(groupA(), AUTHOR, false).createProcess(project, new Properties()));
        assertEquals(failureMessage(), "No matching row has a valid ISBN in column isbn");
        assertNothingAdded("isbn", "group");
    }

    @Test
    public void failsWhenTheClientCannotBeCreated() throws Exception {
        project = createProject(new String[] { "isbn" }, new Serializable[][] { { GATSBY } });
        BookDetailsOperation op = new BookDetailsOperation(ALL_ROWS, "isbn", "isbn", AUTHOR, false, "", null, () -> {
            throw new IllegalArgumentException("Invalid Java system property refine.openlibrary.url='x'");
        });
        runToEnd(op.createProcess(project, new Properties()));
        assertTrue(failureMessage().contains("refine.openlibrary.url"));
        assertNothingAdded("isbn");
    }

    @Test
    public void clientRejectingAnIsbnFailsTheRunInsteadOfWritingNetworkError() throws Exception {
        project = createProject(new String[] { "isbn" }, new Serializable[][] { { GATSBY } });
        when(client.fetchByIsbns(anyList())).thenThrow(new IllegalArgumentException("Not a clean ISBN"));
        runToEnd(op(ALL_ROWS, AUTHOR, false).createProcess(project, new Properties()));
        assertTrue(failureMessage().contains("Not a clean ISBN"));
        assertNothingAdded("isbn");
    }

    @Test
    public void statusColumnRecordsEachRowsOutcome() throws Exception {
        project = createProject(new String[] { "isbn" },
                new Serializable[][] { { GATSBY }, { UNKNOWN }, { "9780306406158" }, { "  " } });
        run(op(ALL_ROWS, AUTHOR, true));
        assertEquals(project.columnModel.getColumnNames(), List.of("isbn", "author", "book_status"));
        assertEquals(values("book_status"), Arrays.asList("OK", "Not found", "Invalid ISBN", null));
    }

    @Test
    public void statusColumnShowsNetworkErrorForAFailedBatch() throws Exception {
        project = createProject(new String[] { "isbn" }, new Serializable[][] { { GATSBY } });
        when(client.fetchByIsbns(anyList()))
                .thenThrow(new OpenLibraryException(Kind.SERVER_ERROR, 503, "u", 1, null, "down", null));
        run(op(ALL_ROWS, AUTHOR, true));
        assertEquals(values("book_status"), List.of("Network error"));
        assertEquals(values("author"), Arrays.asList((Object) null));
    }

    @SuppressWarnings("unchecked")
    List<List<String>> editionRequests() throws Exception {
        ArgumentCaptor<List<String>> captor = ArgumentCaptor.forClass(List.class);
        verify(client, atLeastOnce()).fetchByEditionKeys(captor.capture());
        return captor.getAllValues();
    }

    @Test
    public void titleModeFetchesTheChosenEditionOfEachTitle() throws Exception {
        project = createProject(new String[] { "title" }, new Serializable[][] {
                { "The Great Gatsby" }, { "  the great   GATSBY " }, // the same title, looked up once
                { "The Hobbit" }, // its chosen edition has no Open Library record
                { "Dracula" }, // no match, or skipped in the picker: no entry
                { "" } });
        run(titleOp(Map.of("the great gatsby", GATSBY_EDITION, "the hobbit", UNKNOWN_EDITION), true));
        assertEquals(project.columnModel.getColumnNames(), List.of("title", "author", "book_status"));
        assertEquals(values("author"), Arrays.asList("F. Scott Fitzgerald", "F. Scott Fitzgerald", null, null, null));
        assertEquals(values("book_status"), Arrays.asList("OK", "OK", "Not found", "Not found", null));
        assertEquals(editionRequests(), List.of(List.of(GATSBY_EDITION, UNKNOWN_EDITION)));
        verify(client, never()).fetchByIsbns(anyList());
    }

    @Test
    public void isbnModeCanAddTheBooksTitle() throws Exception {
        catalog.put(GATSBY, new BookDetails("F. Scott Fitzgerald", "Scribner", "2004", 180, List.of(),
                "The Great Gatsby", GATSBY));
        project = createProject(new String[] { "isbn" }, new Serializable[][] { { GATSBY }, { UNKNOWN } });
        run(op(ALL_ROWS, List.of(new FieldColumn(BookField.TITLE, "title"), new FieldColumn(BookField.AUTHOR,
                "author")), false));
        assertEquals(project.columnModel.getColumnNames(), List.of("isbn", "title", "author"));
        assertEquals(values("title"), Arrays.asList("The Great Gatsby", null));
    }

    @Test
    public void titleModeCanAddTheBooksIsbn13() throws Exception {
        catalog.put(GATSBY_EDITION, new BookDetails("F. Scott Fitzgerald", "Scribner", "2004", 180, List.of(),
                "The Great Gatsby", GATSBY));
        project = createProject(new String[] { "title" },
                new Serializable[][] { { "The Great Gatsby" }, { "The Hobbit" }, { "Dracula" } });
        run(new BookDetailsOperation(ALL_ROWS, "title", "title", List.of(new FieldColumn(BookField.ISBN_13, "isbn_13")),
                false, "", Map.of("the great gatsby", GATSBY_EDITION, "the hobbit", UNKNOWN_EDITION), () -> client));
        assertEquals(project.columnModel.getColumnNames(), List.of("title", "isbn_13"));
        assertEquals(values("isbn_13"), Arrays.asList(GATSBY, null, null));
    }

    @Test
    public void titleModeFailsWithoutAddingColumnsWhenNoTitleHasAChosenBook() throws Exception {
        project = createProject(new String[] { "title" }, new Serializable[][] { { "Dracula" }, { "" } });
        runToEnd(titleOp(Map.of("the great gatsby", GATSBY_EDITION), true).createProcess(project, new Properties()));
        assertEquals(failureMessage(), "No matching row has a title with a chosen book in column title");
        assertNothingAdded("title");
        verify(client, never()).fetchByEditionKeys(anyList());
    }

    @Test
    public void fillsEveryFieldFromARealBooksApiResponse() throws Exception {
        String fixture;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("openlibrary/books-api-two-isbns.json")) {
            fixture = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse.Builder().setHeader("Content-Type", "application/json").body(fixture).build());
            project = createProject(new String[] { "isbn" },
                    new Serializable[][] { { "978-0-7432-7356-5" }, { "9780261102217" }, { "9780306406158" } });
            run(new BookDetailsOperation(ALL_ROWS, "isbn", "isbn", ALL_FIVE, true, "book_status", null,
                    () -> new OpenLibraryClient(server.url("/").toString(), null, new HttpClient(0, 1, 30))));
            assertEquals(server.getRequestCount(), 1);
            assertEquals(server.takeRequest().getUrl().queryParameter("bibkeys"),
                    "ISBN:9780743273565,ISBN:9780261102217");
        }
        assertEquals(values("author"), Arrays.asList("F. Scott Fitzgerald", "J.R.R. Tolkien", null));
        assertEquals(values("publisher"), Arrays.asList("Independently Published", "HarperCollins", null));
        assertEquals(values("year"), Arrays.asList(2021L, 2009L, null));
        assertEquals(values("page_count"), Arrays.asList(208L, 310L, null));
        assertEquals(values("subjects"), Arrays.asList(
                "Modern fiction| Traffic accidents| First loves| Classics| Literature| Fiction",
                "Fantasy| Arkenstone| Battle of Five Armies| invisibility| thrushes| eagles", null));
        assertEquals(values("book_status"), Arrays.asList("OK", "OK", "Invalid ISBN"));
    }

    @Test
    public void fillsTitleFromARealBooksApiResponse() throws Exception {
        String fixture;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("openlibrary/books-api-two-isbns.json")) {
            fixture = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse.Builder().setHeader("Content-Type", "application/json").body(fixture).build());
            project = createProject(new String[] { "isbn" },
                    new Serializable[][] { { "978-0-7432-7356-5" }, { "9780261102217" } });
            run(new BookDetailsOperation(ALL_ROWS, "isbn", "isbn", List.of(new FieldColumn(BookField.TITLE, "title")),
                    false, "", null,
                    () -> new OpenLibraryClient(server.url("/").toString(), null, new HttpClient(0, 1, 30))));
        }
        assertEquals(values("title"), List.of("The Great Gatsby", "The Hobbit"));
    }
}
