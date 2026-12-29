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

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.nio.channels.ClosedByInterruptException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectReader;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.HttpHeaders;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.http.ParseException;
import org.apache.hc.core5.http.io.entity.EntityUtils;
import org.apache.hc.core5.http.message.BasicHeader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.refine.ProjectManager;
import com.google.refine.RefineServlet;
import com.google.refine.openlibrary.OpenLibraryException.Kind;
import com.google.refine.preference.PreferenceStore;
import com.google.refine.util.HttpClient;
import com.google.refine.util.ParsingUtilities;

/**
 * Client for the free Open Library API (<a href="https://openlibrary.org/developers/api">docs</a>), used by the "Add
 * book details" feature.
 * <p>
 * It builds on OpenRefine's {@link HttpClient}, so it gets its throttling (a minimum delay between requests), its
 * retries of HTTP 429/503 (honouring {@code Retry-After}, otherwise exponential backoff) and proxy support.
 * <p>
 * Production clients share one app-wide {@link OpenLibraryCache}: found and not-found results are kept for an hour
 * (never errors), so running the operation again, or searching the same title again, sends no request for them. They
 * also share one {@link HttpClient} per request rate, so the delay between requests holds across runs. Instances are
 * cheap and can be used from several threads. The caller does the batching: pass at most {@link #MAX_BATCH_SIZE}
 * identifiers per call, and check for cancellation between calls.
 * <p>
 * Configuration:
 * <ul>
 * <li>Java system property {@value #BASE_URL_PROPERTY} overrides the base URL (default {@value #DEFAULT_BASE_URL}),
 * e.g. to point a running OpenRefine at a mock server.</li>
 * <li>User preference {@value #CONTACT_PREFERENCE} holds the user's contact email. When set, it is sent in the
 * User-Agent header and requests may be sent faster, as Open Library asks. It is read from the preference store only,
 * never stored in an operation's JSON.</li>
 * </ul>
 */
public class OpenLibraryClient {

    static final Logger logger = LoggerFactory.getLogger("openlibrary-client");

    public static final String DEFAULT_BASE_URL = "https://openlibrary.org";
    /** Java system property that overrides the base URL. */
    public static final String BASE_URL_PROPERTY = "refine.openlibrary.url";
    /** Preference-store key holding the user's contact email for the User-Agent header. */
    public static final String CONTACT_PREFERENCE = "openlibrary.contact";

    /** Maximum number of identifiers in one call to {@link #fetchByIsbns} or {@link #fetchByEditionKeys}. */
    public static final int MAX_BATCH_SIZE = 50;
    /** Largest {@code limit} for {@link #searchByTitle}. A picker needs far fewer; big responses are slow. */
    public static final int MAX_SEARCH_LIMIT = 100;
    /** Connect and read timeout of the production clients' {@link HttpClient}, in seconds. */
    public static final int TIMEOUT_SECONDS = 30;
    /** Delay between requests when a contact is set (Open Library allows 3 requests/second then). */
    public static final int DELAY_WITH_CONTACT_MS = 350;
    /** Delay between requests without a contact (Open Library allows 1 request/second then). */
    public static final int DELAY_WITHOUT_CONTACT_MS = 1000;

    /** Maximum number of characters of a response body kept in an {@link OpenLibraryException}. */
    static final int MAX_SNIPPET_LENGTH = 500;
    /** Maximum length of the contact string put in the User-Agent header; a longer contact is not sent. */
    static final int MAX_CONTACT_LENGTH = 200;

    /**
     * Fields the Search API is asked for: the work fields of {@link BookCandidate}, and the fields of the one edition
     * per work that Open Library picks ({@code editions.*}).
     */
    static final String SEARCH_FIELDS = "key,title,author_name,first_publish_year,edition_count,readinglog_count,"
            + "editions,editions.key,editions.publish_date,editions.publisher,editions.language";
    /** Language code as Open Library writes it (MARC, e.g. eng, spa, chi): three lowercase ASCII letters. */
    private static final Pattern LANGUAGE_CODE = Pattern.compile("[a-z]{3}");
    /** First four-digit year between 1000 and 2099 that is not part of a longer number. */
    private static final Pattern YEAR = Pattern.compile("(?<!\\d)(1\\d{3}|20\\d{2})(?!\\d)");
    /**
     * Anything that is not printable ASCII, plus characters that would break the User-Agent comment syntax. A contact
     * containing one is not sent.
     */
    private static final Pattern UNSAFE_CONTACT_CHARS = Pattern.compile("[^\\x20-\\x7E]|[()\\\\]");
    /** OpenRefine's JSON mapper, but a body with anything after the JSON value (e.g. "{} <html>") is rejected. */
    private static final ObjectReader STRICT_JSON = ParsingUtilities.mapper.reader()
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    /** The production clients' {@link HttpClient}s, by delay between requests (see {@link #sharedHttpClient}). */
    private static final ConcurrentMap<Integer, HttpClient> SHARED_HTTP_CLIENTS = new ConcurrentHashMap<>();

