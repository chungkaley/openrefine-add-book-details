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
import static org.testng.Assert.assertNotEquals;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertSame;
import static org.testng.Assert.assertThrows;
import static org.testng.Assert.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import com.google.common.base.Ticker;
import org.testng.annotations.Test;

/**
 * Tests for {@link OpenLibraryCache} on its own: what it keeps, for how long, and its keys. How the client uses it is
 * tested in {@link OpenLibraryClientTests}.
 */
public class OpenLibraryCacheTests {

    private static final String BASE = "https://openlibrary.org";
    private static final BookDetails HOBBIT = new BookDetails("J.R.R. Tolkien", "HarperCollins", "2009", 310,
            List.of("Fantasy"));
    private static final BookCandidate CANDIDATE = new BookCandidate("OL27482W", "The Hobbit",
            List.of("J.R.R. Tolkien"), 1937, 482, 5405, "OL6363476M", "1937", "G. Allen & Unwin", "eng");

    /** A clock the test moves on by hand. */
    private static final class FakeTicker extends Ticker {

        private final AtomicLong nanos = new AtomicLong();

        @Override
        public long read() {
            return nanos.get();
        }

        void advance(Duration duration) {
            nanos.addAndGet(duration.toNanos());
        }
    }

    @Test
    public void defaultsAreTenThousandEntriesForOneHour() {
        assertEquals(OpenLibraryCache.DEFAULT_MAXIMUM_SIZE, 10_000);
        assertEquals(OpenLibraryCache.DEFAULT_EXPIRY, Duration.ofHours(1));
    }

    /** Found, not found and searches are each kept until an hour after they were stored, then dropped. */
    @Test
    public void entriesAreKeptForOneHour() {
        FakeTicker clock = new FakeTicker();
        OpenLibraryCache cache = new OpenLibraryCache(OpenLibraryCache.DEFAULT_MAXIMUM_SIZE,
                OpenLibraryCache.DEFAULT_EXPIRY, clock);
        List<Object> found = OpenLibraryCache.detailsKey(BASE, "ISBN:9780261102217");
        List<Object> notFound = OpenLibraryCache.detailsKey(BASE, "ISBN:9799999999990");
        List<Object> search = OpenLibraryCache.searchKey(BASE, "The Hobbit", EditionPreference.OLDEST, "eng", 5);
        cache.putDetails(found, HOBBIT);
        cache.putDetails(notFound, null);
        cache.putCandidates(search, List.of(CANDIDATE));

        clock.advance(Duration.ofHours(1).minusNanos(1));
        assertEquals(cache.getDetails(found), Optional.of(HOBBIT));
        assertEquals(cache.getDetails(notFound), Optional.empty());
        assertEquals(cache.getCandidates(search), List.of(CANDIDATE));

        clock.advance(Duration.ofNanos(1));
        assertNull(cache.getDetails(found), "an hour old");
        assertNull(cache.getDetails(notFound), "an hour old");
        assertNull(cache.getCandidates(search), "an hour old");
    }

    /** The hour counts from when an entry was stored, so storing it again starts a new hour. */
    @Test
    public void storingAgainStartsANewHour() {
        FakeTicker clock = new FakeTicker();
        OpenLibraryCache cache = new OpenLibraryCache(100, OpenLibraryCache.DEFAULT_EXPIRY, clock);
        List<Object> key = OpenLibraryCache.detailsKey(BASE, "ISBN:9780261102217");
        cache.putDetails(key, HOBBIT);

        clock.advance(Duration.ofMinutes(50));
        cache.getDetails(key); // reading does not make it last longer
        cache.putDetails(key, null);
        clock.advance(Duration.ofMinutes(50));

        assertEquals(cache.getDetails(key), Optional.empty(), "stored again 50 minutes ago");
    }

    @Test
    public void readingDoesNotMakeAnEntryLastLonger() {
        FakeTicker clock = new FakeTicker();
        OpenLibraryCache cache = new OpenLibraryCache(100, OpenLibraryCache.DEFAULT_EXPIRY, clock);
        List<Object> key = OpenLibraryCache.detailsKey(BASE, "ISBN:9780261102217");
        cache.putDetails(key, HOBBIT);

        for (int i = 0; i < 6; i++) {
            clock.advance(Duration.ofMinutes(10));
            cache.getDetails(key);
        }

        assertNull(cache.getDetails(key));
    }

    /** "Not found" is an empty Optional, which is not the same as "nothing cached" (null). */
    @Test
    public void notFoundIsKeptAndToldApartFromNothingCached() {
        OpenLibraryCache cache = new OpenLibraryCache();
        List<Object> notFound = OpenLibraryCache.detailsKey(BASE, "OLID:OL1999999999M");

        assertNull(cache.getDetails(notFound));
        cache.putDetails(notFound, null);
        assertEquals(cache.getDetails(notFound), Optional.empty());
        assertNull(cache.getCandidates(OpenLibraryCache.searchKey(BASE, "x", EditionPreference.NEWEST, "", 5)));
    }

    /** One entry more than the maximum: the cache never holds more than 10,000. */
    @Test
    public void theCacheHoldsAtMostTheMaximumNumberOfEntries() {
        OpenLibraryCache cache = new OpenLibraryCache();
        for (int i = 0; i <= OpenLibraryCache.DEFAULT_MAXIMUM_SIZE; i++) {
            cache.putDetails(OpenLibraryCache.detailsKey(BASE, "ISBN:978" + String.format("%010d", i)), HOBBIT);
        }

        assertTrue(cache.size() <= OpenLibraryCache.DEFAULT_MAXIMUM_SIZE, "size " + cache.size());
        // Guava evicts per segment, so a little below the maximum is fine; most entries are kept
        assertTrue(cache.size() > OpenLibraryCache.DEFAULT_MAXIMUM_SIZE * 9 / 10, "size " + cache.size());
    }

