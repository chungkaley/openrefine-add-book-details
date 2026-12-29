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

/**
 * A whole Open Library request failed. Carries as much detail as is known, for logs and tests; user-facing code should
 * show something simpler (e.g. "Network error").
 * <p>
 * A book that simply isn't in Open Library is <em>not</em> an exception: it comes back as a {@code null} value.
 */
public class OpenLibraryException extends Exception {

    private static final long serialVersionUID = 1L;

    /** What went wrong. */
    public enum Kind {
        /** No response within the timeout (connect or read). */
        TIMEOUT,
        /** Could not connect, the host is unknown, or the connection broke. */
        CONNECTION_FAILED,
        /** HTTP 429 that was still failing after {@code HttpClient}'s retries. */
        RATE_LIMITED,
        /** HTTP 5xx that was still failing after {@code HttpClient}'s retries (503) or that is not retried. */
        SERVER_ERROR,
        /** Any other non-2xx status. Unknown ISBNs come back as 200, so this usually means a wrong URL. */
        HTTP_ERROR,
        /** 2xx response whose body is not the JSON we expected. */
        BAD_RESPONSE,
        /** The calling thread was interrupted, e.g. because the user cancelled the operation. Not a failure. */
        INTERRUPTED
    }

    private final Kind kind;
    private final Integer statusCode;
    private final String url;
    private final int batchSize;
    private final String responseSnippet;

    /**
     * @param kind
     *            what went wrong, required
     * @param statusCode
     *            HTTP status, or {@code null} if no response was received
     * @param url
     *            request URL (it contains only identifiers, never the user's contact details)
     * @param batchSize
     *            number of distinct identifiers in the failed request
     * @param responseSnippet
     *            first characters of the response body, or {@code null}
     * @param detail
     *            short human-readable description
     * @param cause
     *            underlying exception, or {@code null}
     */
    public OpenLibraryException(Kind kind, Integer statusCode, String url, int batchSize, String responseSnippet,
            String detail, Throwable cause) {
        super(buildMessage(kind, statusCode, url, batchSize, detail), cause);
        if (kind == null) {
            throw new IllegalArgumentException("kind is required");
        }
        this.kind = kind;
        this.statusCode = statusCode;
        this.url = url;
        this.batchSize = batchSize;
        this.responseSnippet = responseSnippet;
    }

    private static String buildMessage(Kind kind, Integer statusCode, String url, int batchSize, String detail) {
        StringBuilder sb = new StringBuilder("Open Library request failed: ").append(kind);
        if (statusCode != null) {
            sb.append(" (HTTP ").append(statusCode).append(')');
        }
        if (detail != null && !detail.isEmpty()) {
            sb.append(" - ").append(detail);
        }
        sb.append(" [batch of ").append(batchSize).append(", url ").append(url).append(']');
        return sb.toString();
    }

    public Kind getKind() {
        return kind;
    }

    /** HTTP status code, or {@code null} if no response was received. */
    public Integer getStatusCode() {
        return statusCode;
    }

    public String getUrl() {
        return url;
    }

    /** Number of distinct identifiers in the failed request. */
    public int getBatchSize() {
        return batchSize;
    }

    /** First characters of the response body (for {@link Kind#BAD_RESPONSE} and HTTP errors), or {@code null}. */
    public String getResponseSnippet() {
        return responseSnippet;
    }

    /**
     * True when Open Library itself seems unreachable or broken ({@link Kind#TIMEOUT}, {@link Kind#CONNECTION_FAILED},
     * {@link Kind#SERVER_ERROR}), so that a caller can stop after several such failures in a row instead of waiting on
     * every remaining batch.
     */
    public boolean isServiceUnavailable() {
        return kind == Kind.TIMEOUT || kind == Kind.CONNECTION_FAILED || kind == Kind.SERVER_ERROR;
    }
}