    private final String baseUrl;
    private final String userAgent;
    private final HttpClient httpClient;
    private final OpenLibraryCache cache;

    /**
     * Production client: base URL from {@value #BASE_URL_PROPERTY} (falling back to {@value #DEFAULT_BASE_URL}),
     * contact from the {@value #CONTACT_PREFERENCE} preference (read each time a client is made), the app-wide cache,
     * and the app-wide {@link HttpClient} for the request rate the contact allows ({@value #TIMEOUT_SECONDS} s
     * timeout).
     */
    public OpenLibraryClient() {
        this(baseUrlFromSystemProperty(), readContactPreference());
    }

    /**
     * Client for the given base URL and contact, configured like the production one: it uses the app-wide cache, and
     * the app-wide {@link HttpClient} for the request rate the contact allows.
     *
     * @param baseUrl
     *            e.g. {@code https://openlibrary.org} or a mock server's URL
     * @param contact
     *            the user's contact email, or {@code null} / blank for none
     */
    public OpenLibraryClient(String baseUrl, String contact) {
        this(baseUrl, contact, sharedHttpClient(contact), OpenLibraryCache.shared());
    }

    /**
     * Client with full control over the HTTP layer, for tests (e.g. no delay, a short timeout, fast retries). It has no
     * cache, so every call sends a request.
     *
     * @param baseUrl
     *            e.g. {@code https://openlibrary.org} or a mock server's URL
     * @param contact
     *            the user's contact email, or {@code null} / blank for none
     * @param httpClient
     *            HTTP client to send requests with
     */
    public OpenLibraryClient(String baseUrl, String contact, HttpClient httpClient) {
        this(baseUrl, contact, httpClient, OpenLibraryCache.disabled());
    }

    /**
     * Client with full control over the HTTP layer and the cache, for tests: pass {@code new OpenLibraryCache()} to
     * test caching without sharing the app-wide cache.
     *
     * @param baseUrl
     *            e.g. {@code https://openlibrary.org} or a mock server's URL
     * @param contact
     *            the user's contact email, or {@code null} / blank for none
     * @param httpClient
     *            HTTP client to send requests with
     * @param cache
     *            where found and not-found results are kept
     */
    public OpenLibraryClient(String baseUrl, String contact, HttpClient httpClient, OpenLibraryCache cache) {
        if (httpClient == null) {
            throw new IllegalArgumentException("httpClient must not be null");
        }
        if (cache == null) {
            throw new IllegalArgumentException("cache must not be null");
        }
        this.cache = cache;
        this.baseUrl = normalizeBaseUrl(baseUrl);
        String cleanContact = sanitizeContact(contact);
        if (cleanContact == null && contact != null && !trimSpaces(contact).isEmpty()) {
            // never log the contact itself
            logger.warn("Open Library contact not sent: it must be printable ASCII without ( ) \\ and at most "
                    + MAX_CONTACT_LENGTH + " characters");
        }
        this.userAgent = cleanContact == null ? RefineServlet.getUserAgent()
                : RefineServlet.getUserAgent() + " (" + cleanContact + ")";
        this.httpClient = httpClient;
    }

    /** Base URL requests are sent to, without a trailing slash. */
    public String getBaseUrl() {
        return baseUrl;
    }

    /**
     * Looks up a batch of ISBNs with the Books API, in one request.
     * <p>
     * ISBNs must already be cleaned by the caller: digits only, with an uppercase {@code X} allowed as the last
     * character of an ISBN-10, and no hyphens or spaces. The checksum is not verified here.
     *
     * @param isbns
     *            at most {@link #MAX_BATCH_SIZE} entries (counted before removing duplicates)
     * @return an unmodifiable map, in input order without duplicates, with an entry for every ISBN passed: its
     *         {@link BookDetails}, or {@code null} if Open Library has no record for it. Empty input gives an empty map
     *         and sends no request.
     * @throws IllegalArgumentException
     *             if the list is null, too long, or contains anything that is not a clean ISBN. This is a bug in the
     *             caller, not a network problem.
     * @throws OpenLibraryException
     *             if the whole request failed. If the calling thread is interrupted before or during the call, the kind
     *             is {@link Kind#INTERRUPTED}, any response is discarded and the interrupt flag stays set.
     */
    public Map<String, BookDetails> fetchByIsbns(List<String> isbns) throws OpenLibraryException {
        return fetchBatch(isbns, Identifier.ISBN);
    }

