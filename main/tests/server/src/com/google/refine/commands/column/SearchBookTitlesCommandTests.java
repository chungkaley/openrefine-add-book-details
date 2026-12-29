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

package com.google.refine.commands.column;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

import java.io.Serializable;
import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import com.google.refine.commands.Command;
import com.google.refine.commands.CommandTestBase;
import com.google.refine.expr.MetaParser;
import com.google.refine.grel.Parser;
import com.google.refine.model.Project;
import com.google.refine.openlibrary.BookCandidate;
import com.google.refine.openlibrary.EditionPreference;
import com.google.refine.openlibrary.OpenLibraryClient;
import com.google.refine.openlibrary.OpenLibraryException;
import com.google.refine.openlibrary.OpenLibraryException.Kind;
import com.google.refine.util.ParsingUtilities;

public class SearchBookTitlesCommandTests extends CommandTestBase {

    static final BookCandidate GATSBY = new BookCandidate("OL468431W", "The Great Gatsby", List.of("F. Scott Fitzgerald"),
            1925, 1059, 2531, "OL22570129M", "2004", "Scribner", "eng");
    static final BookCandidate DRACULA = new BookCandidate("OL85892W", "Dracula", List.of("Bram Stoker"), 1897, 1920,
            null, "OL7095416M", "", "", "");

    OpenLibraryClient client;
    Project project;

    @BeforeMethod
    public void setUp() throws Exception {
        MetaParser.registerLanguageParser("grel", "GREL", Parser.grelParser, "value"); // for the facet test
        client = mock(OpenLibraryClient.class);
        when(client.searchByTitle(anyString(), any(), any(), anyInt())).thenReturn(List.of());
        command = new SearchBookTitlesCommand(() -> client);
        project = createProject(new String[] { "title", "group" }, new Serializable[][] {
                { "The Great Gatsby", "a" },
                { "  the great   GATSBY ", "a" }, // the same title written another way
                { "Dracula", "b" },
                { "   ", "a" },
                { null, "a" } });
    }

    @AfterMethod
    public void tearDown() {
        MetaParser.unregisterLanguageParser("grel");
    }

    JsonNode post(String columnName, String editionPreference, String language, String engine) throws Exception {
        when(request.getParameter("project")).thenReturn(Long.toString(project.id));
        when(request.getParameter("csrf_token")).thenReturn(Command.csrfFactory.getFreshToken());
        when(request.getParameter("columnName")).thenReturn(columnName);
        when(request.getParameter("editionPreference")).thenReturn(editionPreference);
        when(request.getParameter("language")).thenReturn(language);
        when(request.getParameter("engine")).thenReturn(engine);
        command.doPost(request, response);
        return ParsingUtilities.mapper.readTree(writer.toString());
    }

    @Test
    public void testCSRFProtection() throws Exception {
        command.doPost(request, response);
        assertCSRFCheckFailed();
        verify(client, never()).searchByTitle(anyString(), any(), any(), anyInt());
    }

    @Test
    public void searchesEachDistinctTitleOnceWithItsFirstSpelling() throws Exception {
        when(client.searchByTitle("The Great Gatsby", EditionPreference.NEWEST, "eng", 5)).thenReturn(List.of(GATSBY));

        JsonNode result = post("title", "newest", "eng", null);

        assertEquals(result.get("code").asText(), "ok");
        JsonNode titles = result.get("titles");
        assertEquals(titles.size(), 2, result.toString()); // blank cells are not searched
        assertEquals(titles.get(0).get("title").asText(), "the great gatsby"); // the key for titleEditions
        assertEquals(titles.get(0).get("text").asText(), "The Great Gatsby");
        assertEquals(titles.get(0).get("rows").asInt(), 2);
        assertEquals(titles.get(0).get("candidates").size(), 1);
        assertEquals(titles.get(1).get("title").asText(), "dracula");
        assertEquals(titles.get(1).get("rows").asInt(), 1);
        assertEquals(titles.get(1).get("candidates").size(), 0); // no match
        verify(client).searchByTitle("The Great Gatsby", EditionPreference.NEWEST, "eng", 5);
        verify(client).searchByTitle("Dracula", EditionPreference.NEWEST, "eng", 5);
        verify(client, times(2)).searchByTitle(anyString(), any(), any(), anyInt());
    }

