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

package com.google.refine.openlibrary;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNotSame;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertSame;
import static org.testng.Assert.assertThrows;
import static org.testng.Assert.assertTrue;
import static org.testng.Assert.expectThrows;
import static org.testng.Assert.fail;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import mockwebserver3.Dispatcher;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import mockwebserver3.RecordedRequest;
import okhttp3.HttpUrl;
import okio.Buffer;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.mockito.stubbing.Answer;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import com.google.refine.ProjectManager;
import com.google.refine.RefineServlet;
import com.google.refine.RefineTest;
import com.google.refine.openlibrary.OpenLibraryException.Kind;
import com.google.refine.preference.PreferenceStore;
import com.google.refine.util.HttpClient;
import com.google.refine.util.ParsingUtilities;

/**
 * Tests for {@link OpenLibraryClient} against a {@link MockWebServer} that serves saved, trimmed real Open Library
 * responses from {@code main/tests/data/openlibrary/}. These tests never call the real API.
 */
public class OpenLibraryClientTests extends RefineTest {

    private static final String GATSBY = "9780743273565";
    private static final String HOBBIT = "9780261102217";
    /** Well-formed ISBN-13 that Open Library has no record for (it is simply left out of the response). */
    private static final String UNKNOWN = "9799999999990";

    private static final List<String> HOBBIT_SUBJECTS = List.of("Fantasy", "Arkenstone", "Battle of Five Armies",
            "invisibility", "thrushes", "eagles");

    private MockWebServer server;
    /** The base URL property as it was before the test, put back after it. */
    private String baseUrlPropertyBefore;
    /** The app-wide cache as it was before the test, put back after it. */
    private OpenLibraryCache sharedCacheBefore;

    @BeforeMethod
    public void startMockServer() throws IOException {
        baseUrlPropertyBefore = System.getProperty(OpenLibraryClient.BASE_URL_PROPERTY);
        // Most tests count requests, also with the production constructors, so by default the app-wide cache keeps
        // nothing here. The caching tests put in a cache of their own.
        sharedCacheBefore = OpenLibraryCache.replaceShared(OpenLibraryCache.disabled());
        server = new MockWebServer();
        server.start();
    }

    @AfterMethod
    public void stopMockServer() throws IOException {
        try {
            server.close();
        } finally {
            restoreProperty(OpenLibraryClient.BASE_URL_PROPERTY, baseUrlPropertyBefore);
            OpenLibraryCache.replaceShared(sharedCacheBefore);
            // never leak an interrupt flag into the next test
            Thread.interrupted();
        }
    }

    /** Sets a system property back to the value it had, or clears it if it had none. */
    private static void restoreProperty(String name, String value) {
        if (value == null) {
            System.clearProperty(name);
        } else {
            System.setProperty(name, value);
        }
    }

    /** Client pointed at the mock server with no throttle delay, near-instant retries and the production timeout. */
    private OpenLibraryClient client(String contact) {
        return new OpenLibraryClient(server.url("/").toString(), contact, new HttpClient(0, 1, 30));
    }

