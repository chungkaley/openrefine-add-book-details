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

package com.google.refine.commands.column;

import static org.mockito.Mockito.when;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertTrue;
import static org.testng.Assert.expectThrows;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.testng.annotations.Test;

import com.google.refine.browsing.Engine;
import com.google.refine.browsing.EngineConfig;
import com.google.refine.commands.CommandTestBase;
import com.google.refine.model.AbstractOperation;
import com.google.refine.model.Project;
import com.google.refine.operations.column.BookDetailsOperation;
import com.google.refine.operations.column.BookDetailsOperation.BookField;
import com.google.refine.operations.column.BookDetailsOperation.FieldColumn;

public class AddBookDetailsCommandTests extends CommandTestBase {

    AddBookDetailsCommand command = new AddBookDetailsCommand();
    EngineConfig engine = new EngineConfig(Collections.emptyList(), Engine.Mode.RowBased);

    void dialogSends(String lookupMode, String addStatusColumn, String statusColumnName) {
        when(request.getParameter("baseColumnName")).thenReturn("isbn");
        when(request.getParameter("lookupMode")).thenReturn(lookupMode);
        when(request.getParameter("fields")).thenReturn(
                "[{\"field\":\"author\",\"column\":\"author\"},{\"field\":\"pageCount\",\"column\":\"page_count\"}]");
        when(request.getParameter("invalidIsbnAction")).thenReturn("skip");
        when(request.getParameter("addStatusColumn")).thenReturn(addStatusColumn);
        when(request.getParameter("statusColumnName")).thenReturn(statusColumnName);
        when(request.getParameter("columnInsertIndex")).thenReturn("1");
    }

    @Test
    public void createsOperationFromDialogParameters() throws Exception {
        dialogSends("isbn", "true", "book_status");
        BookDetailsOperation op = (BookDetailsOperation) command.createOperation(new Project(), request, engine);
        op.validate();
        assertEquals(op.getBaseColumnName(), "isbn");
        assertEquals(op.getFields(), List.of(new FieldColumn(BookField.AUTHOR, "author"),
                new FieldColumn(BookField.PAGE_COUNT, "page_count")));
        assertTrue(op.getAddStatusColumn());
        assertEquals(op.getStatusColumnName(), "book_status");
    }

    @Test
    public void statusColumnOff() throws Exception {
        dialogSends("isbn", "false", "");
        BookDetailsOperation op = (BookDetailsOperation) command.createOperation(new Project(), request, engine);
        op.validate();
        assertFalse(op.getAddStatusColumn());
    }

    @Test
    public void noInvalidIsbnActionMeansSkip() throws Exception {
        dialogSends("isbn", "false", "");
        when(request.getParameter("invalidIsbnAction")).thenReturn(null);
        BookDetailsOperation op = (BookDetailsOperation) command.createOperation(new Project(), request, engine);
        op.validate();
        assertEquals(op.getBaseColumnName(), "isbn");
    }

    @Test
    public void invalidIsbnActionOtherThanSkipIsRefused() throws Exception { // doPost shows the message
        dialogSends("isbn", "false", "");
        when(request.getParameter("invalidIsbnAction")).thenReturn("review");
        IllegalArgumentException e = expectThrows(IllegalArgumentException.class,
                () -> command.createOperation(new Project(), request, engine));
        assertTrue(e.getMessage().contains("review"), e.getMessage());
    }

    @Test
    public void titleModeWithoutThePickersChoicesIsRefused() throws Exception { // doPost calls validate()
        dialogSends("title", "false", "");
        AbstractOperation op = command.createOperation(new Project(), request, engine);
        IllegalArgumentException e = expectThrows(IllegalArgumentException.class, op::validate);
        assertTrue(e.getMessage().contains("Title lookup is not available yet"));
    }

    @Test
    public void titleModeReadsTheBooksChosenInThePicker() throws Exception {
        dialogSends("title", "false", "");
        when(request.getParameter("titleEditions")).thenReturn("{\"the great gatsby\":\"OL1M\",\"dracula\":\"OL2M\"}");
        BookDetailsOperation op = (BookDetailsOperation) command.createOperation(new Project(), request, engine);
        op.validate();
        assertEquals(op.getLookupMode(), "title");
        assertEquals(op.getTitleEditions(), Map.of("the great gatsby", "OL1M", "dracula", "OL2M"));
    }

    @Test
    public void isbnModeHasNoTitleEditions() throws Exception {
        dialogSends("isbn", "false", "");
        BookDetailsOperation op = (BookDetailsOperation) command.createOperation(new Project(), request, engine);
        assertNull(op.getTitleEditions());
    }
}
