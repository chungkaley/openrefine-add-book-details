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

package com.google.refine.operations.column;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertThrows;
import static org.testng.Assert.assertTrue;
import static org.testng.Assert.expectThrows;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.fasterxml.jackson.core.JsonProcessingException;
import org.testng.annotations.BeforeTest;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import com.google.refine.RefineTest;
import com.google.refine.browsing.Engine;
import com.google.refine.browsing.EngineConfig;
import com.google.refine.openlibrary.BookDetails;
import com.google.refine.operations.OperationRegistry;
import com.google.refine.operations.column.BookDetailsOperation.BookField;
import com.google.refine.operations.column.BookDetailsOperation.FieldColumn;
import com.google.refine.util.ParsingUtilities;
import com.google.refine.util.TestUtils;

public class BookDetailsOperationTests extends RefineTest {

    static final String JSON = """
            {"op":"core/add-book-details",
             "description":"Add book details from Open Library based on column isbn",
             "engineConfig":{"facets":[],"mode":"row-based"},
             "baseColumnName":"isbn","lookupMode":"isbn",
             "fields":[{"field":"author","column":"author"},{"field":"pageCount","column":"page_count"}],
             "addStatusColumn":true,"statusColumnName":"book_status"}""";

    // titleEditions: normalized title -> edition key chosen in the title picker (design.md Kaley K11)
    static final String TITLE_JSON = """
            {"op":"core/add-book-details",
             "description":"Add book details from Open Library based on column title",
             "engineConfig":{"facets":[],"mode":"row-based"},
             "baseColumnName":"title","lookupMode":"title",
             "fields":[{"field":"author","column":"author"}],
             "addStatusColumn":false,"statusColumnName":"",
             "titleEditions":{"the great gatsby":"OL1M","dracula":"OL2M"}}""";

    EngineConfig engine = new EngineConfig(Collections.emptyList(), Engine.Mode.RowBased);

    @BeforeTest
    public void register() {
        OperationRegistry.registerOperation(getCoreModule(), "add-book-details", BookDetailsOperation.class);
    }

    static FieldColumn fc(BookField f, String c) {
        return new FieldColumn(f, c);
    }

    BookDetailsOperation op(String mode, List<FieldColumn> fields, boolean status, String statusName) {
        return new BookDetailsOperation(engine, "isbn", mode, fields, status, statusName);
    }

    BookDetailsOperation titleOp(String mode, Map<String, String> titleEditions) {
        return new BookDetailsOperation(engine, "title", mode, List.of(fc(BookField.AUTHOR, "author")), false, "",
                titleEditions);
    }

    @Test
    public void serializeBookDetailsOperation() throws Exception {
        TestUtils.isSerializedTo(ParsingUtilities.mapper.readValue(JSON, BookDetailsOperation.class), JSON);
    }

    @Test
    public void serializeTitleModeOperation() throws Exception {
        BookDetailsOperation op = ParsingUtilities.mapper.readValue(TITLE_JSON, BookDetailsOperation.class);
        op.validate();
        assertEquals(op.getTitleEditions(), Map.of("the great gatsby", "OL1M", "dracula", "OL2M"));
        TestUtils.isSerializedTo(op, TITLE_JSON);
    }

    @Test
    public void titleModeWithChosenBooksIsValid() {
        titleOp("title", Map.of("the great gatsby", "OL1M")).validate();
        titleOp("title", Map.of()).validate(); // every title skipped: the run itself reports it
    }

    @Test
    public void unknownFieldKeyIsRejected() {
        assertThrows(JsonProcessingException.class, () -> ParsingUtilities.mapper.readValue(
                JSON.replace("\"pageCount\"", "\"isbn\""), BookDetailsOperation.class));
    }

    @DataProvider
    public Object[][] invalidOperations() {
        List<FieldColumn> author = List.of(fc(BookField.AUTHOR, "author"));
        Map<String, String> nullEditionKey = new HashMap<>();
        nullEditionKey.put("dracula", null);
        return new Object[][] {
                { op("title", author, false, "") }, // title mode without the picker's choices
                { titleOp("title", Map.of("The Great Gatsby", "OL1M")) }, // key is not a normalized title
                { titleOp("title", Map.of("the great gatsby", " ")) }, // blank edition key
                { titleOp("title", nullEditionKey) },
                { titleOp("isbn", Map.of("the great gatsby", "OL1M")) }, // titleEditions in ISBN mode
                { op("isbn", List.of(), false, "") }, // no field
                { op("isbn", null, false, "") },
                { op("isbn", List.of(fc(BookField.AUTHOR, " ")), false, "") }, // blank column name
                { op("isbn", List.of(fc(BookField.AUTHOR, "x"), fc(BookField.YEAR, "x")), false, "") },
                { op("isbn", author, true, "author") }, // status column clashes with a field column
                { op("isbn", author, true, "") }, // status enabled without a name
                { new BookDetailsOperation(engine, null, "isbn", author, false, "") },
        };
    }