    /**
     * Searches works by title with the Search API, in one request.
     * <p>
     * Each candidate is a work plus the one edition of it that {@code preference} picks (Open Library picks it in the
     * same request). Candidates come in Open Library's relevance order. A work without an edition that can be fetched
     * is left out, so there can be fewer than {@code limit} candidates.
     *
     * @param title
     *            book title as it appears in the user's data; spaces at both ends are ignored
     * @param preference
     *            which edition to pick for each work
     * @param languageCode
     *            three lowercase letters such as {@code eng} (Open Library's MARC codes, e.g. {@code chi} for Chinese)
     *            to only find works and editions in that language, or {@code null} or blank for any language
     * @param limit
     *            maximum number of works to ask for, from 1 to {@link #MAX_SEARCH_LIMIT}
     * @return an unmodifiable list of candidates, empty if nothing matches
     * @throws IllegalArgumentException
     *             if the title is null or blank, the preference is null, the language code is not three lowercase ASCII
     *             letters, or the limit is out of range. This is a bug in the caller, not a network problem.
     * @throws OpenLibraryException
     *             if the request failed, with the same kinds as {@link #fetchByIsbns} and a batch size of 1
     */
    public List<BookCandidate> searchByTitle(String title, EditionPreference preference, String languageCode, int limit)
            throws OpenLibraryException {
        if (title == null) {
            throw new IllegalArgumentException("title must not be null");
        }
        String cleanTitle = trimSpaces(title);
        if (cleanTitle.isEmpty()) {
            throw new IllegalArgumentException("title must not be blank");
        }
        if (preference == null) {
            throw new IllegalArgumentException("preference must not be null");
        }
        boolean anyLanguage = languageCode == null || trimSpaces(languageCode).isEmpty();
        if (!anyLanguage && !LANGUAGE_CODE.matcher(languageCode).matches()) {
            throw new IllegalArgumentException("Not a language code of three lowercase letters such as eng "
                    + "(null or blank for any language): '" + languageCode + "'");
        }
        if (limit < 1 || limit > MAX_SEARCH_LIMIT) {
            throw new IllegalArgumentException("limit must be from 1 to " + MAX_SEARCH_LIMIT + ", got " + limit);
        }

        StringBuilder url = new StringBuilder(baseUrl)
                .append("/search.json?title=").append(URLEncoder.encode(cleanTitle, StandardCharsets.UTF_8))
                .append("&fields=").append(SEARCH_FIELDS);
        if (preference.getSortParameter() != null) {
            url.append("&editions.sort=").append(preference.getSortParameter());
        }
        if (!anyLanguage) {
            url.append("&language=").append(languageCode);
        }
        url.append("&limit=").append(limit);
        String searchUrl = url.toString();

        failIfInterrupted(searchUrl, 1);
        List<Object> key = OpenLibraryCache.searchKey(baseUrl, cleanTitle, preference, anyLanguage ? "" : languageCode,
                limit);
        List<BookCandidate> cached = cache.getCandidates(key);
        if (cached != null) {
            return cached;
        }
        List<BookCandidate> candidates = parseCandidates(get(searchUrl, 1), searchUrl);
        cache.putCandidates(key, candidates);
        return candidates;
    }

    /**
     * Reads a Search API response: a JSON object whose {@code docs} array holds one object per work, in relevance
     * order.
     */
    private static List<BookCandidate> parseCandidates(Response response, String url) throws OpenLibraryException {
        JsonNode root = readJson(response, url, 1);
        JsonNode docs = root != null && root.isObject() ? root.get("docs") : null;
        if (docs == null || !docs.isArray()) {
            throw fail(new OpenLibraryException(Kind.BAD_RESPONSE, response.status, url, 1, snippet(response.body),
                    "expected a JSON object with a docs array", null));
        }
        List<BookCandidate> candidates = new ArrayList<>();
        for (JsonNode work : docs) {
            if (!work.isObject()) {
                throw fail(new OpenLibraryException(Kind.BAD_RESPONSE, response.status, url, 1,
                        snippet(response.body), "a search result is not a JSON object", null));
            }
            BookCandidate candidate = parseCandidate(work);
            if (candidate != null) {
                candidates.add(candidate);
            }
        }
        return Collections.unmodifiableList(candidates);
    }