    private static String fixture(String name) throws IOException {
        try (InputStream in = OpenLibraryClientTests.class.getClassLoader().getResourceAsStream("openlibrary/" + name)) {
            assertNotNull(in, "missing test fixture openlibrary/" + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private void enqueueJson(String body) {
        server.enqueue(new MockResponse.Builder()
                .setHeader("Content-Type", "application/json")
                .body(body)
                .build());
    }

    private void enqueueStatus(int code, String body) {
        server.enqueue(new MockResponse.Builder().code(code).body(body).build());
    }

    private RecordedRequest takeRequest() throws InterruptedException {
        RecordedRequest request = server.takeRequest(5, TimeUnit.SECONDS);
        assertNotNull(request, "expected a request to reach the mock server");
        return request;
    }

    private OpenLibraryException fetchExpectingFailure(OpenLibraryClient client, List<String> isbns) {
        return expectThrows(OpenLibraryException.class, () -> client.fetchByIsbns(isbns));
    }

    // ===== requests, results, field mapping =====

    // ---- helpers for this section ----

    /** Longest record text shown in a failure message. */
    private static String shortened(String text) {
        return text.length() <= 200 ? text : text.substring(0, 200) + "... (" + text.length() + " characters)";
    }

    /**
     * Serves one record under the Hobbit's key and returns what fetchByIsbns makes of it (never null: it was found).
     */
    private BookDetails detailsViaClient(String recordJson) throws Exception {
        enqueueJson("{\"ISBN:" + HOBBIT + "\": " + recordJson + "}");
        BookDetails details = client(null).fetchByIsbns(List.of(HOBBIT)).get(HOBBIT);
        assertNotNull(details, "a JSON object under ISBN:" + HOBBIT + " is a found record");
        return details;
    }

    /** What the record mapping makes of the record when called directly. */
    private static BookDetails detailsDirect(String recordJson) throws IOException {
        return OpenLibraryClient.parseBookDetails(ParsingUtilities.mapper.readTree(recordJson));
    }

    private static void assertFields(String how, String recordJson, BookDetails actual, String author, String publisher,
            String year, Integer pageCount, List<String> subjects) {
        String context = how + ", record " + shortened(recordJson);
        assertEquals(actual.getAuthor(), author, "author " + context);
        assertEquals(actual.getPublisher(), publisher, "publisher " + context);
        assertEquals(actual.getYearPublished(), year, "year " + context);
        assertEquals(actual.getPageCount(), pageCount, "page count " + context);
        assertEquals(actual.getSubjects(), subjects, "subjects " + context);
    }

    /** Checks the same five expected fields through fetchByIsbns (a mock response) and through parseBookDetails. */
    private void assertMapped(String recordJson, String author, String publisher, String year, Integer pageCount,
            List<String> subjects) throws Exception {
        assertFields("via fetchByIsbns", recordJson, detailsViaClient(recordJson), author, publisher, year, pageCount,
                subjects);
        assertFields("via parseBookDetails", recordJson, detailsDirect(recordJson), author, publisher, year,
                pageCount, subjects);
    }

    // ---- the request ----

    /**
     * One call whose nine inputs are, in order: an ISBN-13, an ISBN-10 ending in X, a second ISBN-13 twice in a row, a
     * second ISBN-10 ending in X, the first ISBN-13 again, a plain ISBN-10, an ISBN-13 Open Library does not know, and
     * the first X ISBN again. So: one GET, path, bibkeys with "ISBN:" in front of each and joined by commas, input
     * order that is not sorted, duplicates (adjacent and apart) dropped at their later positions, format, jscmd.
     */
    @Test
    public void oneGetWithBibkeysFormatAndJscmdInInputOrderWithoutDuplicates() throws Exception {
        enqueueJson("{}");

        client(null).fetchByIsbns(List.of(GATSBY, "080442957X", HOBBIT, HOBBIT, "043942089X", GATSBY, "0261102214",
                UNKNOWN, "080442957X"));

        assertEquals(server.getRequestCount(), 1, "exactly one request per call");
        RecordedRequest request = takeRequest();
        assertEquals(request.getMethod(), "GET");
        HttpUrl url = request.getUrl();
        assertEquals(url.encodedPath(), "/api/books");
        // "ISBN:" + each ISBN joined by ",", each kept at its first position.
        String expectedBibkeys = "ISBN:" + GATSBY + ",ISBN:080442957X,ISBN:" + HOBBIT + ",ISBN:043942089X,ISBN:0261102214,ISBN:"
                + UNKNOWN;
        assertEquals(url.queryParameterValues("bibkeys"), List.of(expectedBibkeys));
        assertEquals(url.queryParameter("format"), "json");
        assertEquals(url.queryParameter("jscmd"), "data");
    }

    @DataProvider(name = "bBaseUrlSuffixes")
    public Object[][] baseUrlSuffixes() {
        return new Object[][] {
                // what is added after the mock server's host and port, and the path the request must go to
                { "", "/api/books" },
                { "/", "/api/books" },
                { "//", "/api/books" },
                { "///", "/api/books" },
                { "/mirror", "/mirror/api/books" },
                { "/mirror/", "/mirror/api/books" },
                { "/mirror//", "/mirror/api/books" },
                { "/a/b", "/a/b/api/books" },
        };
    }

    @Test(dataProvider = "bBaseUrlSuffixes")
    public void trailingSlashesNeverDoubleUpAndAPathPrefixIsKept(String suffix, String expectedPath) throws Exception {
        enqueueJson("{}");
        String base = "http://" + server.getHostName() + ":" + server.getPort() + suffix;

        new OpenLibraryClient(base, null, new HttpClient(0, 1, 30)).fetchByIsbns(List.of(GATSBY));

        RecordedRequest request = takeRequest();
        assertEquals(request.getUrl().encodedPath(), expectedPath, "base URL suffix '" + suffix + "'");
        assertFalse(request.getTarget().contains("//"), "request target was " + request.getTarget());
    }

    @Test
    public void aFullBatchOfFiftyIsStillOneRequest() throws Exception {
        enqueueJson("{}");
        List<String> isbns = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            isbns.add(String.format("9780000000%03d", i));
        }

        client(null).fetchByIsbns(isbns);

        assertEquals(server.getRequestCount(), 1);
    }

    // ---- the result map ----

    /**
     * The saved response (it lists Gatsby first, then the Hobbit) asked for the Hobbit, an ISBN it leaves out, Gatsby
     * and the Hobbit again. So: input order not response order, an entry (null) for the unknown ISBN, the duplicate
     * once, and both saved records mapped as the spec says (page count from number_of_pages, not pagination).
     */
    @Test
    public void savedResponseGivesEveryIsbnInInputOrderAndMapsBothRecords() throws Exception {
        enqueueJson(fixture("books-api-two-isbns.json"));

        Map<String, BookDetails> result = client(null).fetchByIsbns(List.of(HOBBIT, UNKNOWN, GATSBY, HOBBIT));

        // keys: input order, the repeated Hobbit dropped
        assertEquals(new ArrayList<>(result.keySet()), List.of(HOBBIT, UNKNOWN, GATSBY));
        assertTrue(result.containsKey(UNKNOWN));
        assertNull(result.get(UNKNOWN));
        // values: the spec's Hobbit record, and the Gatsby record read from the saved file (pagination "134" ignored)
        assertFields("saved Hobbit record", "", result.get(HOBBIT), "J.R.R. Tolkien", "HarperCollins", "2009", 310,
                HOBBIT_SUBJECTS);
        assertFields("saved Gatsby record", "", result.get(GATSBY), "F. Scott Fitzgerald", "Independently Published",
                "2021", 208,
                List.of("Modern fiction", "Traffic accidents", "First loves", "Classics", "Literature", "Fiction"));
        assertEquals(result.get(HOBBIT).getTitle(), "The Hobbit");
        assertEquals(result.get(HOBBIT).getIsbn13(), HOBBIT);
        assertEquals(result.get(GATSBY).getTitle(), "The Great Gatsby");
        assertEquals(result.get(GATSBY).getIsbn13(), GATSBY);
    }

    /**
     * A hand-made response that lists Gatsby (not asked for), the Hobbit (a record with nothing usable) and an ISBN-10
     * ending in X, asked for as: an unknown ISBN, the X ISBN, the Hobbit. So: null for the unknown one, the X ISBN
     * found under its own key, a record with no usable field still counts as found, a record that was not asked for is
     * left out, and the order follows the input, not the response.
     */
    @Test
    public void onlySomeRecordsInTheResponse() throws Exception {
        String xIsbn = "080442957X";
        enqueueJson("{\"ISBN:" + GATSBY + "\": {\"authors\": [{\"name\": \"Not Asked\"}]},"
                + "\"ISBN:" + HOBBIT + "\": {\"title\": \"x\"},"
                + "\"ISBN:" + xIsbn + "\": {\"authors\": [{\"name\": \"Some Author\"}]}}");

        Map<String, BookDetails> result = client(null).fetchByIsbns(List.of(UNKNOWN, xIsbn, HOBBIT));

        assertEquals(new ArrayList<>(result.keySet()), List.of(UNKNOWN, xIsbn, HOBBIT));
        assertTrue(result.containsKey(UNKNOWN));
        assertNull(result.get(UNKNOWN));
        assertNotNull(result.get(xIsbn));
        assertEquals(result.get(xIsbn).getAuthor(), "Some Author");
        assertNotNull(result.get(HOBBIT), "a JSON object with no usable field is still a found record");
    }

    /**
     * "{}" (what Open Library answers when it knows none of them) for Gatsby, the Hobbit, the Hobbit again and Gatsby
     * again. So: every ISBN still gets an entry, all null, duplicates (adjacent and apart) appear once, one request.
     */
    @Test
    public void emptyObjectMeansNoneFound() throws Exception {
        enqueueJson("{}");

        Map<String, BookDetails> result = client(null).fetchByIsbns(List.of(GATSBY, HOBBIT, HOBBIT, GATSBY));

        assertEquals(new ArrayList<>(result.keySet()), List.of(GATSBY, HOBBIT));
        assertEquals(result.size(), 2);
        assertTrue(result.containsKey(GATSBY));
        assertTrue(result.containsKey(HOBBIT));
        assertNull(result.get(GATSBY));
        assertNull(result.get(HOBBIT));
        assertEquals(server.getRequestCount(), 1);
    }

    @Test
    public void emptyInputGivesEmptyMapAndSendsNoRequest() throws Exception {
        OpenLibraryClient client = client(null);

        // an empty list of each kind
        assertTrue(client.fetchByIsbns(Collections.emptyList()).isEmpty());
        assertTrue(client.fetchByIsbns(new ArrayList<>()).isEmpty());
        assertTrue(client.fetchByIsbns(List.of()).isEmpty());

        assertEquals(server.getRequestCount(), 0);
    }

    @Test
    public void resultMapIsUnmodifiable() throws Exception {
        enqueueJson(fixture("books-api-two-isbns.json"));

        Map<String, BookDetails> result = client(null).fetchByIsbns(List.of(GATSBY, UNKNOWN));

        assertThrows(UnsupportedOperationException.class, () -> result.put("x", null));
        assertThrows(UnsupportedOperationException.class, () -> result.put(HOBBIT, null));
        assertThrows(UnsupportedOperationException.class, () -> result.remove(GATSBY));
        assertThrows(UnsupportedOperationException.class, () -> result.clear());
    }

    @Test
    public void callingTwiceOnOneClientGivesEqualResultsAndSendsTwoRequests() throws Exception {
        String response = "{\"ISBN:" + HOBBIT + "\":{\"authors\":[{\"name\":\"J.R.R. Tolkien\"}],"
                + "\"publishers\":[{\"name\":\"HarperCollins\"}],\"publish_date\":\"2009\",\"number_of_pages\":310}}";
        enqueueJson(response);
        enqueueJson(response);
        OpenLibraryClient client = client(null);

        Map<String, BookDetails> first = client.fetchByIsbns(List.of(HOBBIT, GATSBY));
        Map<String, BookDetails> second = client.fetchByIsbns(List.of(HOBBIT, GATSBY));

        assertEquals(second, first);
        assertNull(second.get(GATSBY));
        assertEquals(server.getRequestCount(), 2);
    }

    // ---- field mapping ----

    /**
     * Authors and publishers each list, in order, entries that cannot give a name (no name at all, a blank name, a null
     * name, an empty name, only no-break space, only an ideographic and an em space, only a tab, CR and LF), then the
     * first real name with spaces round it (for the author also a tab before it and CR LF after it), then one more
     * name. So: the first entry that has a non-blank name wins, it is trimmed, and every kind of unusable entry is
     * skipped (no-break and Unicode spaces, tabs and line breaks count as blank).
     */
    @Test
    public void firstNamedAuthorAndPublisherAreTrimmedAndUnnamedEntriesSkipped() throws Exception {
        // the entries to skip: no name, blank, null, empty, a no-break space, ideographic and em spaces, tab CR LF
        assertMapped("{\"authors\":[{\"url\":\"http://x\"},{\"name\":\"   \"},{\"name\":null},{\"name\":\"\"},"
                + "{\"name\":\" \"},{\"name\":\"　 \"},{\"name\":\"\\t\\r\\n\"},"
                + "{\"name\":\" \\tJane Doe\\r\\n \"},{\"name\":\"Other\"}],"
                + "\"publishers\":[{},{\"name\":\"\"},{\"name\":\" \"},{\"name\":\" Acme Press  \"},{\"name\":\"Second\"}]}",
                "Jane Doe", "Acme Press", "", null, List.of());
    }

    @DataProvider(name = "bRecordsWithoutUsableFields")
    public Object[][] recordsWithoutUsableFields() {
        return new Object[][] {
                // record, expected author, expected publisher; the year is "", the page count null, the subjects empty
                // (the empty record is still a found record)
                { "{}", "", "" },
                // nothing of the five fields is there at all
                { "{\"title\": \"x\"}", "", "" },
                // a record with only a title and a pagination: pagination is not a page count, nothing is guessed
                { "{\"title\": \"The three voices of poetry\", \"pagination\": \"108 p.\"}", "", "" },
                { "{\"authors\":[],\"publishers\":[],\"subjects\":[]}", "", "" },
                // every list has entries but none can give a name or subject
                { "{\"authors\":[{\"url\":\"x\"},{\"name\":\"\"},{\"name\":\"  \"},{\"name\":null},{\"name\":\" \"},"
                        + "{\"name\":\"　 \"}],"
                        + "\"publishers\":[{},{\"name\":\"\"},{\"name\":\"   \"},{\"name\":\"  \"}],"
                        + "\"subjects\":[{\"url\":\"x\"},{\"name\":\"\"},{\"name\":\"  \"},{\"name\":null},"
                        + "{\"name\":\" \"}]}", "", "" },
                // only one of author and publisher is there: the other stays empty
                { "{\"publishers\":[{\"name\":\"P\"}]}", "", "P" },
                { "{\"authors\":[{\"name\":\"A\"}]}", "A", "" },
        };
    }

    @Test(dataProvider = "bRecordsWithoutUsableFields")
    public void missingOrUnusableFieldsGiveEmptyValuesNotGuesses(String recordJson, String author, String publisher)
            throws Exception {
        assertMapped(recordJson, author, publisher, "", null, List.of());
    }

    @DataProvider(name = "bPublishDates")
    public Object[][] publishDates() {
        return new Object[][] {
                // publish_date text, expected year. A year is the first four digits from 1000 to 2099 with no digit
                // directly before or after them. Other wordings such as "September 30, 2004", "May 3rd 1801",
                // "May 1937.", "Spring 2009" and "1850x" are the same cases as these.
                { "2009", "2009" },
                { "Aug 30, 2012", "2012" },
                { "May 2001", "2001" },
                { "1968-01-01", "1968" },
                { "1967-08", "1967" },
                { "2004-09", "2004" },
                { "c1985", "1985" },
                { "[1999?]", "1999" },
                { "1999?", "1999" },
                { "1st ed. 1937", "1937" },
                { "1950, c1937", "1950" },
                { "1 January 2009", "2009" },
                { "Spring 1994 reprint", "1994" },
                { "x1968y", "1968" },
                { "1999a", "1999" },
                { "a1999", "1999" },
                { "©2009", "2009" },
                { "2009年" + "8月", "2009" },
                { "1999–2000", "1999" },
                { "1999-2005", "1999" },
                { "1999, 2001", "1999" },
                { "Published 1850 and 1990", "1850" },
                { "ISBN 9780261102217, 1999", "1999" },
                // the lowest and highest year
                { "1000", "1000" },
                { "2099", "2099" },
                { "1000-01-01", "1000" },
                { "2099-12-31", "2099" },
                // a longer digit run or a year out of range is skipped, the next year counts
                { "12345 1990", "1990" },
                { "2012345 1985", "1985" },
                { "11999 1985", "1985" },
                { "x11999 2001", "2001" },
                { "12 1999", "1999" },
                { "2100 1999", "1999" },
                { "2100, reissued 2005", "2005" },
                { "3000 1985", "1985" },
                // no year
                { "n.d.", "" },
                { "", "" },
                { "  ", "" },
                { "12345", "" },
                { "0999", "" },
                { "999", "" },
                { "2100", "" },
                { "11999", "" },
                { "19991", "" },
                { "20099", "" },
                { "12001", "" },
                { "Printed 21985", "" },
                { "19.99", "" },
        };
    }

    @Test(dataProvider = "bPublishDates")
    public void yearIsTheFirstStandaloneFourDigitYearFrom1000To2099(String publishDate, String expectedYear)
            throws Exception {
        assertEquals(OpenLibraryClient.extractYear(publishDate), expectedYear, "extractYear of '" + publishDate + "'");
        String record = "{\"publish_date\": " + ParsingUtilities.mapper.writeValueAsString(publishDate) + "}";
        assertMapped(record, "", "", expectedYear, null, List.of());
    }

    @DataProvider(name = "bPublishDateJsonValues")
    public Object[][] publishDateJsonValues() {
        return new Object[][] {
                // the raw JSON value of publish_date, the expected year
                { "1999", "1999" }, // a number is read like its text
                { "1985", "1985" },
                { "[\"2009\"]", "" }, // an array is not text: no year
                { "{\"year\":2009}", "" }, // neither is an object
        };
    }

    /** The record also has an author and a page count, which must still be read when publish_date is not text. */
    @Test(dataProvider = "bPublishDateJsonValues")
    public void publishDateThatIsNotTextIsReadAsNumberOrGivesNoYearAndKeepsTheRest(String rawDate, String expectedYear)
            throws Exception {
        assertMapped("{\"publish_date\": " + rawDate + ", \"authors\": [{\"name\": \"J.R.R. Tolkien\"}],"
                + " \"number_of_pages\": 310}", "J.R.R. Tolkien", "", expectedYear, 310, List.of());
    }

    @DataProvider(name = "bPageCountRecords")
    public Object[][] pageCountRecords() {
        return new Object[][] {
                // record, expected page count: number_of_pages if it is a positive whole number that fits an int, else
                // null; pagination is never used
                { "{\"number_of_pages\":310}", 310 },
                { "{\"number_of_pages\":1}", 1 },
                { "{\"number_of_pages\":2147483647}", 2147483647 },
                { "{\"number_of_pages\":208.0}", 208 },
                // the limits of a whole number written as a decimal: the largest int is kept, 0.0 is not positive
                { "{\"number_of_pages\":2147483647.0}", 2147483647 },
                { "{\"number_of_pages\":0.0}", null },
                { "{\"number_of_pages\":0}", null },
                { "{\"number_of_pages\":-1}", null },
                { "{\"number_of_pages\":-5}", null },
                { "{\"number_of_pages\":-0}", null },
                { "{\"number_of_pages\":12.5}", null },
                { "{\"number_of_pages\":1.5}", null },
                { "{\"number_of_pages\":2147483648}", null },
                { "{\"number_of_pages\":99999999999}", null },
                { "{\"number_of_pages\":9223372036854775808}", null },
                { "{\"number_of_pages\":99999999999999999999999999999999999999}", null },
                { "{\"number_of_pages\":1e30}", null },
                { "{\"number_of_pages\":\"310\"}", null },
                { "{\"number_of_pages\":null}", null },
                { "{\"number_of_pages\":true}", null },
                { "{\"number_of_pages\":[]}", null },
                { "{\"number_of_pages\":[208]}", null },
                { "{\"number_of_pages\":{}}", null },
                { "{\"pagination\":\"134\"}", null },
                { "{\"number_of_pages\":208,\"pagination\":\"134\"}", 208 },
                { "{\"number_of_pages\":310,\"pagination\":\"999\"}", 310 },
                { "{\"number_of_pages\":1,\"pagination\":\"999\"}", 1 },
                { "{\"number_of_pages\":0,\"pagination\":\"999\"}", null },
                { "{\"number_of_pages\":-5,\"pagination\":\"999\"}", null },
                { "{\"number_of_pages\":12.5,\"pagination\":\"999\"}", null },
                { "{\"number_of_pages\":null,\"pagination\":\"999\"}", null },
        };
    }

    @Test(dataProvider = "bPageCountRecords")
    public void pageCountIsNumberOfPagesOnlyWhenAPositiveWholeNumber(String recordJson, Integer expected)
            throws Exception {
        assertEquals(detailsViaClient(recordJson).getPageCount(), expected, "via fetchByIsbns, record " + recordJson);
        assertEquals(detailsDirect(recordJson).getPageCount(), expected, "via parseBookDetails, record " + recordJson);
    }

    /**
     * Subjects list, in order: a named subject with spaces round it and a url, an entry with no name, a blank name, an
     * empty name, a null name, a no-break-space name, a name of only a tab and a line break, a plain string, a number,
     * then three more names of which two repeat, the first with a line break before it and a tab after it. So:
     * non-blank names only, trimmed, in the response's order (not sorted), repeats kept, entries that are plain strings
     * count as names and numbers do not.
     */
    @Test
    public void subjectsAreTheNonBlankNamesTrimmedInOrder() throws Exception {
        // "Plain" kept and 42 dropped; repeats kept in order; missing, blank, no-break-space and tab-LF names skipped
        assertMapped("{\"subjects\":[{\"name\":\" Zebra \",\"url\":\"u\"},{\"url\":\"no name\"},{\"name\":\"  \"},"
                + "{\"name\":\"\"},{\"name\":null},{\"name\":\" \"},{\"name\":\"\\t\\n\"},\"Plain\",42,"
                + "{\"name\":\"\\nApple\\t\"},{\"name\":\"Zebra\"},{\"name\":\"Apple\"}]}", "", "", "", null,
                List.of("Zebra", "Plain", "Apple", "Zebra", "Apple"));
    }

    @DataProvider(name = "bTitles")
    public Object[][] titles() {
        return new Object[][] {
                // record, expected title: the title text with spaces at both ends removed, else ""
                { "{\"title\":\"The Hobbit\"}", "The Hobbit" },
                { "{\"title\":\" \\tThe Hobbit\\u00a0\\n\"}", "The Hobbit" },
                // spaces inside are Open Library's own (the 1937 Hobbit record) and are kept
                { "{\"title\":\"The  hobbit, or, There and back again\"}", "The  hobbit, or, There and back again" },
                // the subtitle is not added
                { "{\"title\":\"The Hobbit\",\"subtitle\":\"or There and Back Again\"}", "The Hobbit" },
                { "{\"subtitle\":\"or There and Back Again\"}", "" },
                { "{}", "" },
                { "{\"title\":\"\"}", "" },
                { "{\"title\":\"  \"}", "" },
                { "{\"title\":null}", "" },
                { "{\"title\":[\"The Hobbit\"]}", "" },
                { "{\"title\":{\"name\":\"The Hobbit\"}}", "" },
        };
    }

    @Test(dataProvider = "bTitles")
    public void titleIsTheTrimmedTitleText(String recordJson, String expected) throws Exception {
        assertEquals(detailsViaClient(recordJson).getTitle(), expected, "via fetchByIsbns, record " + recordJson);
        assertEquals(detailsDirect(recordJson).getTitle(), expected, "via parseBookDetails, record " + recordJson);
    }

    @DataProvider(name = "bIdentifiers")
    public Object[][] identifiers() {
        return new Object[][] {
                // the record's "identifiers" value, expected ISBN-13
                { "{\"isbn_10\":[\"0261102214\"],\"isbn_13\":[\"9780261102217\"],\"openlibrary\":[\"OL37509862M\"]}",
                        "9780261102217" },
                // the first valid ISBN-13 wins
                { "{\"isbn_13\":[\"9780261102217\",\"9780306406157\"]}", "9780261102217" },
                // an ISBN-13 wins over an ISBN-10 listed before it
                { "{\"isbn_10\":[\"0306406152\"],\"isbn_13\":[\"9780261102217\"]}", "9780261102217" },
                // only an ISBN-10: converted to its ISBN-13
                { "{\"isbn_10\":[\"0306406152\"]}", "9780306406157" },
                { "{\"isbn_10\":[\"080442957X\"]}", "9780804429573" },
                // cleaned like a cell: hyphens and spaces removed
                { "{\"isbn_13\":[\" 978-0-306-40615-7 \"]}", "9780306406157" },
                // an entry with a wrong check digit, blank, null or not text is skipped
                { "{\"isbn_13\":[\"9780306406158\",\"9780261102217\"]}", "9780261102217" },
                { "{\"isbn_13\":[\"9780306406158\"],\"isbn_10\":[\"0306406152\"]}", "9780306406157" },
                { "{\"isbn_13\":[\"\",\"  \",null,9780261102217],\"isbn_10\":[\"0306406152\"]}", "9780306406157" },
                // no usable ISBN: the 1937 Hobbit edition has none
                { "{\"lccn\":[\"37038859\"],\"openlibrary\":[\"OL6363476M\"]}", "" },
                { "{\"isbn_13\":[\"9780306406158\"],\"isbn_10\":[\"0306406153\"]}", "" },
                { "{\"isbn_13\":[]}", "" },
                { "{\"isbn_13\":\"9780261102217\"}", "" }, // Open Library always sends a list
                { "{}", "" },
                { "[\"9780261102217\"]", "" },
                { "\"9780261102217\"", "" },
                { "null", "" },
        };
    }

    @Test(dataProvider = "bIdentifiers")
    public void isbn13IsTheFirstValidIsbn13ElseTheFirstValidIsbn10Converted(String identifiers, String expected)
            throws Exception {
        String recordJson = "{\"identifiers\":" + identifiers + "}";
        assertEquals(detailsViaClient(recordJson).getIsbn13(), expected, "via fetchByIsbns, record " + recordJson);
        assertEquals(detailsDirect(recordJson).getIsbn13(), expected, "via parseBookDetails, record " + recordJson);
    }

    @Test
    public void recordWithoutIdentifiersHasNoIsbn13() throws Exception {
        assertEquals(detailsDirect("{\"title\":\"The Hobbit\"}").getIsbn13(), "");
    }

    /**
     * Every field has the wrong JSON type (authors a string, publishers an object, publish_date an array, subjects a
     * string).
     */
    @Test
    public void fieldsOfTheWrongJsonTypeAreIgnored() throws Exception {
        assertMapped("{\"authors\": \"J.R.R. Tolkien\", \"publishers\": {\"name\": \"x\"}, \"publish_date\": [\"2009\"],"
                + " \"subjects\": \"Fantasy\"}", "", "", "", null, List.of());
    }

    // ---- text encodings of the response ----

    @DataProvider(name = "bUtf8ContentTypes")
    public Object[][] utf8ContentTypes() {
        return new Object[][] {
                { "application/json; charset=utf-8" },
                { "application/json" }, // no charset: UTF-8
                { "application/json; charset=bogus-9" }, // a charset Java does not know: UTF-8
        };
    }

    /**
     * Names and subjects in Spanish (accents), Cyrillic, French, Japanese and Chinese, with emoji, one name with spaces
     * round it, in a UTF-8 body sent with each kind of Content-Type.
     */
    @Test(dataProvider = "bUtf8ContentTypes")
    public void nonEnglishAndEmojiTextComesThroughUnchangedAndTrimmed(String contentType) throws Exception {
        server.enqueue(new MockResponse.Builder()
                .setHeader("Content-Type", contentType)
                .body("{\"ISBN:" + HOBBIT + "\": {\"authors\": [{\"name\": \" Gabriel García Márquez \"},"
                        + "{\"name\": \"Чехов\"}],"
                        + "\"publishers\": [{\"name\": \"Éditions Gallimard\"}],"
                        + "\"subjects\": [{\"name\": \"文学\"}, {\"name\": \"📚 Books\"},"
                        + "{\"name\": \" Ficción \"}, {\"name\": \"📚 café\"}]}}")
                .build());

        BookDetails details = client(null).fetchByIsbns(List.of(HOBBIT)).get(HOBBIT);

        assertEquals(details.getAuthor(), "Gabriel García Márquez", "with Content-Type " + contentType);
        assertEquals(details.getPublisher(), "Éditions Gallimard", "with Content-Type " + contentType);
        assertEquals(details.getSubjects(),
                List.of("文学", "📚 Books", "Ficción", "📚 café"),
                "with Content-Type " + contentType);
    }

    /** A body that declares ISO-8859-1 and has the accented name in Latin-1 bytes. */
    @Test
    public void latin1DeclaredBodyKeepsAccents() throws Exception {
        String json = "{\"ISBN:" + HOBBIT + "\": {\"authors\": [{\"name\": \"José Saramago\"}]}}";
        server.enqueue(new MockResponse.Builder()
                .setHeader("Content-Type", "application/json; charset=ISO-8859-1")
                .body(new Buffer().write(json.getBytes(StandardCharsets.ISO_8859_1)))
                .build());

        BookDetails details = client(null).fetchByIsbns(List.of(HOBBIT)).get(HOBBIT);

        assertEquals(details.getAuthor(), "José Saramago");
    }

    /** A body that starts with a UTF-8 byte order mark: still a JSON object keyed by bibkey. */
    @Test
    public void responseWithUtf8ByteOrderMarkIsParsed() throws Exception {
        server.enqueue(new MockResponse.Builder()
                .setHeader("Content-Type", "application/json; charset=utf-8")
                .body("﻿{\"ISBN:" + HOBBIT + "\": {\"authors\": [{\"name\": \"J.R.R. Tolkien\"}],"
                        + " \"number_of_pages\": 310}}")
                .build());

        Map<String, BookDetails> result = client(null).fetchByIsbns(List.of(HOBBIT));

        assertEquals(result.get(HOBBIT).getAuthor(), "J.R.R. Tolkien");
    }

    // ---- very large records ----

    /**
     * An author (with spaces round it), a publisher and a subject of a million characters each, and a publish_date that
     * is a million characters then a year.
     */
    @Test
    public void veryLongTextsAreKeptWholeAndAYearAtTheEndOfAVeryLongDateIsFound() throws Exception {
        String longText = "x".repeat(1_000_000);

        BookDetails details = detailsViaClient("{\"authors\":[{\"name\":\"  " + longText + "  \"}],"
                + "\"publishers\":[{\"name\":\"" + longText + "\"}],\"subjects\":[{\"name\":\"" + longText + "\"}],"
                + "\"publish_date\":\"" + longText + " 2009\"}");

        assertEquals(details.getAuthor(), longText);
        assertEquals(details.getPublisher(), longText);
        assertEquals(details.getSubjects(), List.of(longText));
        assertEquals(details.getYearPublished(), "2009");
    }

    /** A hundred thousand blank authors before the first named one, and a publish_date of a hundred thousand ones. */
    @Test
    public void aHugeListOfBlankAuthorsAndAVeryLongDigitRunAreHandled() throws Exception {
        StringBuilder authors = new StringBuilder("[");
        for (int i = 0; i < 100_000; i++) {
            authors.append("{\"name\":\"  \"},");
        }
        authors.append("{\"name\":\" Real Author \"}]");

        BookDetails details = detailsViaClient(
                "{\"authors\":" + authors + ",\"publish_date\":\"" + "1".repeat(100_000) + "\"}");

        assertEquals(details.getAuthor(), "Real Author");
        assertEquals(details.getYearPublished(), "");
    }

    // ---- the User-Agent contact as the request carries it ----

    /** A contact with a character that is not printable ASCII is not sent at all; a plain one is trimmed. */
    @Test
    public void nonAsciiContactIsNotSentAndAPlainOneIsTrimmed() throws Exception {
        enqueueJson("{}");
        client("  Zoë  ").fetchByIsbns(List.of(HOBBIT));
        assertEquals(takeRequest().getHeaders().get("User-Agent"), RefineServlet.getUserAgent());

        enqueueJson("{}");
        client("  me@example.org  ").fetchByIsbns(List.of(HOBBIT));
        assertEquals(takeRequest().getHeaders().get("User-Agent"), RefineServlet.getUserAgent() + " (me@example.org)");
    }

    // ===== input checks =====

    /**
     * Clean ISBNs of every accepted shape. Shape only, no checksum: 1234567890, 0000000001, 9780743273566,
     * 1234567890123 and 9790000000000 have wrong check digits.
     */
    private static final List<String> C_CLEAN_ISBNS = List.of(
            // ISBN-10: ten ASCII digits, including all zeros and all nines
            "0804429570", "1234567890", "0000000000", "0000000001", "9999999999", "0306406152", "0743273565",
            "0743273567",
            // ISBN-10: nine ASCII digits and an uppercase X
            "080442957X", "000000000X", "123456789X", "030640615X", "043942089X",
            // ISBN-13: thirteen ASCII digits, including all zeros
            "9780743273565", "9780743273566", "0000000000000", "1234567890123", "9790000000000", "9780306406157");

    /** {@code count} distinct clean ISBN-13s: 9780000000000, 9780000000001, ... */
    private static List<String> cDistinctIsbns(int count) {
        List<String> isbns = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            isbns.add(String.format("978%010d", i));
        }
        return isbns;
    }

    /** The expected bibkeys parameter: "ISBN:" + each ISBN, joined by commas, in order. */
    private static String cBibkeys(List<String> isbns) {
        List<String> keys = new ArrayList<>();
        for (String isbn : isbns) {
            keys.add("ISBN:" + isbn);
        }
        return String.join(",", keys);
    }

    @DataProvider(name = "cBadLists")
    public Object[][] cBadLists() {
        List<String> fiftyDistinctAndARepeat = cDistinctIsbns(50);
        fiftyDistinctAndARepeat.add(fiftyDistinctAndARepeat.get(0));
        List<String> fiftyOneAlternating = new ArrayList<>();
        for (int i = 0; i < 51; i++) {
            fiftyOneAlternating.add(i % 2 == 0 ? GATSBY : HOBBIT);
        }
        return new Object[][] {
                { "null list", null },
                { "null after a clean ISBN", Arrays.asList(HOBBIT, null) },
                { "null between clean ISBNs", Arrays.asList(GATSBY, null, HOBBIT) },
                // more than 50 entries, counted before duplicates are removed (1, 2 and 50 distinct values)
                { "51 distinct ISBNs", cDistinctIsbns(51) },
                { "51 copies of one ISBN", Collections.nCopies(51, HOBBIT) },
                { "51 entries alternating two ISBNs", fiftyOneAlternating },
                { "50 distinct ISBNs and a repeat of the first", fiftyDistinctAndARepeat },
        };
    }

    @Test(dataProvider = "cBadLists")
    public void rejectsABadListWithoutSendingARequest(String what, List<String> isbns) {
        enqueueJson("{}"); // only used if a request is sent by mistake

        assertThrows(what, IllegalArgumentException.class, () -> client(null).fetchByIsbns(isbns));
        assertEquals(server.getRequestCount(), 0, what);
    }

    /**
     * Entries that are not clean ISBNs (exactly 10 characters, nine ASCII digits then a digit or an uppercase X; or
     * exactly 13 ASCII digits), grouped by what is wrong with them.
     */
    @DataProvider(name = "cUncleanIsbns")
    public Object[][] cUncleanIsbns() {
        return new Object[][] {
                // empty, blank
                { "" },
                { " " },
                // ASCII digits only, wrong length: 8, 9, 11, 12, 14
                { "12345678" },
                { "123456789" },
                { "12345678901" },
                { "978074327356" },
                { "97807432735655" },
                // uppercase X last, wrong length: 9, 11
                { "07432735X" },
                { "0261102214X" },
                // ten characters with an X that is not (only) last: first, middle, next to last, last two
                { "X804429570" },
                { "0804X29570" },
                { "08044295X7" },
                { "08044295XX" },
                // X at the end of thirteen characters
                { "978074327356X" },
                // other letters: lowercase x last, Y last, all letters, a letter inside thirteen characters
                { "080442957x" },
                { "030640615Y" },
                { "abcdefghij" },
                { "97807432735a5" },
                // hyphens: in ten characters, a printed ISBN-10 ending in a digit and in X (13 characters), a printed
                // ISBN-13
                { "0804-42957" },
                { "0-306-40615-2" },
                { "0-8044-2957-X" },
                { "978-0-261-10221-7" },
                // a space before, after and inside an ISBN-10 and an ISBN-13; a tab inside; a newline after
                { " 0261102214" },
                { " 9780743273565" },
                { "0261102214 " },
                { "9780743273565 " },
                { "0261 102214" },
                { "978 0743273565" },
                { "030640615\t2" },
                { "9780743273565\n" },
                // "ISBN:" prefix on an ISBN-10 and an ISBN-13
                { "ISBN:0261102214" },
                { "ISBN:9780743273565" },
                // digits that are not ASCII: ten and thirteen Arabic-Indic, ten and thirteen full-width, three
                // full-width before ten ASCII, one full-width after twelve ASCII
                { "٠١٢٣٤٥٦٧٨٩" },
                { "٩٧٨٠٧٤٣٢٧٣٥٦٥" },
                { "０２６１１０２２１４" },
                { "９７８０７４３２７３５６５" },
                { "９７８0743273565" },
                { "978026110221７" },
                // two ISBNs joined by a comma, which would smuggle a second bibkey into the request
                { GATSBY + "," + HOBBIT },
        };
    }

    @Test(dataProvider = "cUncleanIsbns")
    public void rejectsAnUncleanIsbnAloneOrAfterACleanOneWithoutSendingARequest(String unclean) {
        enqueueJson("{}"); // only used if a request is sent by mistake
        OpenLibraryClient client = client(null);

        assertThrows(IllegalArgumentException.class, () -> client.fetchByIsbns(List.of(unclean)));
        assertThrows(IllegalArgumentException.class, () -> client.fetchByIsbns(List.of(HOBBIT, unclean)));
        assertEquals(server.getRequestCount(), 0);
    }

    @Test
    public void acceptsAFullBatchOfFiftyDistinctCleanIsbnsOfEveryShapeInOneRequest() throws Exception {
        assertEquals(OpenLibraryClient.MAX_BATCH_SIZE, 50);
        // every clean shape, then distinct ISBN-13s up to 50 entries
        List<String> isbns = new ArrayList<>(C_CLEAN_ISBNS);
        isbns.addAll(cDistinctIsbns(50 - C_CLEAN_ISBNS.size()));
        // Open Library knows the ISBNs at even positions (author "A<i>", i + 1 pages) and leaves out the others
        StringBuilder body = new StringBuilder("{");
        for (int i = 0; i < isbns.size(); i += 2) {
            body.append(i > 0 ? "," : "").append("\"ISBN:").append(isbns.get(i))
                    .append("\":{\"authors\":[{\"name\":\"A").append(i).append("\"}],\"number_of_pages\":")
                    .append(i + 1).append("}");
        }
        enqueueJson(body.append("}").toString());

        Map<String, BookDetails> result = client(null).fetchByIsbns(isbns);

        assertEquals(server.getRequestCount(), 1);
        assertEquals(takeRequest().getUrl().queryParameter("bibkeys"), cBibkeys(isbns));
        assertEquals(new ArrayList<>(result.keySet()), isbns);
        for (int i = 0; i < isbns.size(); i++) {
            String isbn = isbns.get(i);
            if (i % 2 == 0) {
                assertEquals(result.get(isbn).getAuthor(), "A" + i, isbn);
                assertEquals(result.get(isbn).getPageCount(), Integer.valueOf(i + 1), isbn);
            } else {
                assertTrue(result.containsKey(isbn), isbn);
                assertNull(result.get(isbn), isbn);
            }
        }
    }

    @Test
    public void acceptsFiftyCopiesOfOneIsbnAsOneKeyInOneRequest() throws Exception {
        enqueueJson("{}");

        Map<String, BookDetails> result = client(null).fetchByIsbns(Collections.nCopies(50, HOBBIT));

        assertEquals(new ArrayList<>(result.keySet()), List.of(HOBBIT));
        assertEquals(server.getRequestCount(), 1);
        assertEquals(takeRequest().getUrl().queryParameter("bibkeys"), cBibkeys(List.of(HOBBIT)));
    }

    @Test
    public void acceptsFiftyEntriesOfTwoIsbnsAsTwoKeys() throws Exception {
        List<String> isbns = new ArrayList<>(Collections.nCopies(25, HOBBIT));
        isbns.addAll(Collections.nCopies(25, GATSBY));
        enqueueJson("{}");

        assertEquals(client(null).fetchByIsbns(isbns).size(), 2);
    }

    @Test
    public void parsesAFullBatchOfIsbn10sEndingInXWithThousandsOfSubjectsEach() throws Exception {
        List<String> isbns = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            isbns.add(String.format("%09dX", i));
        }
        StringBuilder subjects = new StringBuilder("[");
        for (int s = 0; s < 3000; s++) {
            subjects.append(s > 0 ? "," : "").append("{\"name\":\"subject ").append(s).append("\"}");
        }
        subjects.append("]");
        StringBuilder body = new StringBuilder("{");
        for (int i = 0; i < 50; i++) {
            body.append(i > 0 ? "," : "").append("\"ISBN:").append(isbns.get(i)).append("\":{\"subjects\":")
                    .append(subjects).append("}");
        }
        enqueueJson(body.append("}").toString());

        Map<String, BookDetails> result = client(null).fetchByIsbns(isbns);

        assertEquals(result.size(), 50);
        for (String isbn : isbns) {
            assertEquals(result.get(isbn).getSubjects().size(), 3000, isbn);
        }
        assertEquals(result.get(isbns.get(49)).getSubjects().get(2999), "subject 2999");
    }

