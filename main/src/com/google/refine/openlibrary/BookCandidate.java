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

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * One match from a title search: a work, plus the specific edition of it that would be fetched if the user picks it.
 * Immutable.
 * <p>
 * Work fields describe the book across all its editions. Edition fields describe the one edition chosen by the
 * {@link EditionPreference}; pass {@link #getEditionKey()} to {@link OpenLibraryClient#fetchByEditionKeys} to get its
 * {@link BookDetails}. Unknown text fields are empty strings and unknown numbers are {@code null}.
 */
public final class BookCandidate {

    private final String workKey;
    private final String title;
    private final List<String> authorNames;
    private final Integer firstPublishYear;
    private final Integer editionCount;
    private final Integer readerCount;
    private final String editionKey;
    private final String editionPublishDate;
    private final String editionPublisher;
    private final String editionLanguage;

    /**
     * @param workKey
     *            Open Library work id, e.g. {@code OL27482W}
     * @param title
     *            work title
     * @param authorNames
     *            author names in Open Library's order
     * @param firstPublishYear
     *            year the work was first published, or {@code null}
     * @param editionCount
     *            number of editions of the work, or {@code null}
     * @param readerCount
     *            number of Open Library reading-log entries for the work (a popularity signal), or {@code null}
     * @param editionKey
     *            Open Library edition id of the chosen edition, e.g. {@code OL51711263M}. Required.
     * @param editionPublishDate
     *            publish date of the chosen edition as Open Library states it (free text)
     * @param editionPublisher
     *            first listed publisher of the chosen edition
     * @param editionLanguage
     *            three-letter language code of the chosen edition, e.g. {@code eng}
     */
    public BookCandidate(String workKey, String title, List<String> authorNames, Integer firstPublishYear,
            Integer editionCount, Integer readerCount, String editionKey, String editionPublishDate,
            String editionPublisher, String editionLanguage) {
        if (editionKey == null || editionKey.isBlank()) {
            throw new IllegalArgumentException("editionKey is required");
        }
        this.workKey = workKey == null ? "" : workKey;
        this.title = title == null ? "" : title;
        this.authorNames = authorNames == null ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(authorNames));
        this.firstPublishYear = firstPublishYear;
        this.editionCount = editionCount;
        this.readerCount = readerCount;
        this.editionKey = editionKey;
        this.editionPublishDate = editionPublishDate == null ? "" : editionPublishDate;
        this.editionPublisher = editionPublisher == null ? "" : editionPublisher;
        this.editionLanguage = editionLanguage == null ? "" : editionLanguage;
    }

    public String getWorkKey() {
        return workKey;
    }

    public String getTitle() {
        return title;
    }

    /** Never null, may be empty. Unmodifiable. */
    public List<String> getAuthorNames() {
        return authorNames;
    }

    public Integer getFirstPublishYear() {
        return firstPublishYear;
    }

    public Integer getEditionCount() {
        return editionCount;
    }

    /** Reading-log count for the whole work, usable to rank candidates by popularity. May be {@code null}. */
    public Integer getReaderCount() {
        return readerCount;
    }

    /** Edition id to pass to {@link OpenLibraryClient#fetchByEditionKeys}. Never null or blank. */
    public String getEditionKey() {
        return editionKey;
    }

    public String getEditionPublishDate() {
        return editionPublishDate;
    }

    public String getEditionPublisher() {
        return editionPublisher;
    }

    public String getEditionLanguage() {
        return editionLanguage;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof BookCandidate)) {
            return false;
        }
        BookCandidate other = (BookCandidate) o;
        return workKey.equals(other.workKey)
                && title.equals(other.title)
                && authorNames.equals(other.authorNames)
                && Objects.equals(firstPublishYear, other.firstPublishYear)
                && Objects.equals(editionCount, other.editionCount)
                && Objects.equals(readerCount, other.readerCount)
                && editionKey.equals(other.editionKey)
                && editionPublishDate.equals(other.editionPublishDate)
                && editionPublisher.equals(other.editionPublisher)
                && editionLanguage.equals(other.editionLanguage);
    }

    @Override
    public int hashCode() {
        return Objects.hash(workKey, title, authorNames, firstPublishYear, editionCount, readerCount, editionKey,
                editionPublishDate, editionPublisher, editionLanguage);
    }

    @Override
    public String toString() {
        return "BookCandidate{workKey='" + workKey + "', title='" + title + "', authorNames=" + authorNames
                + ", firstPublishYear=" + firstPublishYear + ", editionCount=" + editionCount + ", readerCount="
                + readerCount + ", editionKey='" + editionKey + "', editionPublishDate='" + editionPublishDate
                + "', editionPublisher='" + editionPublisher + "', editionLanguage='" + editionLanguage + "'}";
    }
}