    /**
     * Maps one Search API result (a work, with the edition Open Library picked in {@code editions.docs}) to a
     * {@link BookCandidate}, using only what Open Library states:
     * <ul>
     * <li>work and edition keys without their {@code /works/} and {@code /books/} prefixes;</li>
     * <li>title: trimmed (including Unicode and no-break spaces), else empty;</li>
     * <li>author names: the non-blank entries of {@code author_name}, trimmed, in order (not de-duplicated);</li>
     * <li>first publish year, edition count and reader count ({@code readinglog_count}): whole numbers, else
     * {@code null}; counts must not be negative;</li>
     * <li>edition publish date, publisher and language: the first non-blank entry, trimmed, else empty. The publish
     * date is free text, as in the Books API.</li>
     * </ul>
     *
     * @return the candidate, or {@code null} if the work has no edition whose key is a clean edition key (so that
     *         {@link #fetchByEditionKeys} would accept it)
     */
    static BookCandidate parseCandidate(JsonNode work) {
        JsonNode editions = work.get("editions");
        JsonNode editionDocs = editions != null && editions.isObject() ? editions.get("docs") : null;
        if (editionDocs == null || !editionDocs.isArray()) {
            return null;
        }
        for (JsonNode edition : editionDocs) {
            String editionKey = edition.isObject() ? withoutPrefix(text(edition.get("key")), "/books/") : "";
            if (Identifier.EDITION_KEY.shape.matcher(editionKey).matches()) {
                Integer editionCount = wholeNumber(work.get("edition_count"));
                Integer readerCount = wholeNumber(work.get("readinglog_count"));
                return new BookCandidate(
                        withoutPrefix(text(work.get("key")), "/works/"),
                        text(work.get("title")),
                        names(work.get("author_name")),
                        wholeNumber(work.get("first_publish_year")),
                        editionCount == null || editionCount < 0 ? null : editionCount,
                        readerCount == null || readerCount < 0 ? null : readerCount,
                        editionKey,
                        firstText(edition.get("publish_date")),
                        firstText(edition.get("publisher")),
                        firstText(edition.get("language")));
            }
        }
        return null;
    }

    /**
     * Looks up a batch of Open Library edition ids (e.g. {@code OL6363476M}, from
     * {@link BookCandidate#getEditionKey()}) with the Books API, in one request. It works exactly like
     * {@link #fetchByIsbns}, with {@code OLID:} bibkeys, and gives the same {@link BookDetails} for the same record.
     * <p>
     * Edition ids must be clean: {@code OL}, ASCII digits, {@code M}, without the {@code /books/} prefix or spaces.
     *
     * @param editionKeys
     *            at most {@link #MAX_BATCH_SIZE} entries (counted before removing duplicates)
     * @return an unmodifiable map, in input order without duplicates, with an entry for every edition id passed: its
     *         {@link BookDetails}, or {@code null} if Open Library has no record for it. Empty input gives an empty map
     *         and sends no request.
     * @throws IllegalArgumentException
     *             if the list is null, too long, or contains anything that is not a clean edition id. This is a bug in
     *             the caller, not a network problem.
     * @throws OpenLibraryException
     *             if the whole request failed, as for {@link #fetchByIsbns}
     */
    public Map<String, BookDetails> fetchByEditionKeys(List<String> editionKeys) throws OpenLibraryException {
        return fetchBatch(editionKeys, Identifier.EDITION_KEY);
    }

    /** The kinds of identifier that the Books API is asked about, with their shape and bibkey prefix. */
    private enum Identifier {

        /** ISBN-10 (nine digits then a digit or uppercase X) or ISBN-13 (thirteen digits). Shape only, no checksum. */
        ISBN("isbns", "ISBNs", "ISBN:", Pattern.compile("\\d{9}[\\dX]|\\d{13}"),
                "Not a clean ISBN (10 or 13 characters, digits only, uppercase X allowed last in an ISBN-10)"),
        /** Open Library edition id: OL, digits, M. */
        EDITION_KEY("editionKeys", "edition keys", "OLID:", Pattern.compile("OL\\d+M"),
                "Not a clean Open Library edition key (OL, digits, M, e.g. OL6363476M)");

        final String parameterName;
        final String plural;
        final String bibkeyPrefix;
        final Pattern shape;
        final String shapeMessage;

        Identifier(String parameterName, String plural, String bibkeyPrefix, Pattern shape, String shapeMessage) {
            this.parameterName = parameterName;
            this.plural = plural;
            this.bibkeyPrefix = bibkeyPrefix;
            this.shape = shape;
            this.shapeMessage = shapeMessage;
        }
    }

