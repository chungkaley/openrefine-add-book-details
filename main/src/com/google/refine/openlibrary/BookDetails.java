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
 * Book metadata fetched from Open Library for one ISBN or edition. Immutable.
 * <p>
 * Unknown text fields are empty strings, an unknown page count is {@code null} and missing subjects are an empty list,
 * so callers never need to null-check anything except {@link #getPageCount()}.
 */
public final class BookDetails {

    private final String author;
    private final String publisher;
    private final String yearPublished;
    private final Integer pageCount;
    private final List<String> subjects;
    private final String title;
    private final String isbn13;

    /**
     * Details without a title or ISBN-13 (both empty).
     *
     * @see #BookDetails(String, String, String, Integer, List, String, String)
     */
    public BookDetails(String author, String publisher, String yearPublished, Integer pageCount, List<String> subjects) {
        this(author, publisher, yearPublished, pageCount, subjects, null, null);
    }

    /**
     * @param author
     *            first listed author, or {@code null} / empty if unknown
     * @param publisher
     *            first listed publisher, or {@code null} / empty if unknown
     * @param yearPublished
     *            four-digit year, or {@code null} / empty if unknown
     * @param pageCount
     *            number of pages, or {@code null} if unknown
     * @param subjects
     *            subject names in Open Library's order, or {@code null} if none
     * @param title
     *            the edition's title, or {@code null} / empty if unknown
     * @param isbn13
     *            the edition's ISBN-13 (13 digits, no hyphens), or {@code null} / empty if unknown
     */
    public BookDetails(String author, String publisher, String yearPublished, Integer pageCount, List<String> subjects,
            String title, String isbn13) {
        this.author = author == null ? "" : author;
        this.publisher = publisher == null ? "" : publisher;
        this.yearPublished = yearPublished == null ? "" : yearPublished;
        this.pageCount = pageCount;
        this.subjects = subjects == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(subjects));
        this.title = title == null ? "" : title;
        this.isbn13 = isbn13 == null ? "" : isbn13;
    }

    /** First listed author, or an empty string if unknown. */
    public String getAuthor() {
        return author;
    }

    /** First listed publisher, or an empty string if unknown. */
    public String getPublisher() {
        return publisher;
    }

    /** Four-digit year of publication, or an empty string if unknown. */
    public String getYearPublished() {
        return yearPublished;
    }

    /** Number of pages, or {@code null} if unknown. Never 0. */
    public Integer getPageCount() {
        return pageCount;
    }

    /** Subject names in Open Library's order. Never null, may be empty. Unmodifiable. */
    public List<String> getSubjects() {
        return subjects;
    }

    /** The edition's title, or an empty string if unknown. */
    public String getTitle() {
        return title;
    }

    /** The edition's ISBN-13 (13 digits, no hyphens), or an empty string if unknown. */
    public String getIsbn13() {
        return isbn13;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof BookDetails)) {
            return false;
        }
        BookDetails other = (BookDetails) o;
        return author.equals(other.author)
                && publisher.equals(other.publisher)
                && yearPublished.equals(other.yearPublished)
                && Objects.equals(pageCount, other.pageCount)
                && subjects.equals(other.subjects)
                && title.equals(other.title)
                && isbn13.equals(other.isbn13);
    }

    @Override
    public int hashCode() {
        return Objects.hash(author, publisher, yearPublished, pageCount, subjects, title, isbn13);
    }

    @Override
    public String toString() {
        return "BookDetails{title='" + title + "', author='" + author + "', publisher='" + publisher
                + "', yearPublished='" + yearPublished + "', pageCount=" + pageCount + ", subjects=" + subjects
                + ", isbn13='" + isbn13 + "'}";
    }
}
