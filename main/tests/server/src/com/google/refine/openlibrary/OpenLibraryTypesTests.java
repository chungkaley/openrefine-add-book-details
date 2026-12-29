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

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotEquals;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertSame;
import static org.testng.Assert.assertThrows;
import static org.testng.Assert.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import com.google.refine.openlibrary.OpenLibraryException.Kind;

/** Tests for the value types shared with the operation and the title picker. */
public class OpenLibraryTypesTests {

    // ===== value types =====

    @Test
    public void bookDetailsKeepsGivenValuesInAnUnmodifiableCopy() {
        List<String> subjects = new ArrayList<>(List.of("Fantasy", "eagles"));
        BookDetails details = new BookDetails("J.R.R. Tolkien", "HarperCollins", "2009", 310, subjects);
        // the caller changes its own list afterwards: one more entry, then a replaced entry
        subjects.add("Changed later");
        subjects.set(0, "changed");

        assertEquals(details.getAuthor(), "J.R.R. Tolkien");
        assertEquals(details.getPublisher(), "HarperCollins");
        assertEquals(details.getYearPublished(), "2009");
        assertEquals(details.getPageCount(), Integer.valueOf(310));
        assertEquals(details.getSubjects(), List.of("Fantasy", "eagles"));
        assertTrue(details.toString().contains("J.R.R. Tolkien"), details.toString());

        assertThrows(UnsupportedOperationException.class, () -> details.getSubjects().add("x"));
        assertThrows(UnsupportedOperationException.class, () -> details.getSubjects().remove(0));
        assertThrows(UnsupportedOperationException.class, () -> details.getSubjects().clear());
        assertEquals(details.getSubjects(), List.of("Fantasy", "eagles"));
    }

    @Test
    public void bookDetailsNullArgumentsBecomeDefaults() {
        BookDetails details = new BookDetails(null, null, null, null, null, null, null);
        BookDetails defaults = new BookDetails("", "", "", null, List.of(), "", "");

        assertEquals(details.getAuthor(), "");
        assertEquals(details.getPublisher(), "");
        assertEquals(details.getYearPublished(), "");
        assertNull(details.getPageCount());
        assertEquals(details.getSubjects(), List.of());
        assertEquals(details.getTitle(), "");
        assertEquals(details.getIsbn13(), "");
        assertEquals(details, defaults);
        assertEquals(details.hashCode(), defaults.hashCode());
    }

    @Test
    public void bookDetailsKeepsTitleAndIsbn13() {
        BookDetails details = new BookDetails("J.R.R. Tolkien", "HarperCollins", "2009", 310, List.of("Fantasy"),
                "The Hobbit", "9780261102217");

        assertEquals(details.getTitle(), "The Hobbit");
        assertEquals(details.getIsbn13(), "9780261102217");
        assertTrue(details.toString().contains("The Hobbit"), details.toString());
        assertTrue(details.toString().contains("9780261102217"), details.toString());
    }

    /** The five-argument constructor, used where only the five original fields matter, has no title or ISBN-13. */
    @Test
    public void bookDetailsWithoutTitleOrIsbn13() {
        BookDetails details = new BookDetails("A", "P", "1999", 12, List.of("s1"));

        assertEquals(details.getTitle(), "");
        assertEquals(details.getIsbn13(), "");
        assertEquals(details, new BookDetails("A", "P", "1999", 12, List.of("s1"), null, null));
    }

    @Test
    public void bookDetailsWithEqualValuesAreEqual() {
        BookDetails details = new BookDetails("J.R.R. Tolkien", "HarperCollins", "2009", 310,
                new ArrayList<>(List.of("Fantasy", "eagles")));
        BookDetails same = new BookDetails("J.R.R. Tolkien", "HarperCollins", "2009", 310, List.of("Fantasy", "eagles"));

        assertEquals(details, same);
        assertEquals(details.hashCode(), same.hashCode());
        assertTrue(details.equals(details));
        assertFalse(details.equals(null));
        // other types, including the author's text and the subjects list themselves
        assertFalse(details.equals("J.R.R. Tolkien"));
        assertFalse(details.equals(new Object()));
        assertFalse(details.equals(List.of("Fantasy", "eagles")));
    }