    /**
     * The shared path of {@link #fetchByIsbns} and {@link #fetchByEditionKeys}: checks the input, removes duplicates,
     * takes what it can from the cache and sends one Books API request for the rest.
     */
    private Map<String, BookDetails> fetchBatch(List<String> ids, Identifier kind) throws OpenLibraryException {
        if (ids == null) {
            throw new IllegalArgumentException(kind.parameterName + " must not be null");
        }
        if (ids.size() > MAX_BATCH_SIZE) {
            throw new IllegalArgumentException(
                    "At most " + MAX_BATCH_SIZE + " " + kind.plural + " per call, got " + ids.size());
        }
        Set<String> unique = new LinkedHashSet<>();
        for (String id : ids) {
            if (id == null || !kind.shape.matcher(id).matches()) {
                throw new IllegalArgumentException(kind.shapeMessage + ": '" + id + "'");
            }
            unique.add(id);
        }

        Map<String, BookDetails> result = new LinkedHashMap<>();
        if (unique.isEmpty()) {
            return Collections.unmodifiableMap(result);
        }
        List<String> allBibkeys = new ArrayList<>(unique.size());
        for (String id : unique) {
            allBibkeys.add(kind.bibkeyPrefix + id);
        }
        // A cancel counts even when everything is cached, so a cached call behaves like any other
        failIfInterrupted(booksUrl(allBibkeys), allBibkeys.size());

        Map<String, Optional<BookDetails>> cached = new HashMap<>();
        List<String> missing = new ArrayList<>();
        for (String bibkey : allBibkeys) {
            Optional<BookDetails> hit = cache.getDetails(OpenLibraryCache.detailsKey(baseUrl, bibkey));
            if (hit != null) {
                cached.put(bibkey, hit);
            } else {
                missing.add(bibkey);
            }
        }
        Map<String, BookDetails> fetched = missing.isEmpty() ? Collections.emptyMap() : fetchBibkeys(missing);
        // only now that the whole request worked: an error is never cached
        for (String bibkey : missing) {
            cache.putDetails(OpenLibraryCache.detailsKey(baseUrl, bibkey), fetched.get(bibkey));
        }

        for (String id : unique) {
            String bibkey = kind.bibkeyPrefix + id;
            Optional<BookDetails> hit = cached.get(bibkey);
            result.put(id, hit != null ? hit.orElse(null) : fetched.get(bibkey));
        }
        return Collections.unmodifiableMap(result);
    }

    /** Books API URL for the given bibkeys, e.g. {@code ISBN:9780261102217} or {@code OLID:OL6363476M}. */
    private String booksUrl(List<String> bibkeys) {
        // Not URL-encoded on purpose: ":" and "," are allowed in a query string (RFC 3986), Open Library's own examples
        // write bibkeys=ISBN:...,ISBN:... this way, and the identifiers were checked to be only ASCII letters and
        // digits.
        return baseUrl + "/api/books?bibkeys=" + String.join(",", bibkeys) + "&format=json&jscmd=data";
    }

    /**
     * Sends one Books API request for the given bibkeys and parses the result. Keys that Open Library leaves out of its
     * response are absent from the returned map.
     */
    private Map<String, BookDetails> fetchBibkeys(List<String> bibkeys) throws OpenLibraryException {
        String url = booksUrl(bibkeys);
        Response response = get(url, bibkeys.size());
        int status = response.status;
        String body = response.body;
        JsonNode root = readJson(response, url, bibkeys.size());
        if (root == null || !root.isObject()) {
            throw fail(new OpenLibraryException(Kind.BAD_RESPONSE, status, url, bibkeys.size(), snippet(body),
                    "expected a JSON object keyed by bibkey", null));
        }

        Map<String, BookDetails> details = new LinkedHashMap<>();
        for (String bibkey : bibkeys) {
            JsonNode record = root.get(bibkey);
            if (record == null) {
                // Open Library leaves unknown keys out; an explicit JSON null is not a record and is rejected below
                continue;
            }
            if (!record.isObject()) {
                throw fail(new OpenLibraryException(Kind.BAD_RESPONSE, status, url, bibkeys.size(), snippet(body),
                        "record for " + bibkey + " is not a JSON object", null));
            }
            details.put(bibkey, parseBookDetails(record));
        }
        return details;
    }

    /** Parses a 2xx response body as one JSON value (or {@code null} for an empty body), or throws BAD_RESPONSE. */
    private static JsonNode readJson(Response response, String url, int batchSize) throws OpenLibraryException {
        String body = response.body;
        // JSON may start with a byte order mark (RFC 8259 lets parsers ignore it), e.g. from a proxy or a saved file
        String json = body.startsWith("﻿") ? body.substring(1) : body;
        try {
            return STRICT_JSON.readTree(json);
        } catch (JsonProcessingException e) {
            throw fail(new OpenLibraryException(Kind.BAD_RESPONSE, response.status, url, batchSize, snippet(body),
                    "response is not valid JSON", e));
        }
    }

