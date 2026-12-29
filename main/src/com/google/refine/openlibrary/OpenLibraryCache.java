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

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import com.google.common.base.Ticker;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;

/**
 * Open Library results kept for a while, so that running the operation again (to add a forgotten field, after an undo,
 * on a second project) or searching the same title again does not fetch them again. Thread-safe.
 * <p>
 * It keeps found and not-found results, never errors: a failed request is tried again next time. Keys include the base
 * URL, so results from a mock server and from the real Open Library never mix.
 * <p>
 * Production clients share one app-wide instance. Tests pass their own instance to
 * {@link OpenLibraryClient#OpenLibraryClient(String, String, com.google.refine.util.HttpClient, OpenLibraryCache)}.
 */
public final class OpenLibraryCache {

    /** Maximum number of entries; when it is full, entries that were not used recently go first. */
    public static final int DEFAULT_MAXIMUM_SIZE = 10_000;
    /** How long an entry is kept after it was stored. */
    public static final Duration DEFAULT_EXPIRY = Duration.ofHours(1);

    /** Keeps nothing, so one instance can serve every client that has no cache. */
    private static final OpenLibraryCache DISABLED = new OpenLibraryCache(0, DEFAULT_EXPIRY, Ticker.systemTicker());

    private static volatile OpenLibraryCache shared = new OpenLibraryCache();

    /** Values are {@code Optional<BookDetails>} (empty: not found) or an unmodifiable {@code List<BookCandidate>}. */
    private final Cache<List<Object>, Object> entries;

    /** A cache with the default size and expiry, for tests that want one of their own. */
    public OpenLibraryCache() {
        this(DEFAULT_MAXIMUM_SIZE, DEFAULT_EXPIRY, Ticker.systemTicker());
    }

    /**
     * @param maximumSize
     *            maximum number of entries; 0 keeps nothing
     * @param expiry
     *            how long an entry is kept after it was stored
     * @param ticker
     *            time source, so tests can move time on
     */
    OpenLibraryCache(long maximumSize, Duration expiry, Ticker ticker) {
        entries = CacheBuilder.newBuilder()
                .maximumSize(maximumSize)
                .expireAfterWrite(expiry)
                .ticker(ticker)
                .build();
    }

    /** The app-wide cache that {@link OpenLibraryClient}'s production constructors use. */
    static OpenLibraryCache shared() {
        return shared;
    }

    /**
     * For tests only: makes {@code replacement} the app-wide cache and returns the one it replaces, so the test can put
     * it back afterwards.
     */
    static OpenLibraryCache replaceShared(OpenLibraryCache replacement) {
        if (replacement == null) {
            throw new IllegalArgumentException("replacement must not be null");
        }
        OpenLibraryCache before = shared;
        shared = replacement;
        return before;
    }

    /** A cache that keeps nothing, so that every call sends a request. */
    static OpenLibraryCache disabled() {
        return DISABLED;
    }

    /** Key for one Books API record, e.g. bibkey {@code ISBN:9780261102217} or {@code OLID:OL6363476M}. */
    static List<Object> detailsKey(String baseUrl, String bibkey) {
        return List.of("details", baseUrl, bibkey);
    }

    /** Key for one title search. {@code languageCode} is {@code ""} for any language. */
    static List<Object> searchKey(String baseUrl, String title, EditionPreference preference, String languageCode,
            int limit) {
        return List.of("search", baseUrl, title, preference, languageCode, limit);
    }

    /**
     * @return {@code null} if nothing is cached for the key; else the cached details, or an empty {@code Optional} if
     *         Open Library had no record
     */
    @SuppressWarnings("unchecked")
    Optional<BookDetails> getDetails(List<Object> key) {
        return (Optional<BookDetails>) entries.getIfPresent(key);
    }

    /** Stores a record, or {@code null} for "Open Library has no record". */
    void putDetails(List<Object> key, BookDetails details) {
        entries.put(key, Optional.ofNullable(details));
    }

    /** @return the cached candidates (unmodifiable, maybe empty), or {@code null} if nothing is cached for the key */
    @SuppressWarnings("unchecked")
    List<BookCandidate> getCandidates(List<Object> key) {
        return (List<BookCandidate>) entries.getIfPresent(key);
    }

    /** Stores the result of a search; an empty list means nothing matched. */
    void putCandidates(List<Object> key, List<BookCandidate> candidates) {
        entries.put(key, Collections.unmodifiableList(new ArrayList<>(candidates)));
    }

    /** Number of entries, for tests (it may include expired entries that were not cleaned up yet). */
    long size() {
        return entries.size();
    }
}