    @DataProvider(name = "bookDetailsDifferingInOneField")
    public Object[][] bookDetailsDifferingInOneField() {
        BookDetails base = new BookDetails("A", "P", "1999", 12, List.of("s1", "s2"));
        return new Object[][] {
                { "author", base, new BookDetails("B", "P", "1999", 12, List.of("s1", "s2")) },
                { "publisher", base, new BookDetails("A", "Q", "1999", 12, List.of("s1", "s2")) },
                { "year", base, new BookDetails("A", "P", "2000", 12, List.of("s1", "s2")) },
                { "page count", base, new BookDetails("A", "P", "1999", 13, List.of("s1", "s2")) },
                { "page count unknown", base, new BookDetails("A", "P", "1999", null, List.of("s1", "s2")) },
                { "unknown page count is not 0", new BookDetails("A", "P", "1999", null, null),
                        new BookDetails("A", "P", "1999", 0, null) },
                { "one subject differs", base, new BookDetails("A", "P", "1999", 12, List.of("s3", "s2")) },
                { "subjects in another order", base, new BookDetails("A", "P", "1999", 12, List.of("s2", "s1")) },
                // checked both ways, so this is also "one subject more"
                { "one subject fewer", base, new BookDetails("A", "P", "1999", 12, List.of("s1")) },
                { "no subjects", base, new BookDetails("A", "P", "1999", 12, List.of()) },
                { "title", base, new BookDetails("A", "P", "1999", 12, List.of("s1", "s2"), "T", "") },
                { "ISBN-13", base, new BookDetails("A", "P", "1999", 12, List.of("s1", "s2"), "", "9780306406157") },
                { "title and ISBN-13 swapped", new BookDetails("A", "P", "1999", 12, null, "x", "y"),
                        new BookDetails("A", "P", "1999", 12, null, "y", "x") },
        };
    }

    @Test(dataProvider = "bookDetailsDifferingInOneField")
    public void bookDetailsDifferingInOneFieldAreNotEqual(String difference, BookDetails a, BookDetails b) {
        assertFalse(a.equals(b), difference);
        assertFalse(b.equals(a), difference);
    }

    @Test
    public void bookCandidateKeepsGivenValuesInAnUnmodifiableCopy() {
        List<String> authors = new ArrayList<>(List.of("A1", "A2"));
        BookCandidate candidate = new BookCandidate("/works/OL1W", "Title", authors, 1937, 12, 345, "OL2M", "Sep 1937",
                "Pub", "eng");
        // the caller changes its own list afterwards: one more entry, a replaced entry, then emptied
        authors.add("A3");
        authors.set(0, "changed");
        authors.clear();

        assertEquals(candidate.getWorkKey(), "/works/OL1W");
        assertEquals(candidate.getTitle(), "Title");
        assertEquals(candidate.getAuthorNames(), List.of("A1", "A2"));
        assertEquals(candidate.getFirstPublishYear(), Integer.valueOf(1937));
        assertEquals(candidate.getEditionCount(), Integer.valueOf(12));
        assertEquals(candidate.getReaderCount(), Integer.valueOf(345));
        assertEquals(candidate.getEditionKey(), "OL2M");
        // free text, kept as written
        assertEquals(candidate.getEditionPublishDate(), "Sep 1937");
        assertEquals(candidate.getEditionPublisher(), "Pub");
        assertEquals(candidate.getEditionLanguage(), "eng");

        assertThrows(UnsupportedOperationException.class, () -> candidate.getAuthorNames().add("x"));
        assertEquals(candidate.getAuthorNames(), List.of("A1", "A2"));
        assertEquals(candidate, new BookCandidate("/works/OL1W", "Title", List.of("A1", "A2"), 1937, 12, 345, "OL2M",
                "Sep 1937", "Pub", "eng"));
    }

    @DataProvider(name = "unknownAuthorNames")
    public Object[][] unknownAuthorNames() {
        return new Object[][] { { null }, { List.of() } };
    }

    @Test(dataProvider = "unknownAuthorNames")
    public void bookCandidateUnknownTextBecomesEmptyAndUnknownNumbersStayNull(List<String> authorNames) {
        BookCandidate candidate = new BookCandidate(null, null, authorNames, null, null, null, "OL51711263M", null, null,
                null);

        assertEquals(candidate.getWorkKey(), "");
        assertEquals(candidate.getTitle(), "");
        assertEquals(candidate.getAuthorNames(), List.of());
        assertNull(candidate.getFirstPublishYear());
        assertNull(candidate.getEditionCount());
        assertNull(candidate.getReaderCount());
        assertEquals(candidate.getEditionKey(), "OL51711263M");
        assertEquals(candidate.getEditionPublishDate(), "");
        assertEquals(candidate.getEditionPublisher(), "");
        assertEquals(candidate.getEditionLanguage(), "");
    }

    @DataProvider(name = "blankEditionKeys")
    public Object[][] blankEditionKeys() {
        return new Object[][] { { null }, { "" }, { "   " }, { "\t" } };
    }

