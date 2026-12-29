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

import java.util.List;
import java.util.Map;

import javax.servlet.http.HttpServletRequest;

import com.fasterxml.jackson.core.type.TypeReference;

import com.google.refine.browsing.EngineConfig;
import com.google.refine.commands.EngineDependentCommand;
import com.google.refine.model.AbstractOperation;
import com.google.refine.model.Project;
import com.google.refine.operations.column.BookDetailsOperation;
import com.google.refine.operations.column.BookDetailsOperation.FieldColumn;
import com.google.refine.util.ParsingUtilities;

/**
 * Receives the parameters posted by the "Add book details" dialog and builds a {@link BookDetailsOperation}.
 * <p>
 * In title mode, {@code titleEditions} carries the books chosen in the title picker. The dialog also sends
 * {@code editionPreference} and {@code language}, which only the title search uses, and {@code columnInsertIndex},
 * which is not needed: the new columns always go right after the source column.
 */
public class AddBookDetailsCommand extends EngineDependentCommand {

    /** The only value of {@code invalidIsbnAction} implemented: rows whose ISBN is invalid get no lookup. */
    static final String SKIP_INVALID_ISBNS = "skip";

    @Override
    protected AbstractOperation createOperation(Project project,
            HttpServletRequest request, EngineConfig engineConfig) throws Exception {

        // Refuse what is not implemented (e.g. "review") rather than skipping those rows without saying so
        String invalidIsbnAction = request.getParameter("invalidIsbnAction");
        if (invalidIsbnAction != null && !invalidIsbnAction.isEmpty() && !SKIP_INVALID_ISBNS.equals(invalidIsbnAction)) {
            throw new IllegalArgumentException("Unsupported invalidIsbnAction: " + invalidIsbnAction);
        }

        String baseColumnName = request.getParameter("baseColumnName");
        String lookupMode = request.getParameter("lookupMode");
        List<FieldColumn> fields = ParsingUtilities.mapper.readValue(request.getParameter("fields"),
                new TypeReference<List<FieldColumn>>() {
                });
        boolean addStatusColumn = Boolean.parseBoolean(request.getParameter("addStatusColumn"));
        String statusColumnName = request.getParameter("statusColumnName");
        // title mode: the books chosen in the title picker, as a JSON object {normalized title: edition key}
        String titleEditionsJson = request.getParameter("titleEditions");
        Map<String, String> titleEditions = titleEditionsJson == null || titleEditionsJson.isEmpty() ? null
                : ParsingUtilities.mapper.readValue(titleEditionsJson, new TypeReference<Map<String, String>>() {
                });

        return new BookDetailsOperation(engineConfig, baseColumnName, lookupMode, fields, addStatusColumn,
                statusColumnName, titleEditions);
    }

}
