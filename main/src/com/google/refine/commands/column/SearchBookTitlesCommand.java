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

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import com.google.refine.browsing.Engine;
import com.google.refine.browsing.RowVisitor;
import com.google.refine.commands.Command;
import com.google.refine.model.Column;
import com.google.refine.model.Project;
import com.google.refine.model.Row;
import com.google.refine.openlibrary.BookCandidate;
import com.google.refine.openlibrary.EditionPreference;
import com.google.refine.openlibrary.OpenLibraryClient;
import com.google.refine.openlibrary.OpenLibraryException;
import com.google.refine.openlibrary.TitleNormalizer;

/**
 * Searches Open Library for the distinct titles of a column: the first, read-only phase of title mode (design.md, Kaley
 * K12). It adds no history entry. The title picker shows the candidates, and the books chosen there go to
 * {@code add-book-details} as {@code titleEditions}.
 * <p>
 * Parameters: {@code project}, {@code columnName}, {@code editionPreference} ({@code best-match}, the default,
 * {@code newest} or {@code oldest}), {@code language} (a MARC code such as {@code eng}, or empty for any language),
 * {@code engine} (the row filter: send the same one as to {@code add-book-details}) and {@code csrf_token}.
 * <p>
 * Titles are grouped with {@link TitleNormalizer#normalizeTitle} (Kaley K6), so each distinct title is searched once,
 * with the first spelling found. A failed search is reported for its title only (its rows then get no book), and the
 * other titles are still searched.
 */
public class SearchBookTitlesCommand extends Command {

    /** Candidates per title (design.md, Kaley K4). */
    static final int CANDIDATES_PER_TITLE = 5;

    private final Supplier<OpenLibraryClient> clientFactory;

    public SearchBookTitlesCommand() {
        this(OpenLibraryClient::new);
    }

    /** With the client factory tests pass (Kaley K13). */
    SearchBookTitlesCommand(Supplier<OpenLibraryClient> clientFactory) {
        this.clientFactory = clientFactory;
    }

    @Override
    public void doPost(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {
        if (!hasValidCSRFToken(request)) {
            respondCSRFError(response);
            return;
        }
        try {
            Project project = getProject(request);
            String columnName = request.getParameter("columnName");
            Column column = project.columnModel.getColumnByName(columnName);
            if (column == null) {
                respondCodeError(response, "No column named " + columnName);
                return;
            }
            EditionPreference preference = editionPreference(request.getParameter("editionPreference"));
            String language = request.getParameter("language");
            if (language != null && language.isBlank()) {
                language = null; // "Any language"
            }

            Map<String, TitleResult> titles = distinctTitles(project, getEngine(request, project), column.getCellIndex());
            OpenLibraryClient client = clientFactory.get();
            for (TitleResult title : titles.values()) {
                try {
                    for (BookCandidate candidate : client.searchByTitle(title.text, preference, language,
                            CANDIDATES_PER_TITLE)) {
                        title.candidates.add(new CandidateResult(candidate));
                    }
                } catch (OpenLibraryException e) {
                    title.error = e.getKind().name();
                }
            }
            respondJSON(response, new SearchResponse(new ArrayList<>(titles.values())));
        } catch (Exception e) {
            respondException(response, e);
        }
    }

    /** The dialog's value for the edition preference (design.md, Kaley K8). */
    static EditionPreference editionPreference(String value) {
        if (value == null || value.isEmpty() || "best-match".equals(value)) {
            return EditionPreference.BEST_MATCH;
        } else if ("newest".equals(value)) {
            return EditionPreference.NEWEST;
        } else if ("oldest".equals(value)) {
            return EditionPreference.OLDEST;
        }
        throw new IllegalArgumentException("Unknown editionPreference: " + value);
    }

    /** The distinct normalized titles of the rows that match the facets, in row order, with their row counts. */
    private static Map<String, TitleResult> distinctTitles(Project project, Engine engine, int cellIndex) {
        Map<String, TitleResult> titles = new LinkedHashMap<>();
        engine.getAllFilteredRows().accept(project, new RowVisitor() {

            @Override
            public void start(Project project) {
                // nothing to do
            }

            @Override
            public void end(Project project) {
                // nothing to do
            }

            @Override
            public boolean visit(Project project, int rowIndex, Row row) {
                Object value = row.getCellValue(cellIndex);
                String key = TitleNormalizer.normalizeTitle(value);
                if (key != null) {
                    titles.computeIfAbsent(key, k -> new TitleResult(k, TitleNormalizer.cleanTitle(value))).rows++;
                }
                return false;
            }
        });
        return titles;
    }

    /** One distinct title and what the search found for it. */
    static final class TitleResult {

        /** The normalized title: the key to use in {@code titleEditions}. */
        @JsonProperty("title")
        final String title;
        /** The first spelling found, as searched and as the picker shows it. */
        @JsonProperty("text")
        final String text;
        /** Number of matching rows with this title. */
        @JsonProperty("rows")
        int rows;
        /** Up to {@value #CANDIDATES_PER_TITLE} matches in Open Library's relevance order; empty: no match. */
        @JsonProperty("candidates")
        final List<CandidateResult> candidates = new ArrayList<>();
        /** The {@link OpenLibraryException.Kind} if the search for this title failed, else absent. */
        @JsonProperty("error")
        @JsonInclude(JsonInclude.Include.NON_NULL)
        String error;

        TitleResult(String title, String text) {
            this.title = title;
            this.text = text;
        }
    }

    /** A {@link BookCandidate} as JSON for the picker. */
    static final class CandidateResult {

        @JsonProperty("workKey")
        final String workKey;
        @JsonProperty("title")
        final String title;
        @JsonProperty("authorNames")
        final List<String> authorNames;
        @JsonProperty("firstPublishYear")
        final Integer firstPublishYear;
        @JsonProperty("editionCount")
        final Integer editionCount;
        @JsonProperty("readerCount")
        final Integer readerCount;
        @JsonProperty("editionKey")
        final String editionKey;
        @JsonProperty("editionPublishDate")
        final String editionPublishDate;
        @JsonProperty("editionPublisher")
        final String editionPublisher;
        @JsonProperty("editionLanguage")
        final String editionLanguage;

        CandidateResult(BookCandidate c) {
            workKey = c.getWorkKey();
            title = c.getTitle();
            authorNames = c.getAuthorNames();
            firstPublishYear = c.getFirstPublishYear();
            editionCount = c.getEditionCount();
            readerCount = c.getReaderCount();
            editionKey = c.getEditionKey();
            editionPublishDate = c.getEditionPublishDate();
            editionPublisher = c.getEditionPublisher();
            editionLanguage = c.getEditionLanguage();
        }
    }

    static final class SearchResponse {

        @JsonProperty("code")
        final String code = "ok";
        @JsonProperty("titles")
        final List<TitleResult> titles;

        SearchResponse(List<TitleResult> titles) {
            this.titles = titles;
        }
    }
}