    /** Status and body of a 2xx response. (Not a record: the build's javadoc step runs with -source 11.) */
    private static final class Response {

        final int status;
        final String body;

        Response(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }

    /** GETs the URL and returns a 2xx response, or throws a classified {@link OpenLibraryException}. */
    private Response get(String url, int batchSize) throws OpenLibraryException {
        failIfInterrupted(url, batchSize);
        Header[] headers = new Header[] {
                new BasicHeader(HttpHeaders.USER_AGENT, userAgent),
                new BasicHeader(HttpHeaders.ACCEPT, "application/json")
        };
        int[] statusSeen = new int[1];
        String body;
        try {
            body = httpClient.getResponse(url, headers, response -> {
                int status = response.getCode();
                statusSeen[0] = status;
                String text;
                try {
                    HttpEntity entity = response.getEntity();
                    text = entity == null ? "" : EntityUtils.toString(entity, StandardCharsets.UTF_8);
                } catch (ParseException | IllegalArgumentException e) {
                    // IllegalArgumentException: a charset that is not even a legal name, such as charset='utf-8'
                    // (IllegalCharsetNameException). A legal but unknown name is read as UTF-8 by EntityUtils.
                    throw new UnreadableBodyException(status, e);
                }
                if (status >= 200 && status < 300) {
                    return text;
                }
                throw new HttpStatusException(status, snippet(text));
            });
        } catch (HttpStatusException e) {
            Kind kind = e.status == 429 ? Kind.RATE_LIMITED : (e.status >= 500 ? Kind.SERVER_ERROR : Kind.HTTP_ERROR);
            throw fail(new OpenLibraryException(kind, e.status, url, batchSize, e.snippet, null, e));
        } catch (UnreadableBodyException e) {
            throw fail(new OpenLibraryException(Kind.BAD_RESPONSE, e.status, url, batchSize, null,
                    "response body could not be read", e));
        } catch (SocketTimeoutException e) {
            // also covers Apache's ConnectTimeoutException
            throw fail(new OpenLibraryException(Kind.TIMEOUT, null, url, batchSize, null, e.toString(), e));
        } catch (InterruptedIOException | ClosedByInterruptException e) {
            Thread.currentThread().interrupt();
            throw fail(new OpenLibraryException(Kind.INTERRUPTED, null, url, batchSize, null, e.toString(), e));
        } catch (IOException e) {
            if (Thread.currentThread().isInterrupted()) {
                throw fail(new OpenLibraryException(Kind.INTERRUPTED, null, url, batchSize, null, e.toString(), e));
            }
            throw fail(new OpenLibraryException(Kind.CONNECTION_FAILED, null, url, batchSize, null, e.toString(), e));
        }
        // Blocking socket reads ignore interrupts, so a cancel during the request only shows up here
        if (Thread.currentThread().isInterrupted()) {
            throw fail(new OpenLibraryException(Kind.INTERRUPTED, null, url, batchSize, null,
                    "interrupted while the request was in flight; the response is discarded", null));
        }
        return new Response(statusSeen[0], body);
    }

    /** Throws {@link Kind#INTERRUPTED}, keeping the interrupt flag, if the calling thread was interrupted. */
    private static void failIfInterrupted(String url, int batchSize) throws OpenLibraryException {
        if (Thread.currentThread().isInterrupted()) {
            throw fail(new OpenLibraryException(Kind.INTERRUPTED, null, url, batchSize, null,
                    "interrupted before the request was sent", null));
        }
    }

    /** Logs the failure with all its details (never request headers, which contain the user's contact). */
    private static OpenLibraryException fail(OpenLibraryException e) {
        if (e.getKind() == Kind.INTERRUPTED) {
            logger.info(e.getMessage());
        } else if (e.getResponseSnippet() != null) {
            logger.warn("{} [response starts with: {}]", e.getMessage(), e.getResponseSnippet());
        } else {
            logger.warn(e.getMessage());
        }
        if (e.getCause() != null) {
            logger.debug("Cause of the Open Library failure", e.getCause());
        }
        return e;
    }