    @Test(dataProvider = "blankEditionKeys")
    public void bookCandidateRequiresEditionKey(String editionKey) {
        assertThrows(IllegalArgumentException.class, () -> new BookCandidate("/works/OL1W", "Title", List.of("A1", "A2"),
                1937, 12, 345, editionKey, "Sep 1937", "Pub", "eng"));
    }

    @Test
    public void bookCandidateWithEqualValuesIsEqual() {
        BookCandidate candidate = new BookCandidate("/works/OL1W", "Title", new ArrayList<>(List.of("A1", "A2")), 1937,
                12, 345, "OL2M", "Sep 1937", "Pub", "eng");
        BookCandidate same = new BookCandidate("/works/OL1W", "Title", List.of("A1", "A2"), 1937, 12, 345, "OL2M",
                "Sep 1937", "Pub", "eng");

        assertEquals(candidate, same);
        assertEquals(candidate.hashCode(), same.hashCode());
        assertTrue(candidate.equals(candidate));
        assertFalse(candidate.equals(null));
        // other types, including its own edition key and author list
        assertFalse(candidate.equals("OL2M"));
        assertFalse(candidate.equals(new Object()));
        assertFalse(candidate.equals(List.of("A1", "A2")));
    }

    @DataProvider(name = "bookCandidatesDifferingInOneField")
    public Object[][] bookCandidatesDifferingInOneField() {
        BookCandidate base = new BookCandidate("/works/OL1W", "Title", List.of("A1", "A2"), 1937, 12, 345, "OL2M",
                "Sep 1937", "Pub", "eng");
        return new Object[][] {
                { "work key", base, new BookCandidate("/works/OL9W", "Title", List.of("A1", "A2"), 1937, 12, 345, "OL2M",
                        "Sep 1937", "Pub", "eng") },
                { "title", base, new BookCandidate("/works/OL1W", "Other", List.of("A1", "A2"), 1937, 12, 345, "OL2M",
                        "Sep 1937", "Pub", "eng") },
                { "authors in another order", base, new BookCandidate("/works/OL1W", "Title", List.of("A2", "A1"), 1937,
                        12, 345, "OL2M", "Sep 1937", "Pub", "eng") },
                // checked both ways, so this is also "one author more"
                { "one author fewer", base, new BookCandidate("/works/OL1W", "Title", List.of("A1"), 1937, 12, 345,
                        "OL2M", "Sep 1937", "Pub", "eng") },
                { "first publish year", base, new BookCandidate("/works/OL1W", "Title", List.of("A1", "A2"), 1938, 12,
                        345, "OL2M", "Sep 1937", "Pub", "eng") },
                { "edition count", base, new BookCandidate("/works/OL1W", "Title", List.of("A1", "A2"), 1937, 13, 345,
                        "OL2M", "Sep 1937", "Pub", "eng") },
                { "reader count", base, new BookCandidate("/works/OL1W", "Title", List.of("A1", "A2"), 1937, 12, 346,
                        "OL2M", "Sep 1937", "Pub", "eng") },
                { "unknown reader count is not 0",
                        new BookCandidate("/works/OL1W", "Title", List.of("A1", "A2"), 1937, 12, null, "OL2M",
                                "Sep 1937", "Pub", "eng"),
                        new BookCandidate("/works/OL1W", "Title", List.of("A1", "A2"), 1937, 12, 0, "OL2M", "Sep 1937",
                                "Pub", "eng") },
                { "edition key", base, new BookCandidate("/works/OL1W", "Title", List.of("A1", "A2"), 1937, 12, 345,
                        "OL3M", "Sep 1937", "Pub", "eng") },
                { "edition publish date", base, new BookCandidate("/works/OL1W", "Title", List.of("A1", "A2"), 1937, 12,
                        345, "OL2M", "1937", "Pub", "eng") },
                { "edition publisher", base, new BookCandidate("/works/OL1W", "Title", List.of("A1", "A2"), 1937, 12,
                        345, "OL2M", "Sep 1937", "Other Pub", "eng") },
                { "edition language", base, new BookCandidate("/works/OL1W", "Title", List.of("A1", "A2"), 1937, 12,
                        345, "OL2M", "Sep 1937", "Pub", "fre") },
        };
    }

    @Test(dataProvider = "bookCandidatesDifferingInOneField")
    public void bookCandidatesDifferingInOneFieldAreNotEqual(String difference, BookCandidate a, BookCandidate b) {
        assertFalse(a.equals(b), difference);
        assertFalse(b.equals(a), difference);
    }