    @Test(dataProvider = "invalidOperations")
    public void validateRejects(BookDetailsOperation op) {
        assertThrows(IllegalArgumentException.class, op::validate);
    }

    @Test
    public void titleModeMessageSaysItIsNotAvailable() {
        IllegalArgumentException e = expectThrows(IllegalArgumentException.class,
                () -> op("title", List.of(fc(BookField.AUTHOR, "author")), false, "").validate());
        assertTrue(e.getMessage().contains("Title lookup is not available yet"));
    }

    @Test
    public void columnsDiffListsNewColumnsInInsertionOrder() {
        BookDetailsOperation op = op("isbn",
                List.of(fc(BookField.AUTHOR, "author"), fc(BookField.YEAR, "year")), true, "book_status");
        op.validate();
        assertEquals(op.getColumnsDiff().get().getAddedColumnNames(), List.of("author", "year", "book_status"));
        assertEquals(op.getColumnsDiff().get().getDeletedColumns(), Set.of());
        assertEquals(op.getColumnDependencies(), Optional.of(Set.of("isbn")));
    }

    @Test
    public void renameColumnsRenamesSourceAndNewColumns() {
        BookDetailsOperation renamed = op("isbn", List.of(fc(BookField.AUTHOR, "author")), true, "book_status")
                .renameColumns(Map.of("isbn", "ISBN13", "author", "writer", "book_status", "status"));
        assertEquals(renamed.getBaseColumnName(), "ISBN13");
        assertEquals(renamed.getFields(), List.of(fc(BookField.AUTHOR, "writer")));
        assertEquals(renamed.getStatusColumnName(), "status");
    }

    @Test
    public void valueForMapsEveryField() {
        BookDetails d = new BookDetails("F. Scott Fitzgerald", "Scribner", "2004", 180, List.of("Fiction", "Classics"),
                "The Great Gatsby", "9780743273565");
        assertEquals(BookField.TITLE.valueFor(d), "The Great Gatsby");
        assertEquals(BookField.AUTHOR.valueFor(d), "F. Scott Fitzgerald");
        assertEquals(BookField.PUBLISHER.valueFor(d), "Scribner");
        assertEquals(BookField.YEAR.valueFor(d), 2004L);
        assertEquals(BookField.PAGE_COUNT.valueFor(d), 180L);
        assertEquals(BookField.SUBJECTS.valueFor(d), "Fiction| Classics");
        // text, not a number: an identifier, not a quantity
        assertEquals(BookField.ISBN_13.valueFor(d), "9780743273565");
        BookDetails empty = new BookDetails("", "", "", null, List.of(), "", "");
        for (BookField f : BookField.values()) {
            assertNull(f.valueFor(empty), f.getKey());
        }
    }

    @Test
    public void titleAndIsbn13FieldKeys() {
        assertEquals(BookField.TITLE.getKey(), "title");
        assertEquals(BookField.ISBN_13.getKey(), "isbn13");
        assertEquals(BookField.fromKey("title"), BookField.TITLE);
        assertEquals(BookField.fromKey("isbn13"), BookField.ISBN_13);
    }

    /** ISBN mode can add the book's title; title mode can add its ISBN-13. Both are saved and read back. */
    @Test
    public void serializeTitleAndIsbn13Fields() throws Exception {
        String isbnModeJson = JSON.replace("{\"field\":\"pageCount\",\"column\":\"page_count\"}",
                "{\"field\":\"title\",\"column\":\"book_title\"}");
        BookDetailsOperation isbnMode = ParsingUtilities.mapper.readValue(isbnModeJson, BookDetailsOperation.class);
        isbnMode.validate();
        assertEquals(isbnMode.getFields(), List.of(fc(BookField.AUTHOR, "author"), fc(BookField.TITLE, "book_title")));
        TestUtils.isSerializedTo(isbnMode, isbnModeJson);

        String titleModeJson = TITLE_JSON.replace("{\"field\":\"author\",\"column\":\"author\"}",
                "{\"field\":\"isbn13\",\"column\":\"isbn_13\"}");
        BookDetailsOperation titleMode = ParsingUtilities.mapper.readValue(titleModeJson, BookDetailsOperation.class);
        titleMode.validate();
        assertEquals(titleMode.getFields(), List.of(fc(BookField.ISBN_13, "isbn_13")));
        TestUtils.isSerializedTo(titleMode, titleModeJson);
    }
}