    @Test
    public void theDisabledCacheKeepsNothing() {
        OpenLibraryCache disabled = OpenLibraryCache.disabled();
        List<Object> key = OpenLibraryCache.detailsKey(BASE, "ISBN:9780261102217");
        List<Object> search = OpenLibraryCache.searchKey(BASE, "The Hobbit", EditionPreference.OLDEST, "eng", 5);

        disabled.putDetails(key, HOBBIT);
        disabled.putCandidates(search, List.of(CANDIDATE));

        assertNull(disabled.getDetails(key));
        assertNull(disabled.getCandidates(search));
        assertEquals(disabled.size(), 0);
    }

    /** Stored candidates are a copy: changing the list afterwards changes nothing, and the copy cannot be changed. */
    @Test
    public void storedCandidatesAreAnUnmodifiableCopy() {
        OpenLibraryCache cache = new OpenLibraryCache();
        List<Object> key = OpenLibraryCache.searchKey(BASE, "The Hobbit", EditionPreference.OLDEST, "eng", 5);
        List<BookCandidate> list = new ArrayList<>(List.of(CANDIDATE));

        cache.putCandidates(key, list);
        list.clear();

        List<BookCandidate> cached = cache.getCandidates(key);
        assertEquals(cached, List.of(CANDIDATE));
        assertThrows(UnsupportedOperationException.class, () -> cached.add(CANDIDATE));
    }

    /** Keys are equal when all their parts are, and differ when any one part does. */
    @Test
    public void keysDependOnEveryPart() {
        assertEquals(OpenLibraryCache.detailsKey(BASE, "ISBN:9780261102217"),
                OpenLibraryCache.detailsKey(BASE, "ISBN:9780261102217"));
        assertNotEquals(OpenLibraryCache.detailsKey(BASE, "ISBN:9780261102217"),
                OpenLibraryCache.detailsKey("http://localhost:9999", "ISBN:9780261102217"));
        assertNotEquals(OpenLibraryCache.detailsKey(BASE, "ISBN:9780261102217"),
                OpenLibraryCache.detailsKey(BASE, "ISBN:0261102214"));

        List<Object> search = OpenLibraryCache.searchKey(BASE, "The Hobbit", EditionPreference.NEWEST, "eng", 5);
        assertEquals(OpenLibraryCache.searchKey(BASE, "The Hobbit", EditionPreference.NEWEST, "eng", 5), search);
        assertNotEquals(OpenLibraryCache.searchKey("http://localhost:9999", "The Hobbit", EditionPreference.NEWEST,
                "eng", 5), search);
        assertNotEquals(OpenLibraryCache.searchKey(BASE, "The Hobbit 2", EditionPreference.NEWEST, "eng", 5), search);
        assertNotEquals(OpenLibraryCache.searchKey(BASE, "The Hobbit", EditionPreference.OLDEST, "eng", 5), search);
        assertNotEquals(OpenLibraryCache.searchKey(BASE, "The Hobbit", EditionPreference.NEWEST, "", 5), search);
        assertNotEquals(OpenLibraryCache.searchKey(BASE, "The Hobbit", EditionPreference.NEWEST, "eng", 6), search);
        // a search and a record never share a key
        assertNotEquals(OpenLibraryCache.detailsKey(BASE, "The Hobbit"), search);
    }

    /** Every production client gets the same app-wide instance; a test can swap it and put it back. */
    @Test
    public void theAppWideCacheIsOneInstanceThatTestsCanSwap() {
        OpenLibraryCache appWide = OpenLibraryCache.shared();
        assertSame(OpenLibraryCache.shared(), appWide);

        OpenLibraryCache own = new OpenLibraryCache();
        assertSame(OpenLibraryCache.replaceShared(own), appWide);
        try {
            assertSame(OpenLibraryCache.shared(), own);
        } finally {
            assertSame(OpenLibraryCache.replaceShared(appWide), own);
        }
        assertSame(OpenLibraryCache.shared(), appWide);
        assertThrows(IllegalArgumentException.class, () -> OpenLibraryCache.replaceShared(null));
        assertSame(OpenLibraryCache.shared(), appWide);
    }

    /** Ten threads store and read at once without losing entries. */
    @Test(timeOut = 30_000)
    public void manyThreadsCanUseOneCache() throws Exception {
        OpenLibraryCache cache = new OpenLibraryCache();
        List<Thread> threads = new ArrayList<>();
        for (int t = 0; t < 10; t++) {
            int thread = t;
            threads.add(new Thread(() -> {
                for (int i = 0; i < 500; i++) {
                    List<Object> key = OpenLibraryCache.detailsKey(BASE, "OLID:OL" + thread + "000" + i + "M");
                    cache.putDetails(key, i % 2 == 0 ? HOBBIT : null);
                    cache.getDetails(key);
                }
            }));
        }
        for (Thread thread : threads) {
            thread.start();
        }
        for (Thread thread : threads) {
            thread.join(TimeUnit.SECONDS.toMillis(20));
        }

        assertEquals(cache.size(), 5000);
        assertEquals(cache.getDetails(OpenLibraryCache.detailsKey(BASE, "OLID:OL30004M")), Optional.of(HOBBIT));
        assertEquals(cache.getDetails(OpenLibraryCache.detailsKey(BASE, "OLID:OL70001M")), Optional.empty());
    }
}