    @Test
    public void sendsOneBooksApiRequestAndReturnsEveryIsbnInOrderWithOmittedOnesNull() throws Exception {
        String omittedLast = "9780306406157";
        List<String> isbns = List.of(HOBBIT, UNKNOWN, GATSBY, omittedLast);
        enqueueJson(fixture("books-api-two-isbns.json")); // records for Gatsby and the Hobbit only

        Map<String, BookDetails> result = client(null).fetchByIsbns(isbns);

        assertEquals(server.getRequestCount(), 1);
        RecordedRequest request = takeRequest();
        HttpUrl url = request.getUrl();
        assertEquals(request.getMethod(), "GET");
        assertEquals(url.encodedPath(), "/api/books");
        assertEquals(url.queryParameter("bibkeys"),
                "ISBN:" + HOBBIT + ",ISBN:" + UNKNOWN + ",ISBN:" + GATSBY + ",ISBN:" + omittedLast);
        assertEquals(url.queryParameter("format"), "json");
        assertEquals(url.queryParameter("jscmd"), "data");

        assertEquals(new ArrayList<>(result.keySet()), isbns);
        assertEquals(result.get(HOBBIT),
                new BookDetails("J.R.R. Tolkien", "HarperCollins", "2009", 310, HOBBIT_SUBJECTS, "The Hobbit", HOBBIT));
        assertTrue(result.containsKey(UNKNOWN));
        assertNull(result.get(UNKNOWN));
        BookDetails gatsby = result.get(GATSBY);
        assertEquals(gatsby.getAuthor(), "F. Scott Fitzgerald");
        assertEquals(gatsby.getPublisher(), "Independently Published");
        assertEquals(gatsby.getYearPublished(), "2021");
        assertTrue(result.containsKey(omittedLast));
        assertNull(result.get(omittedLast));
    }

    @Test
    public void mapsEachRecordOfABatchWithoutGuessing() throws Exception {
        String nullOrEmptyFields = "{\"authors\":null,\"publishers\":[],\"publish_date\":null,"
                + "\"number_of_pages\":null,\"subjects\":null}";
        String noFields = "{}";
        String emptyStrings = "{\"publish_date\":\"\",\"number_of_pages\":\"\"}";
        // each record and its page count: number_of_pages if it is a positive whole number, else null
        Object[][] records = {
                { nullOrEmptyFields, null },
                { noFields, null },
                { emptyStrings, null },
                { "{\"title\":\"x\"}", null },
                { "{\"pagination\":\"134\"}", null },
                { "{\"number_of_pages\":1}", 1 },
                { "{\"number_of_pages\":310}", 310 },
                { "{\"number_of_pages\":208,\"pagination\":\"134\"}", 208 },
                { "{\"number_of_pages\":0}", null },
                { "{\"number_of_pages\":-3}", null },
                { "{\"number_of_pages\":-5}", null },
                { "{\"number_of_pages\":12.5}", null },
                { "{\"number_of_pages\":208.5}", null },
                { "{\"number_of_pages\":3.5}", null },
        };
        List<String> isbns = cDistinctIsbns(records.length);
        StringBuilder body = new StringBuilder("{");
        for (int i = 0; i < records.length; i++) {
            body.append(i > 0 ? "," : "").append("\"ISBN:").append(isbns.get(i)).append("\":").append(records[i][0]);
        }
        enqueueJson(body.append("}").toString());

        Map<String, BookDetails> result = client(null).fetchByIsbns(isbns);

        Map<String, BookDetails> byRecord = new HashMap<>();
        for (int i = 0; i < records.length; i++) {
            String record = (String) records[i][0];
            BookDetails details = result.get(isbns.get(i));
            assertNotNull(details, record);
            assertEquals(details.getPageCount(), records[i][1], record);
            byRecord.put(record, details);
        }
        for (String record : List.of(nullOrEmptyFields, noFields)) {
            BookDetails details = byRecord.get(record);
            assertEquals(details.getAuthor(), "", record);
            assertEquals(details.getPublisher(), "", record);
            assertEquals(details.getYearPublished(), "", record);
            assertEquals(details.getSubjects(), List.of(), record);
        }
        assertEquals(byRecord.get(emptyStrings).getYearPublished(), "");
    }

    @Test
    public void extractYearOfNullIsEmpty() {
        assertEquals(OpenLibraryClient.extractYear(null), "");
    }

    // ===== User-Agent, contact, configuration =====

    private static final String D_CONTACT = "me@example.org";

    /**
     * Fetches once with a fast client for the contact and returns the User-Agent the server saw. Every request must
     * carry exactly one User-Agent, with no line break in it, and no header the contact tried to add.
     */
    private String dUserAgentSentFor(String contact) throws Exception {
        enqueueJson("{}");
        client(contact).fetchByIsbns(List.of(HOBBIT));
        RecordedRequest request = takeRequest();
        assertEquals(request.getHeaders().values("User-Agent").size(), 1, "exactly one User-Agent header");
        assertNull(request.getHeaders().get("X-Injected"), "the contact must not add a request header");
        String userAgent = request.getHeaders().get("User-Agent");
        assertFalse(userAgent.contains("\r") || userAgent.contains("\n"), userAgent);
        return userAgent;
    }

    /** Answers every request with "{}" and records when each one arrives at the server (System.nanoTime()). */
    private List<Long> dRecordArrivals() {
        List<Long> arrivals = Collections.synchronizedList(new ArrayList<>());
        server.setDispatcher(new Dispatcher() {

            @Override
            public MockResponse dispatch(RecordedRequest request) {
                arrivals.add(System.nanoTime());
                return new MockResponse.Builder().setHeader("Content-Type", "application/json").body("{}").build();
            }
        });
        return arrivals;
    }

    /** Sends the given number of fetches with the client and returns the gaps between their arrivals, in ms. */
    private List<Long> dGapsBetweenRequestsMs(OpenLibraryClient client, int requests) throws Exception {
        List<Long> arrivals = dRecordArrivals();
        for (int i = 0; i < requests; i++) {
            client.fetchByIsbns(List.of(i % 2 == 0 ? GATSBY : HOBBIT));
        }
        assertEquals(arrivals.size(), requests);
        List<Long> gaps = new ArrayList<>();
        for (int i = 1; i < arrivals.size(); i++) {
            gaps.add(TimeUnit.NANOSECONDS.toMillis(arrivals.get(i) - arrivals.get(i - 1)));
        }
        return gaps;
    }

    @DataProvider(name = "dContacts")
    public Object[][] dContacts() {
        String exactly200 = "a".repeat(190) + "@b.org1xyz"; // 190 + 10 characters
        assertEquals(exactly200.length(), 200);
        return new Object[][] {
                // contact as given, what goes between the parentheses: only the ends are trimmed
                { "me@example.org", "me@example.org" },
                // spaces, no-break spaces, a tab and a final newline at the ends (pasted from a mail client);
                // name and address with inner spaces and angle brackets
                { "  \u00A0Ann Example <me@example.org>\u00A0 \t\n", "Ann Example <me@example.org>" },
                // printable punctuation ' + @ . kept
                { "o'neil+tag@example.org", "o'neil+tag@example.org" },
                // "~", the last printable ASCII character, is kept at the start, inside and at the end
                { "~me~work@example.org~", "~me~work@example.org~" },
                // exactly 200 characters is sent whole; spaces are trimmed before the length check
                { exactly200, exactly200 },
                { " ".repeat(500) + "me@example.org", "me@example.org" },
                { "  " + exactly200 + "  ", exactly200 },
        };
    }

    /** User-Agent = RefineServlet.getUserAgent() + " (" + sanitised contact + ")". */
    @Test(dataProvider = "dContacts")
    public void userAgentCarriesTheSanitisedContact(String contact, String expectedContact) throws Exception {
        assertEquals(dUserAgentSentFor(contact), RefineServlet.getUserAgent() + " (" + expectedContact + ")");
    }

    @DataProvider(name = "dNoUsableContacts")
    public Object[][] dNoUsableContacts() {
        return new Object[][] {
                { null },
                { "" },
                { "   " },
                { " \t " },
                { "\u00A0\u00A0" }, // only no-break spaces
                { " ( \\ )\r\n\t" }, // only ( ) \ CR LF tab, and spaces that are left over until the trim
                { "éàüè日本" }, // only non-ASCII
                // a contact that would have to be changed is not sent at all: a changed address can be someone
                // else's (e.g. josé@ would become jos@)
                { "josé@example.org" },
                { "Zoë Lee <zoe@example.org>" },
                { "me@example.org中" },
                { "\u201Cme@example.org\u201D" }, // curly quotes
                { "me@example.org (work)" }, // parentheses would break the User-Agent comment
                { "me\\@example.org" },
                { "me@example.org\r\nX-Injected: yes" }, // a line break inside: never a second header
                { "me@exa\tmple.org" }, // a tab inside
                { "\u0001me@example.org" }, // a control character at the start is not a space
                { "me@example.org\u007F" }, // DEL
                { "a".repeat(201) }, // too long: cutting it would change the address
                { "a".repeat(1_000_000) },
        };
    }

    /** A null or blank contact, or one with nothing left after sanitising, gives exactly the default. */
    @Test(dataProvider = "dNoUsableContacts")
    public void noUsableContactGivesThePlainUserAgent(String contact) throws Exception {
        assertEquals(dUserAgentSentFor(contact), RefineServlet.getUserAgent());
    }

    /** Every request carries the User-Agent: a retry after 429, and the next call. */
    @Test
    public void everyRequestCarriesTheUserAgentIncludingARetry() throws Exception {
        enqueueStatus(429, "status 429");
        enqueueJson("{}");
        enqueueJson("{}");
        OpenLibraryClient client = client(D_CONTACT);

        client.fetchByIsbns(List.of(GATSBY));
        assertEquals(server.getRequestCount(), 2, "the 429 and its retry");
        client.fetchByIsbns(List.of(HOBBIT));
        assertEquals(server.getRequestCount(), 3);

        String expected = RefineServlet.getUserAgent() + " (me@example.org)";
        for (int i = 1; i <= 3; i++) {
            assertEquals(takeRequest().getHeaders().get("User-Agent"), expected, "request " + i);
        }
    }

    @Test
    public void tooLongContactIsNotSent() {
        String longest = "a".repeat(OpenLibraryClient.MAX_CONTACT_LENGTH);
        assertEquals(OpenLibraryClient.sanitizeContact(longest), longest);
        assertNull(OpenLibraryClient.sanitizeContact(longest + "a"));
        assertNull(OpenLibraryClient.sanitizeContact("\r\n\t"));
        assertNull(OpenLibraryClient.sanitizeContact(null));
    }

    @Test
    public void delayDependsOnWhetherAContactIsSet() {
        assertEquals(OpenLibraryClient.delayForContact("librarian@example.org"), OpenLibraryClient.DELAY_WITH_CONTACT_MS);
        // a contact that is not sent gives no faster rate
        assertEquals(OpenLibraryClient.delayForContact("josé@example.org"), OpenLibraryClient.DELAY_WITHOUT_CONTACT_MS);
        assertEquals(OpenLibraryClient.delayForContact(null), OpenLibraryClient.DELAY_WITHOUT_CONTACT_MS);
        assertEquals(OpenLibraryClient.delayForContact("  "), OpenLibraryClient.DELAY_WITHOUT_CONTACT_MS);
        assertEquals(OpenLibraryClient.delayForContact("\r\n"), OpenLibraryClient.DELAY_WITHOUT_CONTACT_MS);
        assertEquals(OpenLibraryClient.DELAY_WITH_CONTACT_MS, 350);
        assertEquals(OpenLibraryClient.DELAY_WITHOUT_CONTACT_MS, 1000);
    }

    /** A production client with a contact spaces requests about 350 ms apart (measured at the server). */
    @Test
    public void productionClientWithContactSpacesRequestsAbout350Ms() throws Exception {
        List<Long> gaps = dGapsBetweenRequestsMs(new OpenLibraryClient(server.url("/").toString(), D_CONTACT), 3);

        assertTrue(gaps.get(0) >= 340, "first two requests only " + gaps.get(0) + " ms apart with a contact");
        for (long gap : gaps) {
            assertTrue(gap >= 300, "requests only " + gap + " ms apart with a contact");
            assertTrue(gap < 900, "requests " + gap + " ms apart with a contact; expected about 350 ms");
        }
    }

    /** A production client without a contact spaces requests about 1000 ms apart. */
    @Test
    public void productionClientWithoutContactSpacesRequestsAbout1000Ms() throws Exception {
        List<Long> gaps = dGapsBetweenRequestsMs(new OpenLibraryClient(server.url("/").toString(), null), 3);

        assertTrue(gaps.get(0) >= 950, "first two requests only " + gaps.get(0) + " ms apart without a contact");
        assertTrue(gaps.get(0) < 3000, "first two requests " + gaps.get(0) + " ms apart; expected about 1000 ms");
        for (long gap : gaps) {
            assertTrue(gap >= 900, "requests only " + gap + " ms apart without a contact");
        }
    }

    /**
     * With a contact, a 429 without Retry-After is retried 3 times, about 0.35 s, 0.7 s and 1.4 s after the previous
     * try: HttpClient doubles the client's 350 ms retry interval each time. Without a contact the waits would be 1 s, 2
     * s and 4 s. This test really waits, about 2.5 s.
     */
    @Test
    public void productionClientWithContactWaitsLongerBeforeEachRetryOfA429() throws Exception {
        List<Long> arrivals = Collections.synchronizedList(new ArrayList<>());
        server.setDispatcher(new Dispatcher() {

            @Override
            public MockResponse dispatch(RecordedRequest request) {
                arrivals.add(System.nanoTime());
                return arrivals.size() <= 3
                        ? new MockResponse.Builder().code(429).body("slow down").build()
                        : new MockResponse.Builder().setHeader("Content-Type", "application/json").body("{}").build();
            }
        });

        new OpenLibraryClient(server.url("/").toString(), D_CONTACT).fetchByIsbns(List.of(GATSBY));

        assertEquals(arrivals.size(), 4, "the first try and its 3 retries");
        long[] expectedMs = { 350, 700, 1400 };
        for (int i = 0; i < expectedMs.length; i++) {
            long waitedMs = TimeUnit.NANOSECONDS.toMillis(arrivals.get(i + 1) - arrivals.get(i));
            String message = "retry " + (i + 1) + " sent " + waitedMs + " ms after the previous try; expected about "
                    + expectedMs[i] + " ms";
            assertTrue(waitedMs >= expectedMs[i] - 30, message);
            assertTrue(waitedMs < expectedMs[i] + 500, message);
        }
    }

    @DataProvider(name = "dUnusableContacts")
    public Object[][] dUnusableContacts() {
        return new Object[][] { { "  " }, { " ( ) " } };
    }

    /** A blank contact, or one with nothing left after sanitising, is spaced like no contact. */
    @Test(dataProvider = "dUnusableContacts")
    public void productionClientWithUnusableContactSpacesRequestsAbout1000Ms(String contact) throws Exception {
        long gap = dGapsBetweenRequestsMs(new OpenLibraryClient(server.url("/").toString(), contact), 2).get(0);

        assertTrue(gap >= 900, "requests only " + gap + " ms apart without a usable contact");
    }

    /** The no-argument client's spacing follows the preference as it is when the client is made. */
    @Test(timeOut = 30000)
    public void requestRateFollowsThePreferenceAtTheTimeEachClientIsCreated() throws Exception {
        System.setProperty(OpenLibraryClient.BASE_URL_PROPERTY, server.url("/").toString());
        List<Long> arrivals = dRecordArrivals();
        ProjectManager.singleton.getPreferenceStore().put(OpenLibraryClient.CONTACT_PREFERENCE, D_CONTACT);
        OpenLibraryClient fast = new OpenLibraryClient();
        ProjectManager.singleton.getPreferenceStore().put(OpenLibraryClient.CONTACT_PREFERENCE, "  ");
        OpenLibraryClient slow = new OpenLibraryClient();

        fast.fetchByIsbns(List.of(HOBBIT));
        fast.fetchByIsbns(List.of(HOBBIT));
        slow.fetchByIsbns(List.of(HOBBIT));
        slow.fetchByIsbns(List.of(HOBBIT));

        assertEquals(arrivals.size(), 4);
        long fastGap = TimeUnit.NANOSECONDS.toMillis(arrivals.get(1) - arrivals.get(0));
        long slowGap = TimeUnit.NANOSECONDS.toMillis(arrivals.get(3) - arrivals.get(2));
        assertTrue(fastGap >= 300 && fastGap < 900, "with contact the gap was " + fastGap);
        assertTrue(slowGap >= 950, "without contact the gap was " + slowGap);
    }

    @DataProvider(name = "dBaseUrls")
    public Object[][] dBaseUrls() {
        return new Object[][] {
                // base URL as given, getBaseUrl()
                { "http://localhost:9999/mirror", "http://localhost:9999/mirror" }, // http, port and path kept
                { "https://example.org/", "https://example.org" }, // https, one trailing slash removed
                { "http://example.org/mirror///", "http://example.org/mirror" }, // several removed, path kept
        };
    }

    /** Http and https base URLs are accepted by both constructors; getBaseUrl() has no trailing slash. */
    @Test(dataProvider = "dBaseUrls")
    public void getBaseUrlHasNoTrailingSlash(String given, String expected) {
        assertEquals(new OpenLibraryClient(given, null, new HttpClient(0, 1, 30)).getBaseUrl(), expected);
        assertEquals(new OpenLibraryClient(given, null).getBaseUrl(), expected);
        assertEquals(new OpenLibraryClient(given, D_CONTACT).getBaseUrl(), expected);
    }

    /** Trailing slashes on the base URL never produce "//"; a path prefix is kept. */
    @Test
    public void requestsKeepTheBaseUrlPathWithoutDoubleSlashes() throws Exception {
        enqueueJson("{}");
        enqueueJson("{}");

        new OpenLibraryClient(server.url("/").toString() + "/", null, new HttpClient(0, 1, 30))
                .fetchByIsbns(List.of(HOBBIT));
        new OpenLibraryClient(server.url("/mirror/").toString(), null, new HttpClient(0, 1, 30))
                .fetchByIsbns(List.of(HOBBIT));

        assertEquals(takeRequest().getUrl().encodedPath(), "/api/books");
        assertEquals(takeRequest().getUrl().encodedPath(), "/mirror/api/books");
    }

    @DataProvider(name = "dBadBaseUrls")
    public Object[][] dBadBaseUrls() {
        return new Object[][] {
                { null },
                { "" },
                { "   " },
                { "ftp://example.org" }, // another scheme
                { "file:///tmp" },
                { "example.org" }, // no scheme
                { "localhost:9999" },
                { "openlibrary.org/api" },
                { "//example.org" },
                { "example.org/http://" }, // http:// only later in the text
                { "http://exa mple.test" }, // a space in the host
                { "http://local host:3333" }, // a space in the host, with a port
                { "http://localhost:99999" }, // port out of range
                { "http://localhost:abc" }, // port not a number
        };
    }

    /**
     * Both constructors reject, before any request, a null or blank base URL, one not starting with http(s)://, one
     * with a space in the host and one with an invalid port.
     */
    @Test(dataProvider = "dBadBaseUrls")
    public void badBaseUrlIsRejected(String bad) {
        assertThrows(IllegalArgumentException.class, () -> new OpenLibraryClient(bad, null));
        assertThrows(IllegalArgumentException.class, () -> new OpenLibraryClient(bad, D_CONTACT));
        assertThrows(IllegalArgumentException.class, () -> new OpenLibraryClient(bad, null, new HttpClient(0, 1, 30)));
        assertThrows(IllegalArgumentException.class,
                () -> new OpenLibraryClient(bad, D_CONTACT, new HttpClient(0, 1, 30)));
    }