    /**
     * Maps one Books API record ({@code jscmd=data}) to {@link BookDetails}, using only what Open Library states:
     * <ul>
     * <li>author / publisher: the first entry of {@code authors} / {@code publishers} that has a non-blank
     * {@code name}, trimmed (including Unicode and no-break spaces), else empty;</li>
     * <li>year: the first four-digit year between 1000 and 2099 in the free-text {@code publish_date}, else empty;</li>
     * <li>page count: {@code number_of_pages} if it is a positive whole number (also when written as e.g.
     * {@code 208.0}), else {@code null} ({@code pagination} is ignored);</li>
     * <li>subjects: the non-blank {@code name}s of {@code subjects}, trimmed, in order;</li>
     * <li>title: the {@code title} text, trimmed, else empty ({@code subtitle} is not added);</li>
     * <li>ISBN-13: see {@link #isbn13}.</li>
     * </ul>
     */
    static BookDetails parseBookDetails(JsonNode record) {
        String author = firstName(record.get("authors"));
        String publisher = firstName(record.get("publishers"));

        JsonNode date = record.get("publish_date");
        String year = date != null && date.isValueNode() && !date.isNull() ? extractYear(date.asText()) : "";

        Integer pages = wholeNumber(record.get("number_of_pages"));
        Integer pageCount = pages != null && pages > 0 ? pages : null;

        return new BookDetails(author, publisher, year, pageCount, names(record.get("subjects")),
                text(record.get("title")), isbn13(record.get("identifiers")));
    }

    /**
     * The edition's ISBN-13 from a Books API {@code identifiers} object: the first entry of {@code isbn_13} that
     * {@link IsbnCleaner} finds valid, else the first valid entry of {@code isbn_10} converted to ISBN-13, else "". An
     * entry with a wrong check digit is skipped: Open Library does not check them.
     */
    static String isbn13(JsonNode identifiers) {
        if (identifiers == null || !identifiers.isObject()) {
            return "";
        }
        List<String> entries = names(identifiers.get("isbn_13"));
        entries.addAll(names(identifiers.get("isbn_10")));
        for (String entry : entries) {
            String isbn13 = IsbnCleaner.toIsbn13(entry);
            if (isbn13 != null) {
                return isbn13;
            }
        }
        return "";
    }

    /**
     * A JSON number that is a whole number and fits in an {@code int}, also when written as a decimal (e.g.
     * {@code 208.0}, from data that went through a spreadsheet); else {@code null}.
     */
    private static Integer wholeNumber(JsonNode node) {
        if (node == null || !node.isNumber()) {
            return null;
        }
        if (node.isIntegralNumber()) {
            return node.canConvertToInt() ? node.intValue() : null;
        }
        double value = node.doubleValue();
        if (value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE && value == Math.rint(value)) {
            return (int) value;
        }
        return null;
    }

    /** The trimmed text of a JSON string, else "". */
    private static String text(JsonNode node) {
        return node != null && node.isTextual() ? trimSpaces(node.asText()) : "";
    }

    /** The trimmed text of a JSON string, or the first non-blank string of an array, else "". */
    private static String firstText(JsonNode node) {
        return node != null && node.isTextual() ? trimSpaces(node.asText()) : firstName(node);
    }

    private static String withoutPrefix(String text, String prefix) {
        return text.startsWith(prefix) ? text.substring(prefix.length()) : text;
    }

    /** First four-digit year between 1000 and 2099 in the text that is not part of a longer number, or "". */
    static String extractYear(String publishDate) {
        if (publishDate == null) {
            return "";
        }
        Matcher m = YEAR.matcher(publishDate);
        return m.find() ? m.group(1) : "";
    }

    private static String firstName(JsonNode array) {
        List<String> all = names(array);
        return all.isEmpty() ? "" : all.get(0);
    }

    /** Non-blank names from an array of {@code {"name": ...}} objects (or plain strings), trimmed, in order. */
    private static List<String> names(JsonNode array) {
        List<String> names = new ArrayList<>();
        if (array == null || !array.isArray()) {
            return names;
        }
        for (JsonNode entry : array) {
            JsonNode name = entry.isObject() ? entry.get("name") : entry;
            if (name != null && name.isTextual()) {
                String clean = trimSpaces(name.asText());
                if (!clean.isEmpty()) {
                    names.add(clean);
                }
            }
        }
        return names;
    }