    /**
     * The hash code depends on the values, so both types spread out as keys of a HashMap or entries of a HashSet (the
     * hash codes of strings, lists and Integers are fixed by Java, so this does not depend on the run).
     */
    @Test
    public void hashCodeDependsOnTheValues() {
        assertNotEquals(new BookDetails("A", "P", "1999", 12, List.of("s1")).hashCode(),
                new BookDetails("B", "P", "1999", 12, List.of("s1")).hashCode());
        assertNotEquals(new BookDetails("A", "P", "1999", 12, List.of("s1"), "T1", "").hashCode(),
                new BookDetails("A", "P", "1999", 12, List.of("s1"), "T2", "").hashCode());
        assertNotEquals(
                new BookCandidate("/works/OL1W", "Title", List.of("A1"), 1937, 12, 345, "OL2M", "Sep 1937", "Pub",
                        "eng").hashCode(),
                new BookCandidate("/works/OL1W", "Other", List.of("A1"), 1937, 12, 345, "OL2M", "Sep 1937", "Pub",
                        "eng").hashCode());
    }

    /**
     * toString() names the work, title and edition, so a candidate in a log line or a test failure can be told apart.
     */
    @Test
    public void bookCandidateToStringNamesItsWorkTitleAndEdition() {
        String text = new BookCandidate("/works/OL1W", "Title", List.of("A1"), 1937, 12, 345, "OL2M", "Sep 1937", "Pub",
                "eng").toString();

        assertTrue(text.contains("/works/OL1W"), text);
        assertTrue(text.contains("Title"), text);
        assertTrue(text.contains("OL2M"), text);
    }

    @Test
    public void editionPreferenceSortParameters() {
        assertNull(EditionPreference.BEST_MATCH.getSortParameter());
        assertEquals(EditionPreference.NEWEST.getSortParameter(), "new");
        assertEquals(EditionPreference.OLDEST.getSortParameter(), "old");
        assertEquals(EditionPreference.values().length, 3);
    }

    @Test
    public void exceptionIsCheckedAndKeepsWhatItIsGiven() {
        assertTrue(Exception.class.isAssignableFrom(OpenLibraryException.class));
        assertFalse(RuntimeException.class.isAssignableFrom(OpenLibraryException.class));

        Throwable cause = new IOException("boom");
        String url = "http://example.org/api/books?bibkeys=ISBN:9780743273565&format=json&jscmd=data";
        OpenLibraryException e = new OpenLibraryException(Kind.HTTP_ERROR, 404, url, 3, "snippet", "detail", cause);

        assertEquals(e.getKind(), Kind.HTTP_ERROR);
        assertEquals(e.getStatusCode(), Integer.valueOf(404));
        assertEquals(e.getUrl(), url);
        assertEquals(e.getBatchSize(), 3);
        assertEquals(e.getResponseSnippet(), "snippet");
        assertSame(e.getCause(), cause);
        // the message names the kind, the status, the detail and the URL
        assertTrue(e.getMessage().contains("HTTP_ERROR"), e.getMessage());
        assertTrue(e.getMessage().contains("404"), e.getMessage());
        assertTrue(e.getMessage().contains("detail"), e.getMessage());
        assertTrue(e.getMessage().contains(url), e.getMessage());
    }

    @Test
    public void everyKindAndWhetherItMeansTheServiceIsUnavailable() {
        // all seven kinds by name, with whether isServiceUnavailable() is true for each
        Map<String, Boolean> unavailable = Map.of(
                "TIMEOUT", true,
                "CONNECTION_FAILED", true,
                "SERVER_ERROR", true,
                "RATE_LIMITED", false,
                "HTTP_ERROR", false,
                "BAD_RESPONSE", false,
                "INTERRUPTED", false);
        assertEquals(Kind.values().length, 7);

        for (Map.Entry<String, Boolean> entry : unavailable.entrySet()) {
            String name = entry.getKey();
            boolean expected = entry.getValue();
            Kind kind = Kind.valueOf(name);
            // no status, snippet, detail or cause
            OpenLibraryException e = new OpenLibraryException(kind, null, "http://example.org/api/books", 1, null, null,
                    null);

            assertEquals(e.getKind(), kind, name);
            assertEquals(e.isServiceUnavailable(), expected, name);
            assertNull(e.getStatusCode(), name);
            assertTrue(e.getMessage().contains(name), e.getMessage());
        }
    }

    @Test
    public void exceptionRequiresKind() {
        assertThrows(IllegalArgumentException.class,
                () -> new OpenLibraryException(null, 404, "http://example.org/api/books", 1, null, "detail", null));
    }

}