    @Test
    public void sendsTheWorkAndEditionFieldsOfEachCandidate() throws Exception {
        when(client.searchByTitle(anyString(), any(), any(), anyInt())).thenReturn(List.of(GATSBY, DRACULA));

        JsonNode candidates = post("title", "best-match", "eng", null).get("titles").get(0).get("candidates");

        assertEquals(candidates.size(), 2);
        JsonNode gatsby = candidates.get(0);
        assertEquals(gatsby.get("workKey").asText(), "OL468431W");
        assertEquals(gatsby.get("title").asText(), "The Great Gatsby");
        assertEquals(gatsby.get("authorNames").get(0).asText(), "F. Scott Fitzgerald");
        assertEquals(gatsby.get("firstPublishYear").asInt(), 1925);
        assertEquals(gatsby.get("editionCount").asInt(), 1059);
        assertEquals(gatsby.get("readerCount").asInt(), 2531);
        assertEquals(gatsby.get("editionKey").asText(), "OL22570129M");
        assertEquals(gatsby.get("editionPublishDate").asText(), "2004");
        assertEquals(gatsby.get("editionPublisher").asText(), "Scribner");
        assertEquals(gatsby.get("editionLanguage").asText(), "eng");
        assertTrue(candidates.get(1).get("readerCount").isNull()); // no count: the picker shows nothing
    }

    @Test
    public void bestMatchAndAnyLanguageByDefault() throws Exception {
        post("title", null, "", null);
        verify(client).searchByTitle("Dracula", EditionPreference.BEST_MATCH, null, 5);
    }

    @Test
    public void unknownEditionPreferenceIsAnError() throws Exception {
        JsonNode result = post("title", "newest-first", "eng", null);
        assertEquals(result.get("code").asText(), "error");
        assertTrue(result.get("message").asText().contains("newest-first"), result.toString());
        verify(client, never()).searchByTitle(anyString(), any(), any(), anyInt());
    }

    @Test
    public void missingColumnIsAnError() throws Exception {
        JsonNode result = post("nope", "best-match", "eng", null);
        assertEquals(result.get("code").asText(), "error");
        assertTrue(result.get("message").asText().contains("No column named nope"), result.toString());
    }

    @Test
    public void onlyRowsMatchingTheFacetsAreSearched() throws Exception { // the same rows add-book-details gets
        String groupB = "{\"facets\":[{\"type\":\"list\",\"name\":\"group\",\"columnName\":\"group\","
                + "\"expression\":\"value\",\"omitBlank\":false,\"omitError\":false,"
                + "\"selection\":[{\"v\":{\"v\":\"b\",\"l\":\"b\"}}],\"selectBlank\":false,\"selectError\":false,"
                + "\"invert\":false}],\"mode\":\"row-based\"}";

        JsonNode titles = post("title", "best-match", "eng", groupB).get("titles");

        assertEquals(titles.size(), 1);
        assertEquals(titles.get(0).get("title").asText(), "dracula");
        verify(client, times(1)).searchByTitle(anyString(), any(), any(), anyInt());
    }

    @Test
    public void aFailedSearchIsReportedForItsTitleAndTheOthersAreStillSearched() throws Exception {
        when(client.searchByTitle("The Great Gatsby", EditionPreference.BEST_MATCH, "eng", 5))
                .thenThrow(new OpenLibraryException(Kind.TIMEOUT, null, "u", 1, null, "timeout", null));
        when(client.searchByTitle("Dracula", EditionPreference.BEST_MATCH, "eng", 5)).thenReturn(List.of(DRACULA));

        JsonNode titles = post("title", "best-match", "eng", null).get("titles");

        assertEquals(titles.get(0).get("error").asText(), "TIMEOUT");
        assertEquals(titles.get(0).get("candidates").size(), 0);
        assertFalse(titles.get(1).has("error"));
        assertEquals(titles.get(1).get("candidates").size(), 1);
    }
}