    /**
     * Trims whitespace and Unicode space characters, including the no-break spaces that {@link String#trim()} and
     * {@link String#strip()} keep (U+00A0, U+2007, U+202F), which data copied from web pages often contains.
     */
    private static String trimSpaces(String text) {
        int start = 0;
        int end = text.length();
        while (start < end && isSpace(text.charAt(start))) {
            start++;
        }
        while (end > start && isSpace(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(start, end);
    }

    private static boolean isSpace(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c);
    }

    /**
     * Checks a user-supplied contact for the User-Agent header. Spaces at both ends are trimmed. A contact that would
     * have to be changed in any other way (a character that is not printable ASCII or that would break the header's
     * comment syntax, or more than {@value #MAX_CONTACT_LENGTH} characters) is not sent at all: a changed address can
     * be someone else's (e.g. {@code josé@} would become {@code jos@}).
     *
     * @return the trimmed contact, or {@code null} if it is blank or cannot be sent unchanged
     */
    static String sanitizeContact(String contact) {
        if (contact == null) {
            return null;
        }
        String clean = trimSpaces(contact);
        if (clean.isEmpty() || clean.length() > MAX_CONTACT_LENGTH || UNSAFE_CONTACT_CHARS.matcher(clean).find()) {
            return null;
        }
        return clean;
    }

    /** Delay between requests that Open Library's rate limit allows for this contact. */
    static int delayForContact(String contact) {
        return sanitizeContact(contact) == null ? DELAY_WITHOUT_CONTACT_MS : DELAY_WITH_CONTACT_MS;
    }

    /**
     * The app-wide {@link HttpClient} for the delay this contact allows. There is one per delay (with a contact, and
     * without), so that the spacing between requests holds across clients: two runs started back to back, or a title
     * search while an operation runs, share one throttle.
     */
    static HttpClient sharedHttpClient(String contact) {
        return SHARED_HTTP_CLIENTS.computeIfAbsent(delayForContact(contact), OpenLibraryClient::newHttpClient);
    }

    /** A new {@link HttpClient} as production clients use it, with the given delay between requests. */
    static HttpClient newHttpClient(int delay) {
        return new HttpClient(delay, Math.max(delay, 200), TIMEOUT_SECONDS);
    }

    static String normalizeBaseUrl(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("baseUrl must not be blank");
        }
        String url = baseUrl.trim();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            throw new IllegalArgumentException("baseUrl must start with http:// or https://, got '" + baseUrl + "'");
        }
        // Reject now what would otherwise fail on the first request: a space pasted into the host name, a port that
        // is not a number or out of range. HttpHost.create applies the same checks the HTTP layer will.
        URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("baseUrl is not a valid URL: '" + baseUrl + "' (" + e.getReason() + ")",
                    e);
        }
        if (uri.getHost() == null) {
            throw new IllegalArgumentException("baseUrl has no valid host name: '" + baseUrl + "'");
        }
        try {
            HttpHost.create(uri);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("baseUrl is not usable: '" + baseUrl + "' (" + e.getMessage() + ")", e);
        }
        return url;
    }

    private static String baseUrlFromSystemProperty() {
        String url = System.getProperty(BASE_URL_PROPERTY);
        if (url == null || url.isBlank()) {
            return DEFAULT_BASE_URL;
        }
        try {
            return normalizeBaseUrl(url);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(
                    "Invalid Java system property " + BASE_URL_PROPERTY + "='" + url + "': " + e.getMessage(), e);
        }
    }

    /** The {@value #CONTACT_PREFERENCE} preference, or {@code null} if unset or OpenRefine isn't initialised. */
    static String readContactPreference() {
        ProjectManager projectManager = ProjectManager.singleton;
        if (projectManager == null) {
            return null;
        }
        PreferenceStore store = projectManager.getPreferenceStore();
        if (store == null) {
            return null;
        }
        Object value = store.get(CONTACT_PREFERENCE);
        return value instanceof String ? (String) value : null;
    }

    static String snippet(String body) {
        if (body == null) {
            return null;
        }
        if (body.length() <= MAX_SNIPPET_LENGTH) {
            return body;
        }
        // never end on the first half of a character outside the BMP (e.g. an emoji)
        int end = Character.isHighSurrogate(body.charAt(MAX_SNIPPET_LENGTH - 1)) ? MAX_SNIPPET_LENGTH - 1
                : MAX_SNIPPET_LENGTH;
        return body.substring(0, end);
    }

    /** Non-2xx response, carried out of the response handler. */
    private static class HttpStatusException extends IOException {

        private static final long serialVersionUID = 1L;
        final int status;
        final String snippet;

        HttpStatusException(int status, String snippet) {
            super("HTTP " + status);
            this.status = status;
            this.snippet = snippet;
        }
    }

    /** Response body that could not be decoded, carried out of the response handler. */
    private static class UnreadableBodyException extends IOException {

        private static final long serialVersionUID = 1L;
        final int status;

        UnreadableBodyException(int status, Throwable cause) {
            super("Unreadable response body (HTTP " + status + ")", cause);
            this.status = status;
        }
    }
}
