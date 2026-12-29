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

import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

public class IsbnCleanerTests {

    @DataProvider
    public Object[][] valid() {
        return new Object[][] {
                { "0306406152", "0306406152" }, { "0-306-40615-2", "0306406152" }, { "0 306 40615 2", "0306406152" },
                { "080442957X", "080442957X" }, { "080442957x", "080442957X" },
                { "9780306406157", "9780306406157" }, { "978-0-306-40615-7", "9780306406157" },
                { "978-0306406157", "9780306406157" }, { "9791090636071", "9791090636071" },
                { 9780306406157d, "9780306406157" },
                { "978\u20130\u2013306\u201340615\u20137", "9780306406157" }, // en dashes
                { "978\u00a00306406157", "9780306406157" }, // no-break space
                { "ISBN 9780306406157", "9780306406157" }, { "ISBN:9780306406157", "9780306406157" },
                { "isbn: 9780306406157", "9780306406157" }, { "ISBN-13: 978-0-306-40615-7", "9780306406157" },
                { "ISBN-10 0-306-40615-2", "0306406152" }, { "ISBN13 9780306406157", "9780306406157" },
                { "ISBN 1300000007", "1300000007" }, // an ISBN-10 starting with 13 is not part of the label
                { "\uff19\uff17\uff18\uff10\uff13\uff10\uff16\uff14\uff10\uff16\uff11\uff15\uff17", "9780306406157" },
                { 9780306406157L, "9780306406157" }, { "  9780306406157  ", "9780306406157" },
        };
    }

    @DataProvider
    public Object[][] invalid() {
        return new Object[][] { { "9780306406158" }, { 9780306406158d }, { "4006381333931" }, { "030640615" }, { "97803064061570" },
                { "ISBN:" }, { "0306406152; 9780306406157" }, { "abc" } };
    }

    @DataProvider
    public Object[][] blank() {
        return new Object[][] { { null }, { "" }, { "   " }, { "\u00a0" } };
    }

    @Test(dataProvider = "valid")
    public void validInputsGiveTheCleanIsbn(Object input, String expected) {
        assertEquals(IsbnCleaner.check(input), new IsbnCleaner.Result(IsbnCleaner.Kind.VALID, expected));
    }

    @Test(dataProvider = "invalid")
    public void invalidInputsAreInvalid(Object input) {
        assertEquals(IsbnCleaner.check(input), new IsbnCleaner.Result(IsbnCleaner.Kind.INVALID, null));
    }

    @Test(dataProvider = "blank")
    public void blankInputsAreBlank(Object input) {
        assertEquals(IsbnCleaner.check(input), new IsbnCleaner.Result(IsbnCleaner.Kind.BLANK, null));
    }

    @DataProvider
    public Object[][] isbn13Forms() {
        return new Object[][] {
                // an ISBN-13 stays as it is, cleaned like check() cleans it
                { "9780306406157", "9780306406157" }, { "978-0-306-40615-7", "9780306406157" },
                { "9791090636071", "9791090636071" },
                // an ISBN-10 gets the 978 prefix and a new check digit (Open Library lists the Hobbit's both ways)
                { "0306406152", "9780306406157" }, { "0-261-10221-4", "9780261102217" },
                { "080442957X", "9780804429573" }, { "080442957x", "9780804429573" },
                // blank or invalid: no ISBN-13
                { null, null }, { "", null }, { "  ", null }, { "9780306406158", null }, { "0306406153", null },
                { "abc", null },
        };
    }

    @Test(dataProvider = "isbn13Forms")
    public void toIsbn13GivesTheIsbn13FormOrNull(Object input, String expected) {
        assertEquals(IsbnCleaner.toIsbn13(input), expected);
    }
}
