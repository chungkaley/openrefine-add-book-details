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

import java.text.Normalizer;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

import org.apache.commons.validator.routines.ISBNValidator;

/**
 * Tidies and validates the ISBN found in a cell value.
 */
public final class IsbnCleaner {

    public enum Kind {
        BLANK, INVALID, VALID
    }

    /**
     * The outcome of checking one cell. {@code isbn} is the clean ISBN-10 or ISBN-13 for {@link Kind#VALID}, null
     * otherwise. Immutable.
     */
    public static final class Result {

        private final Kind kind;
        private final String isbn;

        public Result(Kind kind, String isbn) {
            this.kind = kind;
            this.isbn = isbn;
        }

        public Kind kind() {
            return kind;
        }

        public String isbn() {
            return isbn;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof Result)) {
                return false;
            }
            Result that = (Result) other;
            return kind == that.kind && Objects.equals(isbn, that.isbn);
        }

        @Override
        public int hashCode() {
            return Objects.hash(kind, isbn);
        }

        @Override
        public String toString() {
            return "Result[kind=" + kind + ", isbn=" + isbn + "]";
        }
    }

    // false: keep an ISBN-10 as an ISBN-10
    private static final ISBNValidator VALIDATOR = ISBNValidator.getInstance(false);
    // "ISBN", optionally "-10"/"13" etc. only when followed by a separator, then spaces/colons
    private static final Pattern LABEL = Pattern.compile("^ISBN(?:[\\p{Pd}\\s]?1[03](?=[\\s:\\p{Pd}]))?[\\s:]*",
            Pattern.CASE_INSENSITIVE);
    // dashes, all spaces
    private static final Pattern SEPARATORS = Pattern.compile("[\\p{Pd}\\p{Z}\\s]+");

    private IsbnCleaner() {
    }

    /**
     * Checks a cell value (String, Long, ... or null). Never throws.
     */
    public static Result check(Object cellValue) {
        if (cellValue == null) {
            return new Result(Kind.BLANK, null);
        }
        String text = Normalizer.normalize(asText(cellValue), Normalizer.Form.NFKC).strip();
        if (SEPARATORS.matcher(text).replaceAll("").isEmpty()) {
            return new Result(Kind.BLANK, null);
        }
        text = LABEL.matcher(text).replaceFirst("");
        text = SEPARATORS.matcher(text).replaceAll("").toUpperCase(Locale.ROOT);
        String isbn = VALIDATOR.validate(text);
        return isbn == null ? new Result(Kind.INVALID, null) : new Result(Kind.VALID, isbn);
    }

    /**
     * The ISBN-13 form of a value that {@link #check} finds valid: an ISBN-13 as it is, an ISBN-10 with the 978 prefix
     * and a new check digit. Null for a blank or invalid value. Never throws.
     */
    public static String toIsbn13(Object value) {
        Result result = check(value);
        if (result.kind() != Kind.VALID) {
            return null;
        }
        return result.isbn().length() == 13 ? result.isbn() : VALIDATOR.convertToISBN13(result.isbn());
    }

    /**
     * A whole-number Double or Float (as the ODS importer stores numbers) is written without exponent. Also used by
     * {@link TitleNormalizer}.
     */
    static String asText(Object cellValue) {
        if (cellValue instanceof Double || cellValue instanceof Float) {
            double d = ((Number) cellValue).doubleValue();
            if (d == Math.rint(d) && Math.abs(d) < 1e15) {
                return Long.toString((long) d);
            }
        }
        return cellValue.toString();
    }
}
