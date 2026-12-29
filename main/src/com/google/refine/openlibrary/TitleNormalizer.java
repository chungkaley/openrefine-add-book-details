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

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Decides when two cells hold the same book title, for the title search and for {@code BookDetailsOperation} in title
 * mode, so both use one rule (design.md, Kaley K6): spaces at both ends are removed, every run of spaces is one space,
 * and case is ignored. Punctuation still counts.
 */
public final class TitleNormalizer {

    // all spaces, including no-break and other Unicode spaces, tabs and line breaks
    private static final Pattern SPACES = Pattern.compile("[\\p{Z}\\s]+");

    private TitleNormalizer() {
    }

    /**
     * The normalized title of a cell value (String, Long, ... or null), in lower case, or null if the cell is blank.
     * Never throws.
     */
    public static String normalizeTitle(Object cellValue) {
        String title = cleanTitle(cellValue);
        return title == null ? null : title.toLowerCase(Locale.ROOT);
    }

    /**
     * The title as written, with spaces tidied (trimmed, each run of spaces one space) but case kept: the text the
     * title search sends and the picker shows. Null if the cell is blank. Never throws.
     */
    public static String cleanTitle(Object cellValue) {
        if (cellValue == null) {
            return null;
        }
        String title = SPACES.matcher(IsbnCleaner.asText(cellValue)).replaceAll(" ").strip();
        return title.isEmpty() ? null : title;
    }
}
