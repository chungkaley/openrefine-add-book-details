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
import static org.testng.Assert.assertNull;

import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

public class TitleNormalizerTests {

    @DataProvider
    public Object[][] titles() {
        return new Object[][] {
                { "The Great Gatsby", "the great gatsby" },
                { "  The   Great\tGatsby \n", "the great gatsby" }, // extra spaces, tab, newline
                { "THE GREAT GATSBY", "the great gatsby" },
                { "The Great Gatsby ", "the great gatsby" }, // no-break and em spaces
                { "Thinking, Fast and Slow", "thinking, fast and slow" }, // punctuation still counts
                { "Dracula!", "dracula!" },
                { 1984L, "1984" }, // a title imported as a number
                { 1984.0d, "1984" }, // ... or as a spreadsheet number
        };
    }

    @Test(dataProvider = "titles")
    public void normalizesTitle(Object cellValue, String expected) {
        assertEquals(TitleNormalizer.normalizeTitle(cellValue), expected);
    }

    @DataProvider
    public Object[][] blank() {
        return new Object[][] { { null }, { "" }, { "   " }, { " \t\n" } };
    }

    @Test(dataProvider = "blank")
    public void blankTitleIsNull(Object cellValue) {
        assertNull(TitleNormalizer.normalizeTitle(cellValue));
        assertNull(TitleNormalizer.cleanTitle(cellValue));
    }

    /** cleanTitle is the text sent to the search and shown in the picker: spaces tidied, case kept. */
    @Test
    public void cleanTitleKeepsTheCase() {
        assertEquals(TitleNormalizer.cleanTitle("  The   Great Gatsby \n"), "The Great Gatsby");
        assertEquals(TitleNormalizer.cleanTitle(1984.0d), "1984");
        assertEquals(TitleNormalizer.normalizeTitle("  The   Great Gatsby \n"),
                TitleNormalizer.cleanTitle("  The   Great Gatsby \n").toLowerCase());
    }
}