    /** A null HttpClient is rejected. */
    @Test
    public void nullHttpClientIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new OpenLibraryClient("http://example.org", null, null));
        assertThrows(IllegalArgumentException.class,
                () -> new OpenLibraryClient("http://example.org", D_CONTACT, null));
    }

    @DataProvider(name = "dUnsetUrlProperties")
    public Object[][] dUnsetUrlProperties() {
        return new Object[][] { { null }, { "" }, { " \t " } };
    }

    /** With the property unset or blank, the no-argument client uses https://openlibrary.org. */
    @Test(dataProvider = "dUnsetUrlProperties")
    public void unsetOrBlankUrlPropertyGivesTheDefaultBaseUrl(String property) {
        if (property == null) {
            System.clearProperty(OpenLibraryClient.BASE_URL_PROPERTY);
        } else {
            System.setProperty(OpenLibraryClient.BASE_URL_PROPERTY, property);
        }

        assertEquals(new OpenLibraryClient().getBaseUrl(), "https://openlibrary.org");
        assertEquals(OpenLibraryClient.DEFAULT_BASE_URL, "https://openlibrary.org");
    }

    /** The no-argument client uses the property, without its trailing slash, for its requests. */
    @Test
    public void urlPropertySetsTheBaseUrlForRequests() throws Exception {
        System.setProperty(OpenLibraryClient.BASE_URL_PROPERTY, server.url("/").toString());
        enqueueJson("{}");

        OpenLibraryClient client = new OpenLibraryClient();
        assertEquals(client.getBaseUrl(), "http://" + server.getHostName() + ":" + server.getPort());
        client.fetchByIsbns(List.of(HOBBIT));

        assertEquals(server.getRequestCount(), 1);
        assertEquals(takeRequest().getUrl().encodedPath(), "/api/books");
    }

    @DataProvider(name = "dUnusableUrlProperties")
    public Object[][] dUnusableUrlProperties() {
        return new Object[][] {
                { "localhost:9999" }, // no scheme
                { "ftp://example.org" }, // another scheme
                { "http://exa mple.test" }, // a space in the host
                { "http://localhost:99999" }, // port out of range
                { "http://localhost:abc" }, // port not a number
        };
    }

    /** An unusable property is rejected when the client is created, with a message that names the setting. */
    @Test(dataProvider = "dUnusableUrlProperties")
    public void unusableUrlPropertyIsRejectedNamingTheProperty(String property) {
        System.setProperty(OpenLibraryClient.BASE_URL_PROPERTY, property);

        IllegalArgumentException e = expectThrows(IllegalArgumentException.class, OpenLibraryClient::new);

        assertTrue(e.getMessage().contains(OpenLibraryClient.BASE_URL_PROPERTY),
                "a user fixing refine.ini needs to see which setting is wrong: " + e.getMessage());
    }

    /**
     * The no-argument client reads the contact from the preference when it is created: none stored, a String (also
     * after it changes, for new clients only), a pasted one with spaces and a line break around it, a number, a blank.
     */
    @Test
    public void contactPreferenceIsReadWhenEachClientIsCreated() throws Exception {
        System.setProperty(OpenLibraryClient.BASE_URL_PROPERTY, server.url("/").toString());
        for (int i = 0; i < 5; i++) {
            enqueueJson("{}");
        }
        PreferenceStore preferences = ProjectManager.singleton.getPreferenceStore();
        OpenLibraryClient none = new OpenLibraryClient();
        preferences.put(OpenLibraryClient.CONTACT_PREFERENCE, "first@example.org");
        OpenLibraryClient first = new OpenLibraryClient();
        preferences.put(OpenLibraryClient.CONTACT_PREFERENCE, "  pref@example.org\r\n ");
        OpenLibraryClient pasted = new OpenLibraryClient();
        preferences.put(OpenLibraryClient.CONTACT_PREFERENCE, 42);
        assertNull(OpenLibraryClient.readContactPreference());
        OpenLibraryClient number = new OpenLibraryClient();
        preferences.put(OpenLibraryClient.CONTACT_PREFERENCE, "   ");
        OpenLibraryClient blank = new OpenLibraryClient();

        none.fetchByIsbns(List.of(HOBBIT));
        first.fetchByIsbns(List.of(HOBBIT));
        pasted.fetchByIsbns(List.of(HOBBIT));
        number.fetchByIsbns(List.of(HOBBIT));
        blank.fetchByIsbns(List.of(HOBBIT));

        String ua = RefineServlet.getUserAgent();
        assertEquals(takeRequest().getHeaders().get("User-Agent"), ua, "no preference stored");
        assertEquals(takeRequest().getHeaders().get("User-Agent"), ua + " (first@example.org)", "String preference");
        assertEquals(takeRequest().getHeaders().get("User-Agent"), ua + " (pref@example.org)", "pasted preference");
        assertEquals(takeRequest().getHeaders().get("User-Agent"), ua, "preference that is not a String");
        assertEquals(takeRequest().getHeaders().get("User-Agent"), ua, "blank preference");
    }

    /** With ProjectManager.singleton null the client still constructs and sends no contact. */
    @Test
    public void noProjectManagerMeansNoContact() throws Exception {
        System.setProperty(OpenLibraryClient.BASE_URL_PROPERTY, server.url("/").toString());
        enqueueJson("{}");
        ProjectManager saved = ProjectManager.singleton;
        try {
            ProjectManager.singleton = null;
            new OpenLibraryClient().fetchByIsbns(List.of(GATSBY));
        } finally {
            ProjectManager.singleton = saved;
        }

        assertEquals(takeRequest().getHeaders().get("User-Agent"), RefineServlet.getUserAgent());
    }

    /** The contact preference reads as null, not "", when OpenRefine is not initialised or has no preference store. */
    @Test
    public void contactPreferenceIsNullWithoutProjectManagerOrPreferenceStore() {
        ProjectManager saved = ProjectManager.singleton;
        try {
            ProjectManager.singleton = null;
            assertNull(OpenLibraryClient.readContactPreference(), "with no ProjectManager");

            ProjectManager withoutStore = mock(ProjectManager.class);
            when(withoutStore.getPreferenceStore()).thenReturn(null);
            ProjectManager.singleton = withoutStore;
            assertNull(OpenLibraryClient.readContactPreference(), "with no preference store");
        } finally {
            ProjectManager.singleton = saved;
        }
    }

    @Test
    public void blankProxyPortPropertyDoesNotBreakProductionClient() {
        // A refine.ini that sets -Dhttp.proxyPort= (blank) should mean "no proxy", not a crash
        String portBefore = System.getProperty("http.proxyPort");
        System.setProperty("http.proxyPort", "");
        try {
            new OpenLibraryClient(server.url("/").toString(), null);
            // the production HttpClient is shared, so it may exist already: make one the same way here
            assertNotNull(OpenLibraryClient.newHttpClient(OpenLibraryClient.DELAY_WITHOUT_CONTACT_MS));
        } finally {
            restoreProperty("http.proxyPort", portBefore);
        }
    }

    /** An ISBN-10 ending in an uppercase X is accepted next to an all-digit one. */
    @Test
    public void isbn10WithTrailingUppercaseXAccepted() throws Exception {
        enqueueJson("{}");
        Map<String, BookDetails> result = client(null).fetchByIsbns(List.of("030640615X", "0306406152"));
        assertEquals(result.size(), 2);
    }

    // ===== HTTP errors, bad bodies, retries =====

    // Every test here that expects a failure from the mock server makes the call
    // client(E_CONTACT).fetchByIsbns(E_ISBNS) and checks it with eAssertFailure.

    /** Contact of the clients whose calls fail: no part of it may show up in the exception's message or URL. */
    private static final String E_CONTACT = "secret.person@example.org";
    /** GATSBY twice, so the request, and every exception, has 2 distinct ISBNs. */
    private static final List<String> E_ISBNS = List.of(GATSBY, HOBBIT, GATSBY);

    /**
     * Checks what every failure of {@code client(E_CONTACT).fetchByIsbns(E_ISBNS)} carries: its kind, named in the
     * message; whether it means Open Library is unavailable; the URL of the request sent; the number of distinct ISBNs;
     * and never the contact.
     */
    private void eAssertFailure(OpenLibraryException e, Kind kind) throws InterruptedException {
        assertEquals(e.getKind(), kind);
        assertTrue(e.getMessage().contains(kind.name()), e.getMessage());
        // of the kinds met in this section, only SERVER_ERROR means Open Library itself is unavailable
        assertEquals(e.isServiceUnavailable(), kind == Kind.SERVER_ERROR);
        assertEquals(e.getBatchSize(), 2);
        assertTrue(e.getUrl().startsWith(server.url("/api/books") + "?"), e.getUrl());
        HttpUrl reported = HttpUrl.parse(e.getUrl());
        assertNotNull(reported, "not a URL: " + e.getUrl());
        HttpUrl sent = takeRequest().getUrl();
        assertEquals(reported.port(), sent.port());
        assertEquals(reported.encodedPath(), sent.encodedPath());
        assertEquals(reported.queryParameter("bibkeys"), "ISBN:" + GATSBY + ",ISBN:" + HOBBIT);
        assertEquals(reported.queryParameter("format"), "json");
        assertEquals(reported.queryParameter("jscmd"), "data");
        assertFalse(e.getMessage().contains("secret"), e.getMessage());
        assertFalse(e.getUrl().contains("secret"), e.getUrl());
    }

    /** The HTTP status of a failure that came from one, also named in the message. */
    private static void eAssertStatus(OpenLibraryException e, int status) {
        assertEquals(e.getStatusCode(), Integer.valueOf(status));
        assertTrue(e.getMessage().contains(Integer.toString(status)), e.getMessage());
    }

    // ---- retries (HttpClient retries 429 and 503 three times) ----

    @DataProvider(name = "eRetriedStatuses")
    public Object[][] eRetriedStatuses() {
        return new Object[][] {
                // status, Retry-After header (null: none), body, kind
                { 429, null, "slow down", Kind.RATE_LIMITED },
                { 429, "", "", Kind.RATE_LIMITED }, // an empty Retry-After header
                { 503, null, "", Kind.SERVER_ERROR }, // an empty body
        };
    }

    /** When all four tries (1 request + 3 retries) fail, the whole call fails; the same client then works normally. */
    @Test(dataProvider = "eRetriedStatuses")
    public void retriedStatusThatPersistsFailsAfterFourRequests(int status, String retryAfter, String body, Kind kind)
            throws Exception {
        for (int i = 0; i < 4; i++) {
            MockResponse.Builder response = new MockResponse.Builder().code(status).body(body);
            if (retryAfter != null) {
                response.setHeader("Retry-After", retryAfter);
            }
            server.enqueue(response.build());
        }
        // a fifth try in the first call would get this and succeed
        enqueueJson(fixture("books-api-two-isbns.json"));
        OpenLibraryClient client = client(E_CONTACT);

        OpenLibraryException e = fetchExpectingFailure(client, E_ISBNS);

        assertEquals(server.getRequestCount(), 4);
        eAssertFailure(e, kind);
        eAssertStatus(e, status);
        assertEquals(e.getResponseSnippet(), body);

        BookDetails hobbit = client.fetchByIsbns(E_ISBNS).get(HOBBIT);
        assertNotNull(hobbit);
        assertEquals(hobbit.getAuthor(), "J.R.R. Tolkien");
        assertEquals(hobbit.getPageCount(), Integer.valueOf(310));
        assertEquals(server.getRequestCount(), 5);
    }

    /**
     * Failed tries are retried until one succeeds, even the last of the 3 retries: a 429 whose Retry-After is not a
     * number (HttpClient's own backoff is used instead), a 503, a plain 429, then the saved response.
     */
    @Test
    public void callSucceedsWhenARetrySucceeds() throws Exception {
        server.enqueue(new MockResponse.Builder().code(429).setHeader("Retry-After", "soon").body("slow down").build());
        enqueueStatus(503, "down");
        enqueueStatus(429, "slow down");
        enqueueJson(fixture("books-api-two-isbns.json"));

        Map<String, BookDetails> result = client(null).fetchByIsbns(List.of(HOBBIT, GATSBY));

        assertEquals(result.get(HOBBIT).getAuthor(), "J.R.R. Tolkien");
        assertNotNull(result.get(GATSBY));
        assertEquals(server.getRequestCount(), 4);
    }

    /**
     * A Retry-After of one second is waited out (this test really waits): the retry reaches the server at least about a
     * second after the 429, although the client's own retry interval is 1 ms, and it succeeds.
     */
    @Test
    public void retryAfterOfOneSecondIsWaitedOutAndSucceeds() throws Exception {
        List<Long> arrivals = Collections.synchronizedList(new ArrayList<>());
        server.setDispatcher(new Dispatcher() {

            @Override
            public MockResponse dispatch(RecordedRequest request) {
                arrivals.add(System.nanoTime());
                return arrivals.size() == 1
                        ? new MockResponse.Builder().code(429).setHeader("Retry-After", "1").build()
                        : new MockResponse.Builder().setHeader("Content-Type", "application/json").body("{}").build();
            }
        });

        assertTrue(client(null).fetchByIsbns(List.of(UNKNOWN)).containsKey(UNKNOWN));
        assertEquals(server.getRequestCount(), 2);
        long waitedMs = TimeUnit.NANOSECONDS.toMillis(arrivals.get(1) - arrivals.get(0));
        assertTrue(waitedMs >= 950, "retry sent " + waitedMs + " ms after a 429 with Retry-After: 1");
    }

    /** A Retry-After of an hour is not waited for: the 429 comes back at once as RATE_LIMITED. */
    @Test(timeOut = 30000)
    public void retryAfterOfAnHourIsNotWaitedFor() throws Exception {
        server.setDispatcher(new Dispatcher() {

            @Override
            public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse.Builder().code(429).setHeader("Retry-After", "3600").body("slow down").build();
            }
        });
        OpenLibraryClient client = client(E_CONTACT);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<Object> call = executor.submit(() -> {
                try {
                    client.fetchByIsbns(E_ISBNS);
                    return "no exception";
                } catch (OpenLibraryException e) {
                    return e;
                }
            });
            Object outcome = null;
            try {
                outcome = call.get(6, TimeUnit.SECONDS);
            } catch (TimeoutException stillWaiting) {
                call.cancel(true);
                fail("call is still waiting after 6 s because the server said Retry-After: 3600");
            }
            assertTrue(outcome instanceof OpenLibraryException, String.valueOf(outcome));
            eAssertFailure((OpenLibraryException) outcome, Kind.RATE_LIMITED);
        } finally {
            executor.shutdownNow();
        }
    }

    /** The production-like client (30 s timeout) waits for a response that takes 2 s (this test really waits). */
    @Test
    public void productionClientWaitsForAResponseThatTakesTwoSeconds() throws Exception {
        server.enqueue(new MockResponse.Builder().setHeader("Content-Type", "application/json")
                .body(fixture("books-api-two-isbns.json")).headersDelay(2, TimeUnit.SECONDS).build());

        Map<String, BookDetails> result = new OpenLibraryClient(server.url("/").toString(), "me@example.org")
                .fetchByIsbns(List.of(HOBBIT));

        assertNotNull(result.get(HOBBIT));
    }

    // ---- error statuses that are not retried ----

    @DataProvider(name = "eHttpErrors")
    public Object[][] eHttpErrors() {
        return new Object[][] {
                // status, body
                { 300, "{}" }, // without a Location header, and although the body is JSON
                { 302, "moved" }, // without a Location header
                { 400, "nope" },
                { 401, "nope" },
                { 403, "nope" },
                { 404, "" }, // an empty body gives an empty snippet, not null
                { 410, "nope" },
                { 418, "status 418" },
        };
    }

    /** A non-2xx status other than 429 and 5xx is HTTP_ERROR with its status, and is sent only once. */
    @Test(dataProvider = "eHttpErrors")
    public void otherNon2xxIsHttpErrorAndIsNotRetried(int status, String body) throws Exception {
        for (int i = 0; i < 4; i++) {
            enqueueStatus(status, body); // a retry would be answered, and counted
        }

        OpenLibraryException e = fetchExpectingFailure(client(E_CONTACT), E_ISBNS);

        eAssertFailure(e, Kind.HTTP_ERROR);
        eAssertStatus(e, status);
        assertEquals(e.getResponseSnippet(), body);
        assertEquals(server.getRequestCount(), 1);
    }

    @DataProvider(name = "eServerErrors")
    public Object[][] eServerErrors() {
        return new Object[][] { { 500, "boom" }, { 502, "bad gateway" }, { 504, "status 504" } };
    }

    /**
     * A 5xx status other than 503 (see the retry tests above) is SERVER_ERROR with its status, and is sent only once:
     * HttpClient retries 429 and 503 only.
     */
    @Test(dataProvider = "eServerErrors")
    public void serverErrorIsServerErrorAndIsNotRetried(int status, String body) throws Exception {
        for (int i = 0; i < 4; i++) {
            enqueueStatus(status, body); // a retry would be answered, and counted
        }

        OpenLibraryException e = fetchExpectingFailure(client(E_CONTACT), E_ISBNS);

        eAssertFailure(e, Kind.SERVER_ERROR);
        eAssertStatus(e, status);
        assertEquals(e.getResponseSnippet(), body);
        assertEquals(server.getRequestCount(), 1);
    }

    // ---- 2xx responses that are not what the Books API sends ----

    /** A body that is one record (or {@code null} etc.) under the given ISBN's bibkey. */
    private static String eRecord(String isbn, String recordJson) {
        return "{\"ISBN:" + isbn + "\": " + recordJson + "}";
    }

    /** A row whose expected snippet is the whole body. */
    private static Object[] eSame(String body) {
        return new Object[] { body, body };
    }

    @DataProvider(name = "eBadBodies")
    public Object[][] eBadBodies() {
        return new Object[][] {
                // body, expected snippet
                // not a JSON object: a short body is its own snippet
                eSame("<html><body>Oops</body></html>"),
                eSame("[]"),
                eSame(""),
                eSame("   \n\t  "),
                eSame("var _OLBookInfo = {};"), // what the Books API sends without format=json
                eSame("\"just a string\""),
                eSame("42"),
                eSame("null"),
                eSame("true"),
                eSame("not json at all"),
                // broken or cut-off JSON, never read as a partial record
                eSame("{not json"),
                eSame("{\"ISBN:" + GATSBY + "\": {"), // cut off just after a record opens
                eSame("{\"ISBN:" + HOBBIT + "\": {\"authors\": [{\"name\": \"J.R.R. Tolkien\"}],"), // after an author
                eSame("{\"ISBN:" + HOBBIT + "\":{\"authors\":[{\"name"), // inside a field name
                // a JSON object followed by more
                eSame("{} <html>oops</html>"),
                eSame("{\"ISBN:" + HOBBIT + "\": {}} trailing"),
                eSame("{}{}"),
                eSame("{} 12"),
                // a record that is not a JSON object
                eSame(eRecord(GATSBY, "null")),
                eSame(eRecord(GATSBY, "\"a record\"")),
                eSame(eRecord(GATSBY, "[]")),
                eSame(eRecord(GATSBY, "[1, 2]")),
                eSame(eRecord(GATSBY, "[{\"a\": 1}]")),
                eSame(eRecord(GATSBY, "42")),
                eSame(eRecord(GATSBY, "true")),
                // one bad record fails the whole batch, although the other record is fine
                eSame("{\"ISBN:" + GATSBY + "\":{},\"ISBN:" + HOBBIT + "\":null}"),
                // the snippet is the body cut to its first 500 characters
                eSame("<" + "y".repeat(498) + ">"), // exactly 500: all of it
                { "x".repeat(499) + "Y" + "z", "x".repeat(499) + "Y" }, // 501: the 500th character is the last kept
                { "<" + "abcdefghij".repeat(100), "<" + "abcdefghij".repeat(49) + "abcdefghi" }, // 1001
        };
    }

    /** A 2xx body that is not a JSON object keyed by bibkey, or that has a record that is not an object. */
    @Test(dataProvider = "eBadBodies")
    public void badBodyIsBadResponse(String body, String snippet) throws Exception {
        enqueueJson(body);

        OpenLibraryException e = fetchExpectingFailure(client(E_CONTACT), E_ISBNS);

        eAssertFailure(e, Kind.BAD_RESPONSE);
        assertEquals(e.getResponseSnippet(), snippet);
    }

    @Test
    public void noContentIsBadResponseWithItsRealStatus() throws Exception {
        server.enqueue(new MockResponse.Builder().code(204).build());

        OpenLibraryException e = fetchExpectingFailure(client(E_CONTACT), E_ISBNS);

        eAssertFailure(e, Kind.BAD_RESPONSE);
        assertEquals(e.getStatusCode(), Integer.valueOf(204), "the status the server sent, not an invented 200");
    }

    @DataProvider(name = "eHugeBodyStatuses")
    public Object[][] eHugeBodyStatuses() {
        return new Object[][] { { 200, Kind.BAD_RESPONSE }, { 502, Kind.SERVER_ERROR } };
    }

    /** A 20 MB HTML page, as a 2xx body or as an error page. */
    @Test(dataProvider = "eHugeBodyStatuses")
    public void hugeBodyGivesA500CharacterSnippetAndAShortMessage(int status, Kind kind) throws Exception {
        enqueueStatus(status, "<html>" + "y".repeat(20_000_000));

        OpenLibraryException e = fetchExpectingFailure(client(E_CONTACT), E_ISBNS);

        eAssertFailure(e, kind);
        assertEquals(e.getResponseSnippet(), "<html>" + "y".repeat(494)); // its first 500 characters
        assertTrue(e.getMessage().length() < 2000, "message should not carry the body");
    }

    /** 200,000 nested arrays: BAD_RESPONSE, not an Error such as a stack overflow. */
    @Test
    public void veryDeeplyNestedJsonIsBadResponse() throws Exception {
        enqueueJson("[".repeat(200_000));

        eAssertFailure(fetchExpectingFailure(client(E_CONTACT), E_ISBNS), Kind.BAD_RESPONSE);
    }

    @DataProvider(name = "eEmojiAtTheCut")
    public Object[][] eEmojiAtTheCut() {
        return new Object[][] {
                // status, Content-Type (null: none), kind
                { 404, null, Kind.HTTP_ERROR }, // an error page
                { 200, "text/html; charset=utf-8", Kind.BAD_RESPONSE }, // an HTML page instead of JSON
        };
    }

    /**
     * An emoji (two UTF-16 units) across the 500-character cut is not split in half: the snippet stops just before it,
     * after the 499 characters in front of it.
     */
    @Test(dataProvider = "eEmojiAtTheCut")
    public void snippetDoesNotEndInHalfAnEmoji(int status, String contentType, Kind kind) throws Exception {
        MockResponse.Builder response = new MockResponse.Builder().code(status).body("a".repeat(499) + "😀 and more");
        if (contentType != null) {
            response.setHeader("Content-Type", contentType);
        }
        server.enqueue(response.build());

        OpenLibraryException e = fetchExpectingFailure(client(E_CONTACT), E_ISBNS);

        eAssertFailure(e, kind);
        assertEquals(e.getResponseSnippet(), "a".repeat(499));
    }

    /**
     * No body gives no snippet. A body of exactly 500 characters is not cut at all, even when its last character is the
     * first half of a pair: only a longer body is cut, and only then is a pair kept from being split.
     */
    @Test
    public void snippetOfNoBodyIsNullAndOfExactly500CharactersIsTheWholeBody() {
        assertNull(OpenLibraryClient.snippet(null));
        String endsInHalfAPair = "a".repeat(499) + "\uD83D";
        assertEquals(OpenLibraryClient.snippet(endsInHalfAPair), endsInHalfAPair);
    }

    // ---- redirects, charsets, kinds ----

    @Test
    public void redirectWithLocationIsFollowed() throws Exception {
        server.enqueue(new MockResponse.Builder().code(302)
                .setHeader("Location", server.url("/mirror/api/books").toString()).build());
        enqueueJson(fixture("books-api-two-isbns.json"));

        BookDetails hobbit = client(null).fetchByIsbns(List.of(HOBBIT)).get(HOBBIT);

        assertNotNull(hobbit);
        assertEquals(hobbit.getAuthor(), "J.R.R. Tolkien");
        assertEquals(hobbit.getPageCount(), Integer.valueOf(310));
    }

    @DataProvider(name = "eIllegalCharsetNames")
    public Object[][] eIllegalCharsetNames() {
        return new Object[][] {
                // status, Content-Type whose charset is not a legal name (a charset Java merely does not know is read
                // as UTF-8: see the bUtf8ContentTypes rows)
                { 200, "application/json; charset='utf-8'" }, // in single quotes, a known server mistake
                { 404, "application/json; charset='utf-8'" },
                { 200, "text/html; charset=a b" }, // a space in the name
                { 404, "text/html; charset=a b" },
        };
    }

    /**
     * A valid UTF-8 body whose Content-Type names a charset that is not a legal name: BAD_RESPONSE with the status the
     * server sent and no snippet (the body could not be read), not an unchecked exception that would end the
     * operation's thread.
     */
    @Test(dataProvider = "eIllegalCharsetNames")
    public void charsetThatIsNotALegalNameIsBadResponseWithItsStatus(int status, String contentType) throws Exception {
        server.enqueue(new MockResponse.Builder()
                .code(status)
                .setHeader("Content-Type", contentType)
                .body(eRecord(HOBBIT, "{\"authors\": [{\"name\": \"J.R.R. Tolkien\"}]}"))
                .build());

        OpenLibraryException e = fetchExpectingFailure(client(E_CONTACT), E_ISBNS);

        eAssertFailure(e, Kind.BAD_RESPONSE);
        eAssertStatus(e, status);
        assertNull(e.getResponseSnippet(), "the body could not be read");
    }

    @Test
    public void kindsAreTheSevenOfTheSpec() {
        assertEquals(EnumSet.allOf(Kind.class), EnumSet.of(Kind.TIMEOUT, Kind.CONNECTION_FAILED, Kind.RATE_LIMITED,
                Kind.SERVER_ERROR, Kind.HTTP_ERROR, Kind.BAD_RESPONSE, Kind.INTERRUPTED));
    }

    // ---- what a failure writes to the log ----

    /** Collects everything the client logs, at every level, from creation until {@link #close()}. */
    private static final class ELogCapture extends AbstractAppender implements AutoCloseable {

        private record Entry(Level level, String message, Throwable thrown) {
        }

        private final Logger logger = (Logger) LogManager.getLogger(OpenLibraryClient.logger.getName());
        private final Level levelBefore = logger.getLevel();
        private final List<Entry> entries = Collections.synchronizedList(new ArrayList<>());

        ELogCapture() {
            super("openlibrary-client-test-capture", null, null, true, Property.EMPTY_ARRAY);
            start();
            logger.addAppender(this);
            logger.setLevel(Level.ALL);
        }

        @Override
        public void append(LogEvent event) {
            entries.add(new Entry(event.getLevel(), event.getMessage().getFormattedMessage(), event.getThrown()));
        }

        /** The messages logged at the given level. */
        List<String> messagesAt(Level level) {
            synchronized (entries) {
                return entries.stream().filter(e -> e.level() == level).map(Entry::message).toList();
            }
        }

        /** The exceptions logged with any message. */
        List<Throwable> thrown() {
            synchronized (entries) {
                return entries.stream().map(Entry::thrown).filter(t -> t != null).toList();
            }
        }

        /** Every message, and every exception logged with one (with its causes), as text. */
        String allText() {
            StringBuilder text = new StringBuilder();
            synchronized (entries) {
                for (Entry e : entries) {
                    text.append(e.message()).append('\n');
                    for (Throwable t = e.thrown(); t != null; t = t.getCause()) {
                        text.append(t).append('\n');
                    }
                }
            }
            return text.toString();
        }

        @Override
        public void close() {
            logger.removeAppender(this);
            logger.setLevel(levelBefore);
            stop();
        }
    }

    /**
     * A failure is logged at WARN with the details the user is not shown: its message (kind and status) and the start
     * of the response; the exception behind it is logged too.
     */
    @Test
    public void failureIsLoggedAtWarnWithItsMessageTheResponseAndItsCause() throws Exception {
        enqueueStatus(404, "no record of that book");
        OpenLibraryException e;
        List<String> warnings;
        List<Throwable> thrown;
        try (ELogCapture log = new ELogCapture()) {
            e = fetchExpectingFailure(client(E_CONTACT), E_ISBNS);
            warnings = log.messagesAt(Level.WARN);
            thrown = log.thrown();
        }

        assertTrue(warnings.stream().anyMatch(w -> w.contains(e.getMessage()) && w.contains("no record of that book")),
                "no WARN with the message and the response: " + warnings);
        assertNotNull(e.getCause());
        assertTrue(thrown.contains(e.getCause()), "the cause was not logged: " + thrown);
    }

    @DataProvider(name = "eFailuresWithoutAResponse")
    public Object[][] eFailuresWithoutAResponse() {
        return new Object[][] {
                // what the HTTP layer throws, the kind
                { new SocketTimeoutException("Read timed out"), Kind.TIMEOUT },
                { new ConnectException("Connection refused"), Kind.CONNECTION_FAILED },
        };
    }

    /** A failure with no response to show, such as a timeout or a refused connection, is logged at WARN too. */
    @Test(dataProvider = "eFailuresWithoutAResponse")
    public void failureWithoutAResponseIsLoggedAtWarnWithItsMessage(IOException thrown, Kind kind) throws Exception {
        OpenLibraryClient client = new OpenLibraryClient(server.url("/").toString(), E_CONTACT,
                fHttpLayerThrowing(thrown));
        OpenLibraryException e;
        List<String> warnings;
        try (ELogCapture log = new ELogCapture()) {
            e = fetchExpectingFailure(client, E_ISBNS);
            warnings = log.messagesAt(Level.WARN);
        }

        assertEquals(e.getKind(), kind);
        assertTrue(warnings.stream().anyMatch(w -> w.contains(e.getMessage())),
                "no WARN with the message: " + warnings);
    }

    /** Nothing the client logs contains the user's contact, which is only ever sent in the User-Agent. */
    @Test
    public void contactIsNeverLogged() throws Exception {
        String text;
        try (ELogCapture log = new ELogCapture()) {
            enqueueStatus(404, "no record of that book");
            fetchExpectingFailure(client(E_CONTACT), E_ISBNS);
            for (int i = 0; i < 4; i++) {
                enqueueStatus(503, "down"); // retried, then SERVER_ERROR
            }
            fetchExpectingFailure(client(E_CONTACT), E_ISBNS);
            text = log.allText();
        }

        assertFalse(text.isEmpty(), "nothing was logged");
        assertFalse(text.contains(E_CONTACT), text);
    }

    // ===== timeouts, connection failures, cancel =====

    /** A one-record Hobbit response, served wherever a call must succeed (e.g. reusing a client after a failure). */
    private static final String F_HOBBIT_JSON = "{\"ISBN:" + HOBBIT + "\":{\"authors\":[{\"name\":\"J.R.R. Tolkien\"}],"
            + "\"publishers\":[{\"name\":\"HarperCollins\"}],\"publish_date\":\"2009\",\"number_of_pages\":310}}";

    /** Client pointed at the mock server, with no contact and the given HTTP layer. */
    private OpenLibraryClient fClient(HttpClient http) {
        return new OpenLibraryClient(server.url("/").toString(), null, http);
    }

    private static void fAssertHobbit(Map<String, BookDetails> result) {
        assertNotNull(result.get(HOBBIT));
        assertEquals(result.get(HOBBIT).getAuthor(), "J.R.R. Tolkien");
        assertEquals(result.get(HOBBIT).getPageCount(), Integer.valueOf(310));
    }

    /** A mocked HTTP layer whose every request fails with the given exception. */
    private static HttpClient fHttpLayerThrowing(IOException failure) throws IOException {
        return fHttpLayerThrowing(failure, false);
    }

    /**
     * A mocked HTTP layer whose every request fails with the given exception, after setting the calling thread's
     * interrupt flag if {@code interruptFirst} (a cancel that lands while the request is being sent or read).
     */
    private static HttpClient fHttpLayerThrowing(IOException failure, boolean interruptFirst) throws IOException {
        HttpClient http = mock(HttpClient.class);
        Answer<Object> fail = invocation -> {
            if (interruptFirst) {
                Thread.currentThread().interrupt();
            }
            throw failure;
        };
        when(http.getAsString(any(), any())).thenAnswer(fail);
        when(http.getResponse(any(), any(), any())).thenAnswer(fail);
        return http;
    }

    /** Interrupts {@code target} from another thread after {@code millis} ms; finish with fFinishInterrupter. */
    private static Thread fInterruptLater(Thread target, long millis) {
        Thread interrupter = new Thread(() -> {
            try {
                Thread.sleep(millis);
            } catch (InterruptedException e) {
                return;
            }
            target.interrupt();
        }, "f-test-interrupter");
        interrupter.setDaemon(true);
        interrupter.start();
        return interrupter;
    }

    /** Waits for the interrupter to end, then clears this thread's interrupt flag (also if the interrupt came late). */
    private static void fFinishInterrupter(Thread interrupter) {
        boolean joined = false;
        while (!joined) {
            Thread.interrupted();
            try {
                interrupter.join();
                joined = true;
            } catch (InterruptedException e) {
                // the interrupt landed while joining; the flag is clear now, try again
            }
        }
        Thread.interrupted();
    }

    private static int fFreePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    /** Base URL of a mock server that was started and then closed again, so nothing listens on its port. */
    private static String fClosedMockServerUrl() throws IOException {
        try (MockWebServer dead = new MockWebServer()) {
            dead.start();
            return dead.url("/").toString();
        }
    }

    /**
     * Minimal raw HTTP server: on every connection it reads the request head, sends the next of {@code replies} as is
     * (the last one again once they run out) and closes the connection. Close the returned socket to stop it; its URL
     * is {@code http://localhost:<port>}.
     */
    private static ServerSocket fRawServer(String... replies) throws IOException {
        ServerSocket socket = new ServerSocket(0);
        Thread t = new Thread(() -> {
            try {
                for (int connection = 0;; connection++) {
                    String reply = replies[Math.min(connection, replies.length - 1)];
                    Socket s = socket.accept();
                    InputStream in = s.getInputStream();
                    int matched = 0;
                    int c;
                    while (matched < 4 && (c = in.read()) != -1) {
                        matched = (c == (matched % 2 == 0 ? '\r' : '\n')) ? matched + 1 : (c == '\r' ? 1 : 0);
                    }
                    OutputStream out = s.getOutputStream();
                    out.write(reply.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    s.close();
                }
            } catch (IOException e) {
                // server closed
            }
        });
        t.setDaemon(true);
        t.start();
        return socket;
    }

    // --- cancel (interrupt) before, between, during and after requests ---

    /**
     * Interrupted before the call: INTERRUPTED, which is not "service unavailable"; the flag is still set afterwards;
     * and no request reaches the server, although it has an answer ready.
     */
    @Test
    public void interruptBeforeTheCallSendsNothingAndKeepsTheFlag() throws Exception {
        enqueueJson(fixture("books-api-two-isbns.json"));
        OpenLibraryClient client = client(null);

        Thread.currentThread().interrupt();
        OpenLibraryException e;
        boolean flagAfter;
        try {
            e = fetchExpectingFailure(client, List.of(GATSBY));
            flagAfter = Thread.currentThread().isInterrupted();
        } finally {
            Thread.interrupted();
        }

        assertEquals(e.getKind(), Kind.INTERRUPTED);
        assertFalse(e.isServiceUnavailable());
        assertTrue(flagAfter, "the interrupt flag must still be set");
        assertEquals(server.getRequestCount(), 0);
    }

    /** Flag already set and an empty list: still an empty map, no request, and the flag is left set. */
    @Test
    public void interruptFlagAlreadySetWithEmptyListReturnsEmptyMapAndKeepsFlag() throws Exception {
        OpenLibraryClient client = client(null);

        Thread.currentThread().interrupt();
        Map<String, BookDetails> result;
        boolean flagAfter;
        try {
            result = client.fetchByIsbns(List.of());
            flagAfter = Thread.currentThread().isInterrupted();
        } finally {
            Thread.interrupted();
        }

        assertTrue(result.isEmpty());
        assertTrue(flagAfter, "the interrupt flag must still be set");
        assertEquals(server.getRequestCount(), 0);
    }

    /** Flag already set and a bad ISBN: still the caller's bug (IllegalArgumentException), and the flag is left set. */
    @Test
    public void interruptFlagAlreadySetWithInvalidIsbnIsStillAnIllegalArgumentAndKeepsFlag() {
        OpenLibraryClient client = client(null);

        Thread.currentThread().interrupt();
        boolean flagAfter;
        try {
            expectThrows(IllegalArgumentException.class, () -> client.fetchByIsbns(List.of("978-0-261")));
            flagAfter = Thread.currentThread().isInterrupted();
        } finally {
            Thread.interrupted();
        }

        assertTrue(flagAfter, "the interrupt flag must still be set");
    }

    /**
     * Interrupted 500 ms into the client's 3 s wait before its second request: INTERRUPTED comes promptly, with the
     * flag still set, and the second request is never sent although the server has an answer ready.
     */
    @Test
    public void interruptDuringTheDelayBetweenRequestsIsPromptAndSendsNothing() throws Exception {
        enqueueJson("{}");
        enqueueJson("{}");
        OpenLibraryClient client = fClient(new HttpClient(3000, 10, 30));
        client.fetchByIsbns(List.of(GATSBY));

        Thread interrupter = fInterruptLater(Thread.currentThread(), 500);
        long start = System.nanoTime();
        OpenLibraryException e;
        long elapsedMs;
        boolean flagAfter;
        try {
            e = fetchExpectingFailure(client, List.of(HOBBIT));
            elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            flagAfter = Thread.currentThread().isInterrupted();
        } finally {
            fFinishInterrupter(interrupter);
        }

        assertEquals(e.getKind(), Kind.INTERRUPTED);
        assertTrue(flagAfter, "the interrupt flag must still be set");
        assertTrue(elapsedMs < 2000, "INTERRUPTED only after " + elapsedMs + " ms");
        assertEquals(server.getRequestCount(), 1, "the second request must not be sent");
    }

    /** A cancelled wait does not reset the throttle: the next call on the same client still keeps the 1.5 s gap. */
    @Test(timeOut = 30000)
    public void interruptDuringThrottleWaitThenReuseHonoursTheDelayAndWorks() throws Exception {
        List<Long> arrivals = Collections.synchronizedList(new ArrayList<>());
        server.setDispatcher(new Dispatcher() {

            @Override
            public MockResponse dispatch(RecordedRequest request) {
                arrivals.add(TimeUnit.NANOSECONDS.toMillis(System.nanoTime()));
                return new MockResponse.Builder().body(F_HOBBIT_JSON).build();
            }
        });
        OpenLibraryClient c = fClient(new HttpClient(1500, 1, 30));
        fAssertHobbit(c.fetchByIsbns(List.of(HOBBIT)));

        Thread interrupter = fInterruptLater(Thread.currentThread(), 300);
        OpenLibraryException e;
        boolean flagAfter;
        try {
            e = fetchExpectingFailure(c, List.of(HOBBIT));
            flagAfter = Thread.currentThread().isInterrupted();
        } finally {
            fFinishInterrupter(interrupter);
        }
        assertEquals(e.getKind(), Kind.INTERRUPTED);
        assertTrue(flagAfter);
        assertEquals(server.getRequestCount(), 1);

        fAssertHobbit(c.fetchByIsbns(List.of(HOBBIT)));
        assertTrue(arrivals.get(1) - arrivals.get(0) >= 1400, "gap after a cancelled call must still be kept");
    }

    /**
     * Interrupted 300 ms into a request whose answer takes 1.5 s: the answer is discarded, INTERRUPTED with the flag
     * still set, after exactly one request; the same client then works for the next call.
     */
    @Test(timeOut = 20000)
    public void interruptWhileTheRequestIsInFlightDiscardsTheResponseAndTheClientStillWorks() throws Exception {
        server.enqueue(new MockResponse.Builder()
                .code(200)
                .body(fixture("books-api-two-isbns.json"))
                .headersDelay(1500, TimeUnit.MILLISECONDS)
                .build());
        enqueueJson(F_HOBBIT_JSON);
        OpenLibraryClient client = client(null);

        Thread interrupter = fInterruptLater(Thread.currentThread(), 300);
        OpenLibraryException e;
        boolean flagAfter;
        try {
            e = fetchExpectingFailure(client, List.of(GATSBY));
            flagAfter = Thread.currentThread().isInterrupted();
        } finally {
            fFinishInterrupter(interrupter);
        }

        assertEquals(e.getKind(), Kind.INTERRUPTED);
        assertTrue(flagAfter, "the interrupt flag must still be set");
        assertEquals(server.getRequestCount(), 1);

        fAssertHobbit(client.fetchByIsbns(List.of(HOBBIT)));
    }

    @Test(timeOut = 60000)
    public void manyCancelledInFlightCallsDoNotLeakConnections() throws Exception {
        server.setDispatcher(new Dispatcher() {

            @Override
            public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse.Builder().body(F_HOBBIT_JSON).headersDelay(150, TimeUnit.MILLISECONDS).build();
            }
        });
        OpenLibraryClient c = client(null);
        for (int i = 0; i < 12; i++) {
            Thread interrupter = fInterruptLater(Thread.currentThread(), 40);
            OpenLibraryException e = fetchExpectingFailure(c, List.of(HOBBIT));
            Thread.interrupted();
            Thread.sleep(200); // let the interrupter finish
            fFinishInterrupter(interrupter);
            assertEquals(e.getKind(), Kind.INTERRUPTED, "round " + i + ": " + e.getMessage());
        }
        fAssertHobbit(c.fetchByIsbns(List.of(HOBBIT)));
    }

    @Test(timeOut = 20000)
    public void interruptWhileRateLimitedResponseIsInFlightSendsNoRetry() throws Exception {
        server.enqueue(new MockResponse.Builder().code(429).headersDelay(600, TimeUnit.MILLISECONDS).build());
        enqueueJson(F_HOBBIT_JSON);
        OpenLibraryClient c = client(null);

        Thread interrupter = fInterruptLater(Thread.currentThread(), 200);
        OpenLibraryException e;
        boolean flagAfter;
        try {
            e = fetchExpectingFailure(c, List.of(HOBBIT));
            flagAfter = Thread.currentThread().isInterrupted();
        } finally {
            fFinishInterrupter(interrupter);
        }
        assertEquals(e.getKind(), Kind.INTERRUPTED);
        assertTrue(flagAfter);

        Thread.sleep(300);
        assertEquals(server.getRequestCount(), 1, "a cancelled call must not retry");
    }

    /**
     * Open Library (or a proxy) asks to come back in 30 s (longer waits are not retried at all) and the user cancels
     * 700 ms into that wait: INTERRUPTED promptly, flag still set, no retry sent.
     */
    @Test(timeOut = 20000)
    public void interruptWhileWaitingOutALongRetryAfterIsPromptAndSendsNoRetry() throws Exception {
        server.enqueue(new MockResponse.Builder().code(429).setHeader("Retry-After", "30").body("slow down").build());
        server.enqueue(new MockResponse.Builder().body("{}").build());
        OpenLibraryClient c = client(null);

        Thread interrupter = fInterruptLater(Thread.currentThread(), 700);
        long start = System.nanoTime();
        OpenLibraryException e;
        long elapsedMs;
        boolean flagAfter;
        try {
            e = fetchExpectingFailure(c, List.of(HOBBIT));
            elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            flagAfter = Thread.currentThread().isInterrupted();
        } finally {
            fFinishInterrupter(interrupter);
        }

        assertEquals(e.getKind(), Kind.INTERRUPTED);
        assertTrue(flagAfter, "interrupt flag must stay set");
        assertTrue(elapsedMs < 5000, "cancel should be prompt, took " + elapsedMs + " ms");
        assertEquals(server.getRequestCount(), 1, "no retry after cancel");
    }

    @Test(timeOut = 20000)
    public void interruptDuringBackoffBetweenRetriesIsReportedPromptlyAndClientIsReusable() throws Exception {
        server.setDispatcher(new Dispatcher() {

            @Override
            public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse.Builder().code(429).body("slow down").build();
            }
        });
        OpenLibraryClient c = fClient(new HttpClient(0, 5000, 30));

        Thread interrupter = fInterruptLater(Thread.currentThread(), 400);
        long start = System.currentTimeMillis();
        OpenLibraryException e;
        long took;
        boolean flagAfter;
        try {
            e = fetchExpectingFailure(c, List.of(HOBBIT));
            took = System.currentTimeMillis() - start;
            flagAfter = Thread.currentThread().isInterrupted();
        } finally {
            fFinishInterrupter(interrupter);
        }
        assertEquals(e.getKind(), Kind.INTERRUPTED);
        assertTrue(flagAfter, "interrupt flag must stay set");
        assertTrue(took < 3000, "cancel during retry back-off took " + took + " ms");
        assertEquals(server.getRequestCount(), 1, "no retry may be sent after cancel");

        server.setDispatcher(new Dispatcher() {

            @Override
            public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse.Builder().body(F_HOBBIT_JSON).build();
            }
        });
        fAssertHobbit(c.fetchByIsbns(List.of(HOBBIT)));
    }

    // --- failures reported by the HTTP layer itself ---

    @DataProvider
    public Object[][] fHttpLayerFailures() {
        return new Object[][] {
                // exception, whether the HTTP layer sets the interrupt flag before throwing it, expected kind and flag
                // a SocketTimeoutException is also an InterruptedIOException, but it is a timeout, not a cancel
                { new SocketTimeoutException("Read timed out"), false, Kind.TIMEOUT, false },
                // a cancel reported without the flag set: still INTERRUPTED, and the flag is set for the caller
                { new InterruptedIOException("cancelled"), false, Kind.INTERRUPTED, true },
                // a cancel that arrives as a plain I/O error (e.g. the socket closed under it): the flag set during
                // the call makes it INTERRUPTED, not CONNECTION_FAILED, and the flag stays set
                { new IOException("Socket closed"), true, Kind.INTERRUPTED, true },
        };
    }

    @Test(dataProvider = "fHttpLayerFailures")
    public void timeoutAndCancelFromTheHttpLayerAreToldApart(IOException thrown, boolean interruptFirst,
            Kind expectedKind, boolean expectedFlagAfter) throws Exception {
        OpenLibraryClient client = new OpenLibraryClient(server.url("/").toString(), null,
                fHttpLayerThrowing(thrown, interruptFirst));
        assertFalse(Thread.currentThread().isInterrupted(), "the flag must be clear before the call");

        OpenLibraryException e;
        boolean flagAfter;
        try {
            e = fetchExpectingFailure(client, List.of(GATSBY));
            flagAfter = Thread.currentThread().isInterrupted();
        } finally {
            Thread.interrupted();
        }

        assertEquals(e.getKind(), expectedKind);
        assertEquals(flagAfter, expectedFlagAfter, "interrupt flag after the call");
    }

    @Test
    public void connectExceptionFromTheHttpLayerIsConnectionFailed() throws Exception {
        OpenLibraryClient client = new OpenLibraryClient(server.url("/").toString(), null,
                fHttpLayerThrowing(new ConnectException("refused")));

        OpenLibraryException e = fetchExpectingFailure(client, List.of(HOBBIT));

        assertEquals(e.getKind(), Kind.CONNECTION_FAILED);
        assertNull(e.getStatusCode());
    }

    // --- timeouts ---

    /**
     * The server answers only after 3 s, the HttpClient timeout is 1 s: TIMEOUT well before the answer, with no status,
     * counted as "service unavailable" and the interrupt flag left clear; the same client then works again.
     */
    @Test(timeOut = 15000)
    public void slowServerIsATimeoutAndTheClientStillWorksAfterwards() throws Exception {
        server.enqueue(new MockResponse.Builder()
                .code(200)
                .body(fixture("books-api-two-isbns.json"))
                .headersDelay(3, TimeUnit.SECONDS)
                .build());
        enqueueJson(F_HOBBIT_JSON);
        OpenLibraryClient client = fClient(new HttpClient(0, 1, 1));

        long start = System.nanoTime();
        OpenLibraryException e = fetchExpectingFailure(client, List.of(GATSBY));
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        assertEquals(e.getKind(), Kind.TIMEOUT);
        assertNull(e.getStatusCode());
        assertTrue(e.isServiceUnavailable());
        assertFalse(Thread.currentThread().isInterrupted(), "a timeout must not set the interrupt flag");
        assertTrue(e.getMessage().contains("TIMEOUT"), e.getMessage());
        assertTrue(elapsedMs >= 800, "a 1 s timeout fired after only " + elapsedMs + " ms");
        assertTrue(elapsedMs < 2500, "a 1 s timeout should fire before the 3 s response, took " + elapsedMs + " ms");

        fAssertHobbit(client.fetchByIsbns(List.of(HOBBIT)));
    }

    /** Headers come at once but the body stalls for 3 s: still a 1 s TIMEOUT, not a hang, and the flag stays clear. */
    @Test(timeOut = 15000)
    public void bodyThatStallsAfterTheHeadersIsATimeoutNotAHang() throws Exception {
        server.enqueue(new MockResponse.Builder().body(F_HOBBIT_JSON).bodyDelay(3, TimeUnit.SECONDS).build());
        OpenLibraryClient c = fClient(new HttpClient(0, 1, 1));

        long start = System.nanoTime();
        OpenLibraryException e = fetchExpectingFailure(c, List.of(HOBBIT));
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        assertEquals(e.getKind(), Kind.TIMEOUT);
        assertTrue(elapsedMs < 2500, "took " + elapsedMs + " ms");
        assertFalse(Thread.currentThread().isInterrupted());
    }

    @Test(timeOut = 30000)
    public void repeatedTimeoutsDoNotExhaustThePool() throws Exception {
        server.setDispatcher(new Dispatcher() {

            private final AtomicInteger n = new AtomicInteger();

            @Override
            public MockResponse dispatch(RecordedRequest request) {
                MockResponse.Builder b = new MockResponse.Builder().body(F_HOBBIT_JSON);
                if (n.getAndIncrement() < 7) {
                    b.headersDelay(1500, TimeUnit.MILLISECONDS);
                }
                return b.build();
            }
        });
        OpenLibraryClient c = fClient(new HttpClient(0, 1, 1));
        for (int i = 0; i < 7; i++) {
            assertEquals(fetchExpectingFailure(c, List.of(HOBBIT)).getKind(), Kind.TIMEOUT);
        }
        fAssertHobbit(c.fetchByIsbns(List.of(HOBBIT)));
    }

    @Test
    public void productionTimeoutIsThirtySeconds() {
        assertEquals(OpenLibraryClient.TIMEOUT_SECONDS, 30);
    }

    // --- refused and dropped connections, redirects that fail ---

    @DataProvider
    public Object[][] fClosedPorts() {
        return new Object[][] {
                { "closed mock server (host name)",
                        (Callable<String>) OpenLibraryClientTests::fClosedMockServerUrl },
                { "free port on 127.0.0.1", (Callable<String>) () -> "http://127.0.0.1:" + fFreePort() },
        };
    }

    /**
     * Nothing listens on the port: CONNECTION_FAILED with no status, counted as "service unavailable", flag clear, and
     * the exception names its kind, the batch size and the request URL.
     */
    @Test(dataProvider = "fClosedPorts")
    public void refusedConnectionIsConnectionFailed(String closedPort, Callable<String> deadBaseUrl) throws Exception {
        OpenLibraryClient client = new OpenLibraryClient(deadBaseUrl.call(), null, new HttpClient(0, 1, 30));

        OpenLibraryException e = fetchExpectingFailure(client, List.of(GATSBY, HOBBIT));

        assertEquals(e.getKind(), Kind.CONNECTION_FAILED);
        assertNull(e.getStatusCode());
        assertTrue(e.isServiceUnavailable());
        assertFalse(Thread.currentThread().isInterrupted());
        assertTrue(e.getMessage().contains("CONNECTION_FAILED"), e.getMessage());
        assertEquals(e.getBatchSize(), 2);
        HttpUrl reported = HttpUrl.parse(e.getUrl());
        assertNotNull(reported, "not a URL: " + e.getUrl());
        assertEquals(reported.encodedPath(), "/api/books");
        assertEquals(reported.queryParameter("bibkeys"), "ISBN:" + GATSBY + ",ISBN:" + HOBBIT);
    }

    @Test
    public void redirectToAClosedPortIsConnectionFailed() throws Exception {
        int port = fFreePort();
        server.enqueue(new MockResponse.Builder().code(301)
                .setHeader("Location", "http://localhost:" + port + "/x")
                .build());

        OpenLibraryException e = fetchExpectingFailure(client(null), List.of(HOBBIT));

        assertEquals(e.getKind(), Kind.CONNECTION_FAILED);
        assertNull(e.getStatusCode());
    }

    @Test(timeOut = 30000)
    public void redirectLoopEndsInAnOpenLibraryExceptionNotAHangOrRawRuntimeException() throws Exception {
        server.setDispatcher(new Dispatcher() {

            @Override
            public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse.Builder().code(302)
                        .setHeader("Location", server.url("/loop").toString())
                        .build();
            }
        });

        OpenLibraryException e = fetchExpectingFailure(client(null), List.of(HOBBIT));

        assertFalse(Thread.currentThread().isInterrupted());
        // the failure describes the request the client sent, not the address it was sent round to
        assertTrue(e.getMessage().contains(e.getKind().name()), e.getMessage());
        assertEquals(e.getBatchSize(), 1);
        assertTrue(e.getUrl().startsWith(server.url("/api/books") + "?"), e.getUrl());
    }

    /** The connection drops half-way through the body; the next call on the same client gets a whole answer. */
    @Test
    public void connectionClosedHalfWayThroughTheBodyIsConnectionFailedAndClientIsReusable() throws Exception {
        String partial = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 400\r\n\r\n"
                + "{\"ISBN:" + HOBBIT + "\":{\"auth";
        String whole = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "
                + F_HOBBIT_JSON.getBytes(StandardCharsets.UTF_8).length + "\r\n\r\n" + F_HOBBIT_JSON;
        try (ServerSocket raw = fRawServer(partial, whole)) {
            OpenLibraryClient c = new OpenLibraryClient("http://localhost:" + raw.getLocalPort(), null,
                    new HttpClient(0, 1, 30));
            OpenLibraryException e = fetchExpectingFailure(c, List.of(HOBBIT));
            assertEquals(e.getKind(), Kind.CONNECTION_FAILED);
            assertTrue(e.isServiceUnavailable());
            assertFalse(Thread.currentThread().isInterrupted());

            fAssertHobbit(c.fetchByIsbns(List.of(HOBBIT)));
        }
    }

    // --- reusing one client across many calls ---

    @Test
    public void serverThatClosesEveryConnectionAfterOneReplyIsStillUsableForManyCalls() throws Exception {
        String body = F_HOBBIT_JSON;
        String reply = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: " + body.length()
                + "\r\n\r\n" + body;
        try (ServerSocket raw = fRawServer(reply)) {
            OpenLibraryClient c = new OpenLibraryClient("http://localhost:" + raw.getLocalPort(), null,
                    new HttpClient(0, 1, 30));
            for (int i = 0; i < 5; i++) {
                fAssertHobbit(c.fetchByIsbns(List.of(HOBBIT)));
            }
        }
    }

    @Test
    public void sixtyCallsWithMixedFailuresOnOneClientNeverExhaustConnections() throws Exception {
        server.setDispatcher(new Dispatcher() {

            private final AtomicInteger n = new AtomicInteger();

            @Override
            public MockResponse dispatch(RecordedRequest request) {
                int i = n.getAndIncrement();
                switch (i % 4) {
                    case 0:
                        return new MockResponse.Builder().body(F_HOBBIT_JSON).build();
                    case 1:
                        return new MockResponse.Builder().code(404).body("nope").build();
                    case 2:
                        return new MockResponse.Builder().body("<html>maintenance</html>").build();
                    default:
                        return new MockResponse.Builder().code(400).body("bad").build();
                }
            }
        });
        OpenLibraryClient c = client(null);
        for (int i = 0; i < 60; i++) {
            switch (i % 4) {
                case 0:
                    fAssertHobbit(c.fetchByIsbns(List.of(HOBBIT)));
                    break;
                case 1:
                    assertEquals(fetchExpectingFailure(c, List.of(HOBBIT)).getKind(), Kind.HTTP_ERROR);
                    break;
                case 2:
                    assertEquals(fetchExpectingFailure(c, List.of(HOBBIT)).getKind(), Kind.BAD_RESPONSE);
                    break;
                default:
                    assertEquals(fetchExpectingFailure(c, List.of(HOBBIT)).getKind(), Kind.HTTP_ERROR);
            }
        }
    }

    /**
     * A 503 that persists through HttpClient's 3 retries: SERVER_ERROR with status 503, "service unavailable", after
     * exactly 4 requests although the server would answer more.
     */
    @Test
    public void persistentServiceUnavailableIsServerErrorAfterFourRequests() {
        server.setDispatcher(new Dispatcher() {

            @Override
            public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse.Builder().code(503).body("maintenance").build();
            }
        });

        OpenLibraryException e = fetchExpectingFailure(client(null), List.of(HOBBIT));

        assertEquals(e.getKind(), Kind.SERVER_ERROR);
        assertEquals(e.getStatusCode(), Integer.valueOf(503));
        assertTrue(e.isServiceUnavailable());
        assertEquals(server.getRequestCount(), 4);
    }

    @Test
    public void systemPropertyChangedAfterConstructionDoesNotRedirectAnExistingClient() throws Exception {
        System.setProperty(OpenLibraryClient.BASE_URL_PROPERTY, server.url("/").toString());
        OpenLibraryClient a = new OpenLibraryClient();
        System.setProperty(OpenLibraryClient.BASE_URL_PROPERTY, "http://localhost:1/other");
        enqueueJson(F_HOBBIT_JSON);

        fAssertHobbit(a.fetchByIsbns(List.of(HOBBIT)));
        assertEquals(new OpenLibraryClient().getBaseUrl(), "http://localhost:1/other");
    }

    // ===== fetchByEditionKeys =====

    /** The first Hobbit edition (Allen &amp; Unwin, 1937), in the saved response. */
    private static final String G_HOBBIT_1937 = "OL6363476M";
    /** A 2025 HarperCollins Hobbit edition, in the saved response. */
    private static final String G_HOBBIT_2025 = "OL60901920M";
    /** Well-formed edition key that Open Library has no record for (it is left out of the response). */
    private static final String G_UNKNOWN = "OL1999999999M";

    /** {@code count} distinct clean edition keys: OL1M, OL2M, ... */
    private static List<String> gDistinctKeys(int count) {
        List<String> keys = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            keys.add("OL" + i + "M");
        }
        return keys;
    }

    /**
     * The saved response (records for the 1937 and 2025 editions) asked for the 2025 edition, an unknown key, the 1937
     * edition and the 2025 edition again. So: one GET to the Books API with "OLID:" bibkeys in input order without the
     * duplicate, every key in the result in input order, null for the unknown one, and both records mapped with the
     * same rules as the ISBN path (the 1937 record's pagination "310 p." ignored).
     */
    @Test
    public void editionKeysGoAsOlidBibkeysInOneRequestAndEveryKeyGetsAnEntry() throws Exception {
        enqueueJson(fixture("books-api-two-edition-keys.json"));

        Map<String, BookDetails> result = client(null)
                .fetchByEditionKeys(List.of(G_HOBBIT_2025, G_UNKNOWN, G_HOBBIT_1937, G_HOBBIT_2025));

        assertEquals(server.getRequestCount(), 1);
        RecordedRequest request = takeRequest();
        assertEquals(request.getMethod(), "GET");
        HttpUrl url = request.getUrl();
        assertEquals(url.encodedPath(), "/api/books");
        assertEquals(url.queryParameterValues("bibkeys"),
                List.of("OLID:" + G_HOBBIT_2025 + ",OLID:" + G_UNKNOWN + ",OLID:" + G_HOBBIT_1937));
        assertEquals(url.queryParameter("format"), "json");
        assertEquals(url.queryParameter("jscmd"), "data");

        assertEquals(new ArrayList<>(result.keySet()), List.of(G_HOBBIT_2025, G_UNKNOWN, G_HOBBIT_1937));
        assertTrue(result.containsKey(G_UNKNOWN));
        assertNull(result.get(G_UNKNOWN));
        // the 1937 edition is older than ISBNs: no ISBN-13
        assertEquals(result.get(G_HOBBIT_1937), new BookDetails("J.R.R. Tolkien", "G. Allen & Unwin", "1937", 310,
                HOBBIT_SUBJECTS, "The  hobbit, or, There and back again", ""));
        assertEquals(result.get(G_HOBBIT_2025), new BookDetails("J.R.R. Tolkien", "HarperCollins Publishers", "2025",
                384, HOBBIT_SUBJECTS, "Hobbit Deluxe", "9780063473423"));
    }

    /** One record served under an ISBN and under an edition key gives the same details: title rows match ISBN rows. */
    @Test
    public void theSameRecordGivesTheSameDetailsByIsbnAndByEditionKey() throws Exception {
        String record = "{\"authors\":[{\"name\":\" J.R.R. Tolkien \"}],\"publishers\":[{\"name\":\"HarperCollins\"}],"
                + "\"publish_date\":\"Aug 30, 2012\",\"number_of_pages\":310.0,\"pagination\":\"x\","
                + "\"subjects\":[{\"name\":\"Fantasy\"},{\"name\":\" \"},{\"name\":\"eagles\"}]}";
        enqueueJson("{\"ISBN:" + HOBBIT + "\":" + record + "}");
        enqueueJson("{\"OLID:" + G_HOBBIT_1937 + "\":" + record + "}");
        OpenLibraryClient client = client(null);

        BookDetails byIsbn = client.fetchByIsbns(List.of(HOBBIT)).get(HOBBIT);
        BookDetails byEditionKey = client.fetchByEditionKeys(List.of(G_HOBBIT_1937)).get(G_HOBBIT_1937);

        assertEquals(byEditionKey, byIsbn);
        assertEquals(byEditionKey, new BookDetails("J.R.R. Tolkien", "HarperCollins", "2012", 310,
                List.of("Fantasy", "eagles")));
    }

    /** A record under a key that was not asked for (here: the ISBN form) does not count for an edition key. */
    @Test
    public void onlyTheOlidRecordCountsForAnEditionKey() throws Exception {
        enqueueJson("{\"ISBN:" + G_HOBBIT_1937 + "\":{\"authors\":[{\"name\":\"Wrong Key\"}]},"
                + "\"OLID:" + G_UNKNOWN + "\":{}}");

        Map<String, BookDetails> result = client(null).fetchByEditionKeys(List.of(G_HOBBIT_1937, G_UNKNOWN));

        assertNull(result.get(G_HOBBIT_1937));
        assertNotNull(result.get(G_UNKNOWN), "a JSON object with no usable field is still a found record");
    }

    @Test
    public void emptyListOfEditionKeysGivesAnEmptyUnmodifiableMapAndSendsNoRequest() throws Exception {
        Map<String, BookDetails> result = client(null).fetchByEditionKeys(List.of());

        assertTrue(result.isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> result.put(G_HOBBIT_1937, null));
        assertEquals(server.getRequestCount(), 0);
    }

    @Test
    public void editionKeyResultIsUnmodifiable() throws Exception {
        enqueueJson(fixture("books-api-two-edition-keys.json"));

        Map<String, BookDetails> result = client(null).fetchByEditionKeys(List.of(G_HOBBIT_1937, G_UNKNOWN));

        assertThrows(UnsupportedOperationException.class, () -> result.put("OL1M", null));
        assertThrows(UnsupportedOperationException.class, () -> result.remove(G_HOBBIT_1937));
        assertThrows(UnsupportedOperationException.class, () -> result.clear());
    }

    /** A full batch of 50 distinct keys, the shortest key there can be and a long one, is one request. */
    @Test
    public void aFullBatchOfFiftyEditionKeysIsOneRequest() throws Exception {
        List<String> keys = gDistinctKeys(48);
        keys.add("OL12345678901234567890M");
        keys.add(G_HOBBIT_1937);
        enqueueJson("{}");

        Map<String, BookDetails> result = client(null).fetchByEditionKeys(keys);

        assertEquals(server.getRequestCount(), 1);
        assertEquals(new ArrayList<>(result.keySet()), keys);
        assertTrue(takeRequest().getUrl().queryParameter("bibkeys").startsWith("OLID:OL1M,OLID:OL2M,"));
    }

    @DataProvider(name = "gBadKeyLists")
    public Object[][] gBadKeyLists() {
        List<String> fiftyAndARepeat = gDistinctKeys(50);
        fiftyAndARepeat.add("OL1M");
        return new Object[][] {
                { "null list", null },
                { "null after a clean key", Arrays.asList(G_HOBBIT_1937, null) },
                { "51 distinct keys", gDistinctKeys(51) },
                { "51 copies of one key", Collections.nCopies(51, G_HOBBIT_1937) },
                { "50 distinct keys and a repeat of the first", fiftyAndARepeat },
        };
    }

    @Test(dataProvider = "gBadKeyLists")
    public void rejectsABadListOfEditionKeysWithoutSendingARequest(String what, List<String> keys) {
        enqueueJson("{}"); // only used if a request is sent by mistake

        assertThrows(what, IllegalArgumentException.class, () -> client(null).fetchByEditionKeys(keys));
        assertEquals(server.getRequestCount(), 0, what);
    }

    @DataProvider(name = "gUncleanKeys")
    public Object[][] gUncleanKeys() {
        return new Object[][] {
                // empty, blank, parts missing
                { "" }, { " " }, { "OL" }, { "OLM" }, { "OL123" }, { "123M" }, { "L123M" },
                // lowercase letters
                { "ol123m" }, { "OL123m" }, { "ol123M" },
                // other kinds of Open Library key: a work, an author
                { "OL27482W" }, { "OL26320A" },
                // the path prefix the Search API puts in front, and the bibkey prefix
                { "/books/OL123M" }, { "OLID:OL123M" },
                // spaces around or inside, a newline after
                { " OL123M" }, { "OL123M " }, { "OL12 3M" }, { "OL123M\n" },
                // extra letters
                { "OL123MM" }, { "OLL123M" },
                // digits that are not ASCII: Arabic-Indic, full-width
                { "OL١٢٣M" }, { "OL１２３M" },
                // an ISBN
                { HOBBIT },
                // two keys joined by a comma, which would smuggle a second bibkey into the request
                { "OL1M,OL2M" },
        };
    }

    @Test(dataProvider = "gUncleanKeys")
    public void rejectsAnUncleanEditionKeyAloneOrAfterACleanOneWithoutSendingARequest(String unclean) {
        enqueueJson("{}"); // only used if a request is sent by mistake
        OpenLibraryClient client = client(null);

        assertThrows(IllegalArgumentException.class, () -> client.fetchByEditionKeys(List.of(unclean)));
        assertThrows(IllegalArgumentException.class, () -> client.fetchByEditionKeys(List.of(G_HOBBIT_1937, unclean)));
        assertEquals(server.getRequestCount(), 0);
    }

    @DataProvider(name = "gFailures")
    public Object[][] gFailures() {
        return new Object[][] {
                // status, body, kind
                { 404, "nope", Kind.HTTP_ERROR },
                { 500, "boom", Kind.SERVER_ERROR },
                { 200, "<html>maintenance</html>", Kind.BAD_RESPONSE },
                { 200, "{\"OLID:" + G_HOBBIT_1937 + "\": []}", Kind.BAD_RESPONSE },
        };
    }

    /** Failures are classified as for ISBNs, and name the request: its URL with the OLID bibkeys, and its size. */
    @Test(dataProvider = "gFailures")
    public void editionKeyFailuresAreClassifiedLikeIsbnFailures(int status, String body, Kind kind) throws Exception {
        for (int i = 0; i < 4; i++) {
            enqueueStatus(status, body);
        }

        OpenLibraryException e = expectThrows(OpenLibraryException.class,
                () -> client(E_CONTACT).fetchByEditionKeys(List.of(G_HOBBIT_1937, G_HOBBIT_2025, G_HOBBIT_1937)));

        assertEquals(e.getKind(), kind);
        assertEquals(e.getStatusCode(), Integer.valueOf(status));
        assertEquals(e.getBatchSize(), 2);
        assertEquals(e.getResponseSnippet(), body);
        HttpUrl reported = HttpUrl.parse(e.getUrl());
        assertNotNull(reported, e.getUrl());
        assertEquals(reported.encodedPath(), "/api/books");
        assertEquals(reported.queryParameter("bibkeys"), "OLID:" + G_HOBBIT_1937 + ",OLID:" + G_HOBBIT_2025);
        assertEquals(server.getRequestCount(), 1);
    }

    /** A 429 that persists through the 3 retries is RATE_LIMITED, after 4 requests. */
    @Test
    public void persistentRateLimitOnEditionKeysIsRateLimited() throws Exception {
        for (int i = 0; i < 4; i++) {
            enqueueStatus(429, "slow down");
        }

        OpenLibraryException e = expectThrows(OpenLibraryException.class,
                () -> client(null).fetchByEditionKeys(List.of(G_HOBBIT_1937)));

        assertEquals(e.getKind(), Kind.RATE_LIMITED);
        assertEquals(server.getRequestCount(), 4);
    }

    @Test
    public void interruptBeforeAnEditionKeyCallSendsNothingAndKeepsTheFlag() throws Exception {
        enqueueJson(fixture("books-api-two-edition-keys.json"));
        OpenLibraryClient client = client(null);

        Thread.currentThread().interrupt();
        OpenLibraryException e;
        boolean flagAfter;
        try {
            e = expectThrows(OpenLibraryException.class, () -> client.fetchByEditionKeys(List.of(G_HOBBIT_1937)));
            flagAfter = Thread.currentThread().isInterrupted();
        } finally {
            Thread.interrupted();
        }

        assertEquals(e.getKind(), Kind.INTERRUPTED);
        assertTrue(flagAfter, "the interrupt flag must still be set");
        assertEquals(server.getRequestCount(), 0);
    }

    // ===== searchByTitle =====

    /** The fields every search asks for, in this order. */
    private static final String H_FIELDS = "key,title,author_name,first_publish_year,edition_count,readinglog_count,"
            + "editions,editions.key,editions.publish_date,editions.publisher,editions.language";

    private static final List<String> H_TOLKIEN = List.of("J.R.R. Tolkien");
    private static final List<String> H_DIXON_DEMING_TOLKIEN = List.of("Charles Dixon", "Sean Deming",
            "J.R.R. Tolkien");
    private static final String H_COLLECTION = "The Hobbit & The Lord of the Rings [collection/set]";

    /** A search result that is a work with only the given edition: everything else unknown. */
    private static String hWork(String workKey, String editionJson) {
        return "{\"key\":\"/works/" + workKey + "\",\"editions\":{\"numFound\":1,\"docs\":[" + editionJson + "]}}";
    }

    /** A Search API response with the given results. */
    private static String hResponse(String... works) {
        return "{\"numFound\":" + works.length + ",\"docs\":[" + String.join(",", works) + "]}";
    }

    /** Serves the body and searches for The Hobbit with the given preference and language, limit 3. */
    private List<BookCandidate> hSearch(String body, EditionPreference preference, String language) throws Exception {
        enqueueJson(body);
        return client(null).searchByTitle("The Hobbit", preference, language, 3);
    }

    @DataProvider(name = "hPreferencesAndLanguages")
    public Object[][] hPreferencesAndLanguages() {
        return new Object[][] {
                // preference, language code passed, editions.sort sent, language sent (null: none)
                { EditionPreference.BEST_MATCH, null, null, null },
                { EditionPreference.BEST_MATCH, "eng", null, "eng" },
                { EditionPreference.BEST_MATCH, "chi", null, "chi" },
                { EditionPreference.NEWEST, null, "new", null },
                { EditionPreference.NEWEST, "spa", "new", "spa" },
                { EditionPreference.OLDEST, "eng", "old", "eng" },
                // blank means any language, like null
                { EditionPreference.OLDEST, "", "old", null },
                { EditionPreference.NEWEST, " \t", "new", null },
        };
    }

    /**
     * One GET to /search.json with exactly: the title, the fields list, editions.sort for NEWEST and OLDEST only,
     * language only when one is given, and the limit.
     */
    @Test(dataProvider = "hPreferencesAndLanguages")
    public void searchSendsTheTitleFieldsSortLanguageAndLimit(EditionPreference preference, String language,
            String expectedSort, String expectedLanguage) throws Exception {
        enqueueJson(fixture("search-no-match.json"));

        client(null).searchByTitle("The Hobbit", preference, language, 7);

        assertEquals(server.getRequestCount(), 1);
        RecordedRequest request = takeRequest();
        assertEquals(request.getMethod(), "GET");
        HttpUrl url = request.getUrl();
        assertEquals(url.encodedPath(), "/search.json");
        assertEquals(url.queryParameterValues("title"), List.of("The Hobbit"));
        assertEquals(url.queryParameterValues("fields"), List.of(H_FIELDS));
        assertEquals(url.queryParameterValues("limit"), List.of("7"));
        assertEquals(url.queryParameterValues("editions.sort"),
                expectedSort == null ? List.of() : List.of(expectedSort));
        assertEquals(url.queryParameterValues("language"),
                expectedLanguage == null ? List.of() : List.of(expectedLanguage));
        Set<String> expectedNames = new HashSet<>(List.of("title", "fields", "limit"));
        if (expectedSort != null) {
            expectedNames.add("editions.sort");
        }
        if (expectedLanguage != null) {
            expectedNames.add("language");
        }
        assertEquals(url.queryParameterNames(), expectedNames);
    }

    @Test
    public void searchFieldsAreTheOnesTheClientParses() {
        assertEquals(OpenLibraryClient.SEARCH_FIELDS, H_FIELDS);
    }

    @DataProvider(name = "hTitles")
    public Object[][] hTitles() {
        return new Object[][] {
                // title passed, title Open Library must see
                { "Romeo & Juliet", "Romeo & Juliet" },
                { "1+1=2", "1+1=2" },
                { "C++ Primer #3", "C++ Primer #3" },
                { "50% off/sale?", "50% off/sale?" },
                { "Cien años de soledad", "Cien años de soledad" },
                { "百年孤独", "百年孤独" },
                // something that looks like more parameters stays inside the title
                { "x&limit=999&language=spa", "x&limit=999&language=spa" },
                // spaces at both ends (also no-break spaces and a tab) are ignored, inner spaces kept
                { "  The  Hobbit \u00A0\t", "The  Hobbit" },
        };
    }

    /** The title is URL-encoded: Open Library sees exactly the given text, trimmed, and only one limit. */
    @Test(dataProvider = "hTitles")
    public void titleIsSentExactlyAsOneParameter(String title, String expectedTitle) throws Exception {
        enqueueJson(fixture("search-no-match.json"));

        client(null).searchByTitle(title, EditionPreference.BEST_MATCH, null, 5);

        HttpUrl url = takeRequest().getUrl();
        assertEquals(url.queryParameterValues("title"), List.of(expectedTitle));
        assertEquals(url.queryParameterValues("limit"), List.of("5"));
        assertEquals(url.queryParameterValues("language"), List.of());
    }

    /** The saved best-match response: three works, each with Open Library's own pick of edition, in relevance order. */
    @Test
    public void bestMatchResponseGivesEveryWorkWithItsEditionInOrder() throws Exception {
        List<BookCandidate> result = hSearch(fixture("search-the-hobbit-best-match.json"),
                EditionPreference.BEST_MATCH, null);

        assertEquals(result, List.of(
                new BookCandidate("OL27482W", "The Hobbit", H_TOLKIEN, 1937, 482, 5405, "OL51709286M", "1984",
                        "Houghton Mifflin Company", "eng"),
                new BookCandidate("OL219602W", "The Hobbit", H_DIXON_DEMING_TOLKIEN, 1990, 10, 150, "OL22039557M",
                        "2001", "Ballantine Books", "eng"),
                new BookCandidate("OL14926019W", H_COLLECTION, H_TOLKIEN, 1979, 27, 99, "OL10236416M",
                        "1997 November 3", "HarperCollins Publishers Ltd", "eng")));
    }

    /**
     * The saved newest-edition response without a language: the same works, newer editions, two of them in Spanish (why
     * the language restriction exists, design decision 14).
     */
    @Test
    public void newestResponseGivesTheNewestEditionsWhateverTheirLanguage() throws Exception {
        List<BookCandidate> result = hSearch(fixture("search-the-hobbit-newest.json"), EditionPreference.NEWEST,
                null);

        assertEquals(result, List.of(
                new BookCandidate("OL27482W", "The Hobbit", H_TOLKIEN, 1937, 482, 5405, "OL60901920M", "2025",
                        "HarperCollins Publishers", "eng"),
                new BookCandidate("OL219602W", "The Hobbit", H_DIXON_DEMING_TOLKIEN, 1990, 10, 150, "OL25433562M",
                        "2012", "Norma", "spa"),
                new BookCandidate("OL14926019W", H_COLLECTION, H_TOLKIEN, 1979, 27, 99, "OL44295037M", "2022",
                        "Editorial Planeta, S. A.", "spa")));
    }

    /** The saved oldest-English-edition response: the 1937 first edition, and English editions only. */
    @Test
    public void oldestEnglishResponseGivesTheOldestEnglishEditions() throws Exception {
        List<BookCandidate> result = hSearch(fixture("search-the-hobbit-oldest-eng.json"), EditionPreference.OLDEST,
                "eng");

        assertEquals(result, List.of(
                new BookCandidate("OL27482W", "The Hobbit", H_TOLKIEN, 1937, 482, 5405, "OL6363476M", "1937",
                        "G. Allen & Unwin", "eng"),
                new BookCandidate("OL219602W", "The Hobbit", H_DIXON_DEMING_TOLKIEN, 1990, 10, 150, "OL20943475M",
                        "1990", "Unwin Paperbacks", "eng"),
                new BookCandidate("OL14926019W", H_COLLECTION, H_TOLKIEN, 1979, 27, 99, "OL7465910M",
                        "September 19, 1979", "Houghton Mifflin", "eng")));
    }

    /**
     * The saved Dracula response has messy author lists: 30 names with repeats and a trailing space, and the same name
     * twice. Names are trimmed and kept in Open Library's order, repeats included.
     */
    @Test
    public void authorNamesAreTrimmedAndKeptInOrderWithRepeats() throws Exception {
        enqueueJson(fixture("search-dracula-newest-eng.json"));

        List<BookCandidate> result = client(null).searchByTitle("Dracula", EditionPreference.NEWEST, "eng", 3);

        assertEquals(result.size(), 3);
        assertEquals(result.get(0), new BookCandidate("OL85892W", "Dracula", List.of("Bram Stoker"), 1897, 1920,
                3036, "OL62698499M", "January 26, 2026", "Unknown Publisher", "eng"));
        List<String> omnibusAuthors = result.get(1).getAuthorNames();
        assertEquals(omnibusAuthors.size(), 30);
        assertEquals(omnibusAuthors.get(0), "Bram Stoker");
        assertEquals(omnibusAuthors.get(6), "Bram Stoker");
        assertEquals(omnibusAuthors.get(29), "Bram Stoker", "the trailing space is trimmed");
        assertEquals(result.get(1).getEditionKey(), "OL60941630M");
        assertEquals(result.get(2).getAuthorNames(), List.of("Bram Stoker", "Bram Stoker", "Bram Bram Stoker"));
    }

    /** No match: an empty, unmodifiable list. */
    @Test
    public void noMatchGivesAnEmptyUnmodifiableList() throws Exception {
        List<BookCandidate> result = hSearch(fixture("search-no-match.json"), EditionPreference.BEST_MATCH, null);

        assertTrue(result.isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> result.add(null));
    }

    @Test
    public void searchResultIsUnmodifiable() throws Exception {
        List<BookCandidate> result = hSearch(fixture("search-the-hobbit-best-match.json"),
                EditionPreference.BEST_MATCH, null);

        assertThrows(UnsupportedOperationException.class, () -> result.remove(0));
        assertThrows(UnsupportedOperationException.class, () -> result.clear());
    }

    /** The title path end to end: pick the oldest English edition, then fetch its details by edition key. */
    @Test
    public void theChosenEditionsKeyFetchesItsDetails() throws Exception {
        enqueueJson(fixture("search-the-hobbit-oldest-eng.json"));
        enqueueJson(fixture("books-api-two-edition-keys.json"));
        OpenLibraryClient client = client(null);

        BookCandidate first = client.searchByTitle("The Hobbit", EditionPreference.OLDEST, "eng", 3).get(0);
        BookDetails details = client.fetchByEditionKeys(List.of(first.getEditionKey())).get(first.getEditionKey());

        assertEquals(details, new BookDetails("J.R.R. Tolkien", "G. Allen & Unwin", "1937", 310, HOBBIT_SUBJECTS,
                "The  hobbit, or, There and back again", ""));
    }

    @DataProvider(name = "hWorksWithoutAUsableEdition")
    public Object[][] hWorksWithoutAUsableEdition() {
        return new Object[][] {
                { "{\"key\":\"/works/OL9W\",\"title\":\"No editions field\"}" },
                { "{\"key\":\"/works/OL9W\",\"editions\":null}" },
                { "{\"key\":\"/works/OL9W\",\"editions\":[{\"key\":\"/books/OL9M\"}]}" }, // an array, not an object
                { "{\"key\":\"/works/OL9W\",\"editions\":{\"numFound\":0}}" }, // no docs
                { "{\"key\":\"/works/OL9W\",\"editions\":{\"docs\":{}}}" }, // docs not an array
                { hWork("OL9W", "") }, // docs empty
                { hWork("OL9W", "\"/books/OL9M\"") }, // an edition that is not an object
                { hWork("OL9W", "{\"publisher\":[\"No Key\"]}") },
                { hWork("OL9W", "{\"key\":null}") },
                { hWork("OL9W", "{\"key\":\"\"}") },
                { hWork("OL9W", "{\"key\":\"   \"}") },
                { hWork("OL9W", "{\"key\":9}") },
                { hWork("OL9W", "{\"key\":\"/works/OL9W\"}") }, // a work key
                { hWork("OL9W", "{\"key\":\"/books/ol9m\"}") },
                { hWork("OL9W", "{\"key\":\"/books/OL9\"}") },
                { hWork("OL9W", "{\"key\":\"/authors/OL9M\"}") },
                { hWork("OL9W", "{\"key\":\"/books/OL9M/extra\"}") },
        };
    }

    /**
     * A work with no edition that fetchByEditionKeys would accept is left out; the works around it are kept, in order.
     */
    @Test(dataProvider = "hWorksWithoutAUsableEdition")
    public void aWorkWithoutAUsableEditionIsLeftOut(String work) throws Exception {
        String before = hWork("OL1W", "{\"key\":\"/books/OL1M\"}");
        String after = hWork("OL2W", "{\"key\":\"/books/OL2M\"}");

        List<BookCandidate> result = hSearch(hResponse(before, work, after), EditionPreference.BEST_MATCH, null);

        assertEquals(result.size(), 2, work);
        assertEquals(result.get(0).getEditionKey(), "OL1M");
        assertEquals(result.get(1).getEditionKey(), "OL2M");
        assertEquals(result.get(1).getWorkKey(), "OL2W");
    }

    /** When the first edition listed has no usable key, the next one is used. */
    @Test
    public void theFirstEditionWithAUsableKeyIsUsed() throws Exception {
        String work = "{\"key\":\"/works/OL3W\",\"editions\":{\"docs\":[{\"key\":\"\"},"
                + "{\"key\":\"/books/OL3M\",\"publisher\":[\"Second\"]},{\"key\":\"/books/OL4M\"}]}}";

        List<BookCandidate> result = hSearch(hResponse(work), EditionPreference.NEWEST, null);

        assertEquals(result.size(), 1);
        assertEquals(result.get(0).getEditionKey(), "OL3M");
        assertEquals(result.get(0).getEditionPublisher(), "Second");
    }

    /** A work with nothing but an edition key: empty texts, no authors, null numbers. */
    @Test
    public void aWorkWithOnlyAnEditionKeyHasEverythingElseUnknown() throws Exception {
        String work = "{\"editions\":{\"docs\":[{\"key\":\"/books/OL5M\"}]}}";

        List<BookCandidate> result = hSearch(hResponse(work), EditionPreference.BEST_MATCH, null);

        assertEquals(result, List.of(new BookCandidate("", "", List.of(), null, null, null, "OL5M", "", "", "")));
    }

    /**
     * Fields of an unexpected type or value are treated as unknown, never guessed: a numeric title, a year written as
     * text, a negative and a huge count, nulls and blank entries. Whole numbers written as decimals are accepted, and
     * so are keys without their path prefix and an edition value given as a plain string instead of a list.
     */
    @Test
    public void oddFieldsAreUnknownAndWholeDecimalsAndPlainStringsAreAccepted() throws Exception {
        String odd = "{\"key\":42,\"title\":42,\"author_name\":[null,\" \",\"\\u00A0\",42,\"  Ann  \"],"
                + "\"first_publish_year\":\"1937\",\"edition_count\":-5,\"readinglog_count\":1e20,"
                + "\"editions\":{\"docs\":[{\"key\":\"/books/OL6M\",\"publish_date\":[\"\",\" 2001 \"],"
                + "\"publisher\":[null,\"\\u00A0Ballantine \"],\"language\":[]}]}}";
        String plain = "{\"key\":\"OL7W\",\"title\":\" \\u00A0Dracula\\t\",\"first_publish_year\":1897.0,"
                + "\"edition_count\":12.0,\"readinglog_count\":0,"
                + "\"editions\":{\"docs\":[{\"key\":\" OL7M \",\"publish_date\":\"May 2001\","
                + "\"publisher\":\"Penguin\",\"language\":\"eng\"}]}}";

        List<BookCandidate> result = hSearch(hResponse(odd, plain), EditionPreference.BEST_MATCH, null);

        assertEquals(result, List.of(
                new BookCandidate("", "", List.of("Ann"), null, null, null, "OL6M", "2001", "Ballantine", ""),
                new BookCandidate("OL7W", "Dracula", List.of(), 1897, 12, 0, "OL7M", "May 2001", "Penguin", "eng")));
    }

    @DataProvider(name = "hFailures")
    public Object[][] hFailures() {
        return new Object[][] {
                // status, body, kind, requests sent (429 and 503 are retried 3 times)
                { 404, "nope", Kind.HTTP_ERROR, 1 },
                { 400, "bad query", Kind.HTTP_ERROR, 1 },
                { 500, "boom", Kind.SERVER_ERROR, 1 },
                { 503, "down", Kind.SERVER_ERROR, 4 },
                { 429, "slow down", Kind.RATE_LIMITED, 4 },
                // 2xx bodies that are not a Search API response
                { 200, "<html>maintenance</html>", Kind.BAD_RESPONSE, 1 },
                { 200, "", Kind.BAD_RESPONSE, 1 },
                { 200, "[]", Kind.BAD_RESPONSE, 1 },
                { 200, "{}", Kind.BAD_RESPONSE, 1 }, // no docs
                { 200, "{\"docs\":null}", Kind.BAD_RESPONSE, 1 },
                { 200, "{\"docs\":{}}", Kind.BAD_RESPONSE, 1 },
                { 200, "{\"docs\":\"none\"}", Kind.BAD_RESPONSE, 1 },
                { 200, "{\"docs\":[1]}", Kind.BAD_RESPONSE, 1 }, // a result that is not an object
                { 200, "{\"docs\":[{}, null]}", Kind.BAD_RESPONSE, 1 },
                { 200, "{\"docs\":[]} trailing", Kind.BAD_RESPONSE, 1 },
                { 200, "{\"docs\":[", Kind.BAD_RESPONSE, 1 },
        };
    }

    /** Failures are classified as for the Books API, with a batch size of 1 and the search URL. */
    @Test(dataProvider = "hFailures")
    public void searchFailuresAreClassifiedLikeBooksApiFailures(int status, String body, Kind kind, int requests)
            throws Exception {
        for (int i = 0; i < 4; i++) {
            enqueueStatus(status, body);
        }

        OpenLibraryException e = expectThrows(OpenLibraryException.class,
                () -> client(E_CONTACT).searchByTitle("The Hobbit", EditionPreference.NEWEST, "eng", 5));

        assertEquals(e.getKind(), kind);
        assertEquals(e.getStatusCode(), Integer.valueOf(status));
        assertEquals(e.getBatchSize(), 1);
        assertEquals(e.getResponseSnippet(), body);
        assertEquals(server.getRequestCount(), requests);
        HttpUrl reported = HttpUrl.parse(e.getUrl());
        assertNotNull(reported, e.getUrl());
        assertEquals(reported.encodedPath(), "/search.json");
        assertEquals(reported.queryParameter("title"), "The Hobbit");
        assertEquals(reported.queryParameter("editions.sort"), "new");
        assertFalse(e.getMessage().contains("secret"), e.getMessage());
    }

    @Test
    public void aSearchThatIsNotAnsweredIsConnectionFailed() throws Exception {
        OpenLibraryClient client = new OpenLibraryClient(fClosedMockServerUrl(), null, new HttpClient(0, 1, 30));

        OpenLibraryException e = expectThrows(OpenLibraryException.class,
                () -> client.searchByTitle("The Hobbit", EditionPreference.BEST_MATCH, null, 5));

        assertEquals(e.getKind(), Kind.CONNECTION_FAILED);
        assertTrue(e.isServiceUnavailable());
    }

    @Test
    public void interruptBeforeASearchSendsNothingAndKeepsTheFlag() throws Exception {
        enqueueJson(fixture("search-the-hobbit-best-match.json"));
        OpenLibraryClient client = client(null);

        Thread.currentThread().interrupt();
        OpenLibraryException e;
        boolean flagAfter;
        try {
            e = expectThrows(OpenLibraryException.class,
                    () -> client.searchByTitle("The Hobbit", EditionPreference.BEST_MATCH, null, 5));
            flagAfter = Thread.currentThread().isInterrupted();
        } finally {
            Thread.interrupted();
        }

        assertEquals(e.getKind(), Kind.INTERRUPTED);
        assertTrue(flagAfter, "the interrupt flag must still be set");
        assertEquals(server.getRequestCount(), 0);
    }

    @DataProvider(name = "hBadSearches")
    public Object[][] hBadSearches() {
        EditionPreference best = EditionPreference.BEST_MATCH;
        return new Object[][] {
                // what is wrong, title, preference, language code, limit
                { "null title", null, best, null, 5 },
                { "empty title", "", best, null, 5 },
                { "blank title", "   ", best, null, 5 },
                { "title of no-break spaces, a tab and a newline", "\u00A0\t\n", best, null, 5 },
                { "null preference", "The Hobbit", null, null, 5 },
                // language codes Open Library does not use: two letters, upper case, a full name, a region,
                // a digit, letters that are not ASCII, spaces round a code
                { "two-letter code", "The Hobbit", best, "en", 5 },
                { "upper case", "The Hobbit", best, "ENG", 5 },
                { "mixed case", "The Hobbit", best, "Eng", 5 },
                { "a name", "The Hobbit", best, "english", 5 },
                { "a region", "The Hobbit", best, "zh-CN", 5 },
                { "a digit", "The Hobbit", best, "e1g", 5 },
                { "not ASCII", "The Hobbit", best, "fré", 5 },
                { "space before", "The Hobbit", best, " eng", 5 },
                { "space after", "The Hobbit", best, "eng ", 5 },
                { "two codes", "The Hobbit", best, "eng,spa", 5 },
                // limits out of range
                { "limit 0", "The Hobbit", best, null, 0 },
                { "negative limit", "The Hobbit", best, null, -1 },
                { "limit just over the maximum", "The Hobbit", best, null, OpenLibraryClient.MAX_SEARCH_LIMIT + 1 },
                { "smallest int", "The Hobbit", best, null, Integer.MIN_VALUE },
                { "largest int", "The Hobbit", best, null, Integer.MAX_VALUE },
        };
    }

    @Test(dataProvider = "hBadSearches")
    public void rejectsABadSearchWithoutSendingARequest(String what, String title, EditionPreference preference,
            String language, int limit) throws Exception {
        enqueueJson(fixture("search-no-match.json")); // only used if a request is sent by mistake

        assertThrows(what, IllegalArgumentException.class,
                () -> client(null).searchByTitle(title, preference, language, limit));
        assertEquals(server.getRequestCount(), 0, what);
    }

    /** The smallest and largest limits are accepted. */
    @Test
    public void limitsOfOneAndOfTheMaximumAreSent() throws Exception {
        assertEquals(OpenLibraryClient.MAX_SEARCH_LIMIT, 100);
        enqueueJson(fixture("search-no-match.json"));
        enqueueJson(fixture("search-no-match.json"));
        OpenLibraryClient client = client(null);

        client.searchByTitle("The Hobbit", EditionPreference.BEST_MATCH, null, 1);
        client.searchByTitle("The Hobbit", EditionPreference.BEST_MATCH, null, 100);

        assertEquals(takeRequest().getUrl().queryParameter("limit"), "1");
        assertEquals(takeRequest().getUrl().queryParameter("limit"), "100");
    }

    // ===== caching =====

    /** A fast client pointed at the mock server (with the given path after it) that uses the given cache. */
    private OpenLibraryClient kClient(String path, OpenLibraryCache cache) {
        return new OpenLibraryClient(server.url(path).toString(), null, new HttpClient(0, 1, 30), cache);
    }

    /** Found ISBNs are kept: a second call, even from another client with the same cache, sends no request. */
    @Test
    public void aCachedIsbnIsNotFetchedAgainByAnyClientWithTheSameCache() throws Exception {
        enqueueJson(fixture("books-api-two-isbns.json"));
        OpenLibraryCache cache = new OpenLibraryCache();

        Map<String, BookDetails> first = kClient("/", cache).fetchByIsbns(List.of(HOBBIT, GATSBY));
        Map<String, BookDetails> second = kClient("/", cache).fetchByIsbns(List.of(GATSBY, HOBBIT));

        assertEquals(server.getRequestCount(), 1);
        assertEquals(new ArrayList<>(second.keySet()), List.of(GATSBY, HOBBIT), "the order of the second call");
        assertEquals(second.get(HOBBIT), first.get(HOBBIT));
        assertEquals(second.get(GATSBY), first.get(GATSBY));
        assertNotNull(second.get(HOBBIT));
        assertThrows(UnsupportedOperationException.class, () -> second.put(UNKNOWN, null));
    }

    /** "Not found" is kept too: the second call gives null again, still with an entry, and sends no request. */
    @Test
    public void notFoundIsCachedToo() throws Exception {
        enqueueJson("{}");
        enqueueJson("{}");
        OpenLibraryClient client = kClient("/", new OpenLibraryCache());

        client.fetchByIsbns(List.of(UNKNOWN));
        Map<String, BookDetails> again = client.fetchByIsbns(List.of(UNKNOWN));

        assertEquals(server.getRequestCount(), 1);
        assertTrue(again.containsKey(UNKNOWN));
        assertNull(again.get(UNKNOWN));
    }

    /**
     * A batch whose keys are partly cached asks only for the others, in input order, and still returns every key in
     * input order. Once all are cached, a batch sends nothing.
     */
    @Test
    public void aBatchWithSomeCachedKeysAsksOnlyForTheOthers() throws Exception {
        enqueueJson(fixture("books-api-two-isbns.json"));
        enqueueJson(fixture("books-api-two-isbns.json"));
        OpenLibraryClient client = kClient("/", new OpenLibraryCache());
        BookDetails hobbit = client.fetchByIsbns(List.of(HOBBIT)).get(HOBBIT);
        takeRequest();

        Map<String, BookDetails> mixed = client.fetchByIsbns(List.of(UNKNOWN, HOBBIT, GATSBY, UNKNOWN));

        assertEquals(server.getRequestCount(), 2);
        assertEquals(takeRequest().getUrl().queryParameter("bibkeys"), "ISBN:" + UNKNOWN + ",ISBN:" + GATSBY);
        assertEquals(new ArrayList<>(mixed.keySet()), List.of(UNKNOWN, HOBBIT, GATSBY));
        assertNull(mixed.get(UNKNOWN));
        assertEquals(mixed.get(HOBBIT), hobbit);
        assertEquals(mixed.get(GATSBY).getAuthor(), "F. Scott Fitzgerald");

        Map<String, BookDetails> allCached = client.fetchByIsbns(List.of(GATSBY, UNKNOWN, HOBBIT));

        assertEquals(server.getRequestCount(), 2, "everything was cached");
        assertEquals(new ArrayList<>(allCached.keySet()), List.of(GATSBY, UNKNOWN, HOBBIT));
        assertEquals(allCached.get(GATSBY), mixed.get(GATSBY));
        assertNull(allCached.get(UNKNOWN));
    }

    @Test
    public void editionKeysAreCachedLikeIsbns() throws Exception {
        enqueueJson(fixture("books-api-two-edition-keys.json"));
        enqueueJson("{}");
        OpenLibraryClient client = kClient("/", new OpenLibraryCache());
        Map<String, BookDetails> first = client.fetchByEditionKeys(List.of(G_HOBBIT_1937, G_UNKNOWN));
        takeRequest();

        Map<String, BookDetails> second = client.fetchByEditionKeys(List.of(G_UNKNOWN, G_HOBBIT_2025, G_HOBBIT_1937));

        assertEquals(server.getRequestCount(), 2);
        assertEquals(takeRequest().getUrl().queryParameter("bibkeys"), "OLID:" + G_HOBBIT_2025);
        assertEquals(new ArrayList<>(second.keySet()), List.of(G_UNKNOWN, G_HOBBIT_2025, G_HOBBIT_1937));
        assertNull(second.get(G_UNKNOWN), "not found, from the cache");
        assertNull(second.get(G_HOBBIT_2025), "not found, from the second response");
        assertEquals(second.get(G_HOBBIT_1937), first.get(G_HOBBIT_1937));
    }

    @DataProvider(name = "kFailures")
    public Object[][] kFailures() {
        return new Object[][] {
                // status, body, kind, requests one call sends (429 and 503 are retried 3 times)
                { 404, "nope", Kind.HTTP_ERROR, 1 },
                { 500, "boom", Kind.SERVER_ERROR, 1 },
                { 503, "down", Kind.SERVER_ERROR, 4 },
                { 429, "slow down", Kind.RATE_LIMITED, 4 },
                { 200, "<html>maintenance</html>", Kind.BAD_RESPONSE, 1 },
        };
    }

    /** A failed call is not cached: the next call asks again, and its answer is cached. */
    @Test(dataProvider = "kFailures")
    public void aFailedBatchIsNotCached(int status, String body, Kind kind, int requests) throws Exception {
        for (int i = 0; i < requests; i++) {
            enqueueStatus(status, body);
        }
        enqueueJson(fixture("books-api-two-isbns.json"));
        OpenLibraryClient client = kClient("/", new OpenLibraryCache());

        OpenLibraryException e = expectThrows(OpenLibraryException.class, () -> client.fetchByIsbns(List.of(HOBBIT)));
        assertEquals(e.getKind(), kind);
        assertEquals(server.getRequestCount(), requests);

        fAssertHobbit(client.fetchByIsbns(List.of(HOBBIT))); // asked again
        fAssertHobbit(client.fetchByIsbns(List.of(HOBBIT))); // now from the cache
        assertEquals(server.getRequestCount(), requests + 1);
    }

    /** A call cancelled while its request is in flight caches nothing: the next call asks again. */
    @Test(timeOut = 20000)
    public void aCancelledCallCachesNothing() throws Exception {
        server.enqueue(new MockResponse.Builder().setHeader("Content-Type", "application/json")
                .body(fixture("books-api-two-isbns.json")).headersDelay(1500, TimeUnit.MILLISECONDS).build());
        enqueueJson(fixture("books-api-two-isbns.json"));
        OpenLibraryClient client = kClient("/", new OpenLibraryCache());

        Thread interrupter = fInterruptLater(Thread.currentThread(), 300);
        OpenLibraryException e;
        try {
            e = expectThrows(OpenLibraryException.class, () -> client.fetchByIsbns(List.of(HOBBIT)));
        } finally {
            fFinishInterrupter(interrupter);
        }
        assertEquals(e.getKind(), Kind.INTERRUPTED);

        fAssertHobbit(client.fetchByIsbns(List.of(HOBBIT)));
        assertEquals(server.getRequestCount(), 2);
    }

    /** With the interrupt flag set, even a fully cached call is INTERRUPTED, as an uncached one would be. */
    @Test
    public void aCancelIsReportedEvenWhenEverythingIsCached() throws Exception {
        enqueueJson(fixture("books-api-two-isbns.json"));
        enqueueJson(fixture("search-no-match.json"));
        OpenLibraryClient client = kClient("/", new OpenLibraryCache());
        client.fetchByIsbns(List.of(HOBBIT));
        client.searchByTitle("The Hobbit", EditionPreference.BEST_MATCH, null, 5);

        Thread.currentThread().interrupt();
        OpenLibraryException byIsbn;
        OpenLibraryException bySearch;
        boolean flagAfter;
        try {
            byIsbn = expectThrows(OpenLibraryException.class, () -> client.fetchByIsbns(List.of(HOBBIT)));
            bySearch = expectThrows(OpenLibraryException.class,
                    () -> client.searchByTitle("The Hobbit", EditionPreference.BEST_MATCH, null, 5));
            flagAfter = Thread.currentThread().isInterrupted();
        } finally {
            Thread.interrupted();
        }

        assertEquals(byIsbn.getKind(), Kind.INTERRUPTED);
        assertEquals(bySearch.getKind(), Kind.INTERRUPTED);
        assertTrue(flagAfter);
        assertEquals(server.getRequestCount(), 2);
        // and once the flag is clear, the cache answers
        fAssertHobbit(client.fetchByIsbns(List.of(HOBBIT)));
        assertEquals(server.getRequestCount(), 2);
    }

    /**
     * The key includes the base URL: a client for another base URL (here another path on the same server) asks again,
     * while a base URL that only differs in its trailing slash is the same one.
     */
    @Test
    public void theCacheKeyIncludesTheBaseUrl() throws Exception {
        enqueueJson(fixture("books-api-two-isbns.json"));
        enqueueJson("{}");
        enqueueJson(fixture("search-the-hobbit-best-match.json"));
        enqueueJson(fixture("search-no-match.json"));
        OpenLibraryCache cache = new OpenLibraryCache();

        assertNotNull(kClient("/", cache).fetchByIsbns(List.of(HOBBIT)).get(HOBBIT));
        assertNull(kClient("/mirror/", cache).fetchByIsbns(List.of(HOBBIT)).get(HOBBIT), "the mirror's own answer");
        OpenLibraryClient trailingSlashes = new OpenLibraryClient(server.url("/").toString() + "//", null,
                new HttpClient(0, 1, 30), cache);
        assertNotNull(trailingSlashes.fetchByIsbns(List.of(HOBBIT)).get(HOBBIT), "the same base URL: cached");
        assertEquals(kClient("/", cache).searchByTitle("The Hobbit", EditionPreference.NEWEST, null, 3).size(), 3);
        assertEquals(kClient("/mirror", cache).searchByTitle("The Hobbit", EditionPreference.NEWEST, null, 3),
                List.of(), "the mirror's own answer");

        assertEquals(server.getRequestCount(), 4);
        assertEquals(takeRequest().getUrl().encodedPath(), "/api/books");
        assertEquals(takeRequest().getUrl().encodedPath(), "/mirror/api/books");
        assertEquals(takeRequest().getUrl().encodedPath(), "/search.json");
        assertEquals(takeRequest().getUrl().encodedPath(), "/mirror/search.json");
    }

    /**
     * A search is cached by its trimmed title, preference, language (null and blank are the same: any) and limit. A
     * search with nothing found is cached too; a found one comes back equal.
     */
    @Test
    public void searchesAreCachedByTitlePreferenceLanguageAndLimit() throws Exception {
        for (int i = 0; i < 20; i++) {
            enqueueJson(fixture("search-no-match.json"));
        }
        OpenLibraryClient client = kClient("/", new OpenLibraryCache());
        EditionPreference newest = EditionPreference.NEWEST;

        client.searchByTitle("The Hobbit", newest, "eng", 5);
        assertEquals(server.getRequestCount(), 1);
        // the same search: cached, also with spaces round the title
        assertEquals(client.searchByTitle("The Hobbit", newest, "eng", 5), List.of());
        client.searchByTitle(" The Hobbit ", newest, "eng", 5);
        assertEquals(server.getRequestCount(), 1);
        // a different part each time: asked again
        client.searchByTitle("The Hobbit", EditionPreference.OLDEST, "eng", 5);
        client.searchByTitle("The Hobbit", EditionPreference.BEST_MATCH, "eng", 5);
        client.searchByTitle("The Hobbit", newest, "spa", 5);
        client.searchByTitle("The Hobbit", newest, null, 5);
        client.searchByTitle("The Hobbit", newest, "eng", 6);
        client.searchByTitle("the hobbit", newest, "eng", 5);
        assertEquals(server.getRequestCount(), 7);
        // null and blank both mean any language
        client.searchByTitle("The Hobbit", newest, "", 5);
        client.searchByTitle("The Hobbit", newest, "  ", 5);
        assertEquals(server.getRequestCount(), 7);
    }

    @Test
    public void aFoundSearchIsCachedAndComesBackEqual() throws Exception {
        enqueueJson(fixture("search-the-hobbit-best-match.json"));
        OpenLibraryClient client = kClient("/", new OpenLibraryCache());

        List<BookCandidate> first = client.searchByTitle("The Hobbit", EditionPreference.BEST_MATCH, null, 3);
        List<BookCandidate> second = client.searchByTitle("The Hobbit", EditionPreference.BEST_MATCH, null, 3);

        assertEquals(server.getRequestCount(), 1);
        assertEquals(second, first);
        assertEquals(second.size(), 3);
        assertThrows(UnsupportedOperationException.class, () -> second.clear());
    }

    @Test
    public void aFailedSearchIsNotCached() throws Exception {
        enqueueStatus(500, "boom");
        enqueueJson(fixture("search-the-hobbit-best-match.json"));
        OpenLibraryClient client = kClient("/", new OpenLibraryCache());

        expectThrows(OpenLibraryException.class,
                () -> client.searchByTitle("The Hobbit", EditionPreference.BEST_MATCH, null, 3));
        assertEquals(client.searchByTitle("The Hobbit", EditionPreference.BEST_MATCH, null, 3).size(), 3);
        assertEquals(client.searchByTitle("The Hobbit", EditionPreference.BEST_MATCH, null, 3).size(), 3);

        assertEquals(server.getRequestCount(), 2);
    }

    /** Bad input is still rejected when the same call was answered from the cache before. */
    @Test
    public void badInputIsRejectedBeforeTheCacheIsAsked() throws Exception {
        enqueueJson("{}");
        OpenLibraryClient client = kClient("/", new OpenLibraryCache());
        client.fetchByIsbns(List.of(HOBBIT));

        assertThrows(IllegalArgumentException.class, () -> client.fetchByIsbns(Arrays.asList(HOBBIT, null)));
        assertThrows(IllegalArgumentException.class, () -> client.fetchByIsbns(Collections.nCopies(51, HOBBIT)));
        assertEquals(server.getRequestCount(), 1);
    }

    /**
     * The production constructors share the app-wide cache, so a second run (a new client) sends no request; the
     * constructor that takes an HttpClient has no cache.
     */
    @Test
    public void productionClientsShareTheAppWideCacheAndTestClientsHaveNone() throws Exception {
        OpenLibraryCache.replaceShared(new OpenLibraryCache()); // put back after the test
        System.setProperty(OpenLibraryClient.BASE_URL_PROPERTY, server.url("/").toString());
        for (int i = 0; i < 3; i++) {
            enqueueJson(fixture("books-api-two-isbns.json"));
        }

        fAssertHobbit(new OpenLibraryClient().fetchByIsbns(List.of(HOBBIT)));
        fAssertHobbit(new OpenLibraryClient().fetchByIsbns(List.of(HOBBIT)));
        fAssertHobbit(new OpenLibraryClient(server.url("/").toString(), D_CONTACT).fetchByIsbns(List.of(HOBBIT)));
        assertEquals(server.getRequestCount(), 1, "one request for three runs");

        fAssertHobbit(client(null).fetchByIsbns(List.of(HOBBIT)));
        fAssertHobbit(client(null).fetchByIsbns(List.of(HOBBIT)));
        assertEquals(server.getRequestCount(), 3, "no cache: one request per call");
    }

    @Test
    public void nullCacheIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> new OpenLibraryClient("http://example.org", null, new HttpClient(0, 1, 30), null));
    }

    // ===== one HttpClient per request rate, shared app-wide =====

    /** The gaps in ms between the sorted arrival times. */
    private static List<Long> sGaps(List<Long> arrivals) {
        List<Long> sorted = new ArrayList<>(arrivals);
        Collections.sort(sorted);
        List<Long> gaps = new ArrayList<>();
        for (int i = 1; i < sorted.size(); i++) {
            gaps.add(TimeUnit.NANOSECONDS.toMillis(sorted.get(i) - sorted.get(i - 1)));
        }
        return gaps;
    }

    /** Production clients get one HttpClient per request rate: the same one for every contact that is sent. */
    @Test
    public void productionClientsWithTheSameRateShareOneHttpClient() {
        HttpClient withContact = OpenLibraryClient.sharedHttpClient(D_CONTACT);
        HttpClient withoutContact = OpenLibraryClient.sharedHttpClient(null);

        assertSame(OpenLibraryClient.sharedHttpClient("someone.else@example.org"), withContact);
        assertSame(OpenLibraryClient.sharedHttpClient("  "), withoutContact);
        // a contact that is not sent gives the slower rate, so it shares the client without a contact
        assertSame(OpenLibraryClient.sharedHttpClient("josé@example.org"), withoutContact);
        assertNotSame(withContact, withoutContact);
    }

    /**
     * Two runs started back to back (two new clients, as two operations make them) keep the 350 ms spacing between
     * their requests. Before the HttpClient was shared, their first requests went out about 1 ms apart.
     */
    @Test(timeOut = 30000)
    public void twoProductionClientsMadeBackToBackKeepTheSpacing() throws Exception {
        List<Long> arrivals = dRecordArrivals();
        OpenLibraryClient first = new OpenLibraryClient(server.url("/").toString(), D_CONTACT);
        OpenLibraryClient second = new OpenLibraryClient(server.url("/").toString(), D_CONTACT);

        first.fetchByIsbns(List.of(GATSBY));
        second.fetchByIsbns(List.of(HOBBIT));
        first.fetchByIsbns(List.of(UNKNOWN));

        assertEquals(arrivals.size(), 3);
        for (long gap : sGaps(arrivals)) {
            assertTrue(gap >= 300, "requests of two runs only " + gap + " ms apart");
        }
    }

    /** The same with the no-argument constructor, which the operation and the search command use. */
    @Test(timeOut = 30000)
    public void twoNoArgumentClientsMadeBackToBackKeepTheSpacing() throws Exception {
        System.setProperty(OpenLibraryClient.BASE_URL_PROPERTY, server.url("/").toString());
        PreferenceStore preferences = ProjectManager.singleton.getPreferenceStore();
        Object contactBefore = preferences.get(OpenLibraryClient.CONTACT_PREFERENCE);
        List<Long> arrivals = dRecordArrivals();
        try {
            preferences.put(OpenLibraryClient.CONTACT_PREFERENCE, D_CONTACT);
            OpenLibraryClient firstRun = new OpenLibraryClient();
            OpenLibraryClient secondRun = new OpenLibraryClient();

            firstRun.fetchByIsbns(List.of(GATSBY));
            secondRun.fetchByIsbns(List.of(HOBBIT));
        } finally {
            preferences.put(OpenLibraryClient.CONTACT_PREFERENCE, contactBefore); // null removes it
        }

        assertEquals(arrivals.size(), 2);
        long gap = sGaps(arrivals).get(0);
        assertTrue(gap >= 300, "requests of two runs only " + gap + " ms apart");
    }

    /** Two threads, each with its own production client, sending at the same time still keep the spacing. */
    @Test(timeOut = 30000)
    public void twoThreadsWithProductionClientsKeepTheSpacing() throws Exception {
        List<Long> arrivals = dRecordArrivals();
        String url = server.url("/").toString();
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Object>> done = new ArrayList<>();
            for (String isbn : List.of(GATSBY, HOBBIT)) {
                done.add(pool.submit(() -> {
                    OpenLibraryClient client = new OpenLibraryClient(url, D_CONTACT);
                    go.await();
                    client.fetchByIsbns(List.of(isbn));
                    client.fetchByIsbns(List.of(UNKNOWN));
                    return null;
                }));
            }
            go.countDown();
            for (Future<Object> f : done) {
                f.get(20, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertEquals(arrivals.size(), 4);
        for (long gap : sGaps(arrivals)) {
            assertTrue(gap >= 300, "requests from two threads only " + gap + " ms apart");
        }
    }

}
