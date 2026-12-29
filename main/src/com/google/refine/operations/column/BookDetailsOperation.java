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

import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonValue;
import com.google.common.collect.Lists;

import com.google.refine.browsing.Engine;
import com.google.refine.browsing.EngineConfig;
import com.google.refine.browsing.RowVisitor;
import com.google.refine.history.Change;
import com.google.refine.history.HistoryEntry;
import com.google.refine.model.Cell;
import com.google.refine.model.ColumnsDiff;
import com.google.refine.model.Project;
import com.google.refine.model.Row;
import com.google.refine.model.changes.CellAtRow;
import com.google.refine.model.changes.ColumnAdditionChange;
import com.google.refine.model.changes.MassChange;
import com.google.refine.openlibrary.BookDetails;
import com.google.refine.openlibrary.IsbnCleaner;
import com.google.refine.openlibrary.OpenLibraryClient;
import com.google.refine.openlibrary.OpenLibraryException;
import com.google.refine.openlibrary.TitleNormalizer;
import com.google.refine.operations.EngineDependentOperation;
import com.google.refine.operations.OperationDescription;
import com.google.refine.process.LongRunningProcess;
import com.google.refine.process.Process;

/**
 * Adds columns with book details (author, publisher, ...) looked up on Open Library from the values of a base column:
 * ISBNs, or in title mode titles, using the edition the title picker chose for each title ({@code titleEditions}).
 */
public class BookDetailsOperation extends EngineDependentOperation {

    public static final String LOOKUP_ISBN = "isbn";
    private static final String LOOKUP_TITLE = "title";

    /** Joins a book's subject names into one cell (group decision, design.md book-operation decision 14). */
    public static final String SUBJECTS_SEPARATOR = "| ";

    public enum BookField {

        AUTHOR("author"), PUBLISHER("publisher"), YEAR("year"), PAGE_COUNT("pageCount"), SUBJECTS("subjects"),
        /** The book's title: the dialog offers it in ISBN mode. */
        TITLE("title"),
        /** The book's ISBN-13: the dialog offers it in title mode. */
        ISBN_13("isbn13");

        private final String key;

        BookField(String key) {
            this.key = key;
        }

        @JsonValue
        public String getKey() {
            return key;
        }

        @JsonCreator
        public static BookField fromKey(String key) {
            for (BookField field : values()) {
                if (field.key.equals(key)) {
                    return field;
                }
            }
            throw new IllegalArgumentException("Unknown book field: " + key);
        }

        /**
         * Value for a new cell, or null for no cell: String (author, publisher, title, isbn13), Long (year, pageCount),
         * subjects joined with {@link #SUBJECTS_SEPARATOR}. Empty strings, null page count and no subjects give null.
         */
        public Serializable valueFor(BookDetails details) {
            switch (this) {
                case TITLE:
                    return emptyToNull(details.getTitle());
                case ISBN_13:
                    // text, like an ISBN typed in a cell: an identifier is not a quantity
                    return emptyToNull(details.getIsbn13());
                case AUTHOR:
                    return emptyToNull(details.getAuthor());
                case PUBLISHER:
                    return emptyToNull(details.getPublisher());
                case YEAR:
                    String year = details.getYearPublished();
                    return year.isEmpty() ? null : Long.valueOf(year);
                case PAGE_COUNT:
                    Integer pages = details.getPageCount();
                    return pages == null ? null : Long.valueOf(pages);
                case SUBJECTS:
                    return emptyToNull(String.join(SUBJECTS_SEPARATOR, details.getSubjects()));
                default:
                    throw new IllegalStateException("Unhandled book field: " + this);
            }
        }

        private static String emptyToNull(String s) {
            return s == null || s.isEmpty() ? null : s;
        }
    }

    /** Maps a book field to the name of the column that receives it. Immutable. */
    public static final class FieldColumn {

        private final BookField field;
        private final String column;

        @JsonCreator
        public FieldColumn(@JsonProperty("field") BookField field, @JsonProperty("column") String column) {
            this.field = field;
            this.column = column;
        }

        @JsonProperty("field")
        public BookField field() {
            return field;
        }

        @JsonProperty("column")
        public String column() {
            return column;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof FieldColumn)) {
                return false;
            }
            FieldColumn other = (FieldColumn) o;
            return field == other.field && Objects.equals(column, other.column);
        }

        @Override
        public int hashCode() {
            return Objects.hash(field, column);
        }

        @Override
        public String toString() {
            return "FieldColumn{field=" + field + ", column='" + column + "'}";
        }
    }

    protected final String _baseColumnName;
    protected final String _lookupMode;
    protected final List<FieldColumn> _fields;
    protected final boolean _addStatusColumn;
    protected final String _statusColumnName;
    /** Title mode only: normalized title to the edition key chosen in the title picker (design.md Kaley K11). */
    protected final Map<String, String> _titleEditions;
    private final Supplier<OpenLibraryClient> _clientFactory;

    /**
     * @param titleEditions
     *            title mode only, null in ISBN mode: maps each normalized title ({@link TitleNormalizer}) to the Open
     *            Library edition key chosen for it. A title with no match, or skipped in the picker, has no entry.
     *            Stored in the operation's JSON, so a replay fetches the same books without searching again.
     */
    @JsonCreator
    public BookDetailsOperation(
            @JsonProperty("engineConfig") EngineConfig engineConfig,
            @JsonProperty("baseColumnName") String baseColumnName,
            @JsonProperty("lookupMode") String lookupMode,
            @JsonProperty("fields") List<FieldColumn> fields,
            @JsonProperty("addStatusColumn") boolean addStatusColumn,
            @JsonProperty("statusColumnName") String statusColumnName,
            @JsonProperty("titleEditions") Map<String, String> titleEditions) {
        this(engineConfig, baseColumnName, lookupMode, fields, addStatusColumn, statusColumnName, titleEditions,
                OpenLibraryClient::new);
    }

    /** An operation without title-mode choices, as in ISBN mode. */
    public BookDetailsOperation(EngineConfig engineConfig, String baseColumnName, String lookupMode,
            List<FieldColumn> fields, boolean addStatusColumn, String statusColumnName) {
        this(engineConfig, baseColumnName, lookupMode, fields, addStatusColumn, statusColumnName, null);
    }

    /** Same, with the client factory tests pass; the public constructors use OpenLibraryClient::new. */
    BookDetailsOperation(EngineConfig engineConfig, String baseColumnName, String lookupMode,
            List<FieldColumn> fields, boolean addStatusColumn, String statusColumnName,
            Map<String, String> titleEditions, Supplier<OpenLibraryClient> clientFactory) {
        super(engineConfig);
        _baseColumnName = baseColumnName;
        _lookupMode = lookupMode;
        _fields = fields;
        _addStatusColumn = addStatusColumn;
        _statusColumnName = statusColumnName;
        _titleEditions = titleEditions == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(titleEditions));
        _clientFactory = clientFactory;
    }

    @Override
    public void validate() {
        super.validate();
        if (_baseColumnName == null) {
            throw new IllegalArgumentException("Missing base column name");
        }
        if (LOOKUP_TITLE.equals(_lookupMode)) {
            if (_titleEditions == null) {
                throw new IllegalArgumentException(
                        "Title lookup is not available yet: the books must first be chosen in the title picker");
            }
            for (Map.Entry<String, String> entry : _titleEditions.entrySet()) {
                String title = entry.getKey();
                if (title == null || !title.equals(TitleNormalizer.normalizeTitle(title))) {
                    throw new IllegalArgumentException("Not a normalized title in titleEditions: " + title);
                }
                if (entry.getValue() == null || entry.getValue().isBlank()) {
                    throw new IllegalArgumentException("Missing edition key for title " + title);
                }
            }
        } else if (LOOKUP_ISBN.equals(_lookupMode)) {
            if (_titleEditions != null) {
                throw new IllegalArgumentException("titleEditions is only used in title mode");
            }
        } else {
            throw new IllegalArgumentException("Unknown lookup mode: " + _lookupMode);
        }
        if (_fields == null || _fields.isEmpty()) {
            throw new IllegalArgumentException("Select at least one book field to add");
        }
        Set<String> names = new HashSet<>();
        for (FieldColumn fieldColumn : _fields) {
            if (fieldColumn == null || fieldColumn.field() == null) {
                throw new IllegalArgumentException("Missing book field");
            }
            if (fieldColumn.column() == null || fieldColumn.column().isBlank()) {
                throw new IllegalArgumentException("Missing column name for field " + fieldColumn.field().getKey());
            }
            if (!names.add(fieldColumn.column())) {
                throw new IllegalArgumentException("Duplicate new column name: " + fieldColumn.column());
            }
        }
        if (_addStatusColumn) {
            if (_statusColumnName == null || _statusColumnName.isBlank()) {
                throw new IllegalArgumentException("Missing status column name");
            }
            if (!names.add(_statusColumnName)) {
                throw new IllegalArgumentException("Duplicate new column name: " + _statusColumnName);
            }
        }
    }

    @JsonProperty("baseColumnName")
    public String getBaseColumnName() {
        return _baseColumnName;
    }

    @JsonProperty("lookupMode")
    public String getLookupMode() {
        return _lookupMode;
    }

    @JsonProperty("fields")
    public List<FieldColumn> getFields() {
        return _fields;
    }

    @JsonProperty("addStatusColumn")
    public boolean getAddStatusColumn() {
        return _addStatusColumn;
    }

    @JsonProperty("statusColumnName")
    public String getStatusColumnName() {
        return _statusColumnName;
    }

    /** Title mode: normalized title to chosen edition key. Null, and left out of the JSON, in ISBN mode. */
    @JsonProperty("titleEditions")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public Map<String, String> getTitleEditions() {
        return _titleEditions;
    }

    /** New column names in insertion order: each field's column in list order, then the status column if enabled. */
    @JsonIgnore
    public List<String> getNewColumnNames() {
        List<String> names = new ArrayList<>();
        if (_fields != null) {
            for (FieldColumn fieldColumn : _fields) {
                names.add(fieldColumn.column());
            }
        }
        if (_addStatusColumn) {
            names.add(_statusColumnName);
        }
        return names;
    }

    /** Called once per run. */
    protected OpenLibraryClient createClient() {
        return _clientFactory.get();
    }

    @Override
    protected String getBriefDescription(Project project) {
        return OperationDescription.column_add_book_details_brief(_baseColumnName);
    }

    @Override
    public Optional<Set<String>> getColumnDependenciesWithoutEngine() {
        return Optional.of(Set.of(_baseColumnName));
    }

    @Override
    public Optional<ColumnsDiff> getColumnsDiff() {
        ColumnsDiff.Builder builder = ColumnsDiff.builder();
        String previous = _baseColumnName;
        for (String name : getNewColumnNames()) {
            builder.addColumn(name, previous);
            previous = name;
        }
        return Optional.of(builder.build());
    }

    @Override
    public BookDetailsOperation renameColumns(Map<String, String> newColumnNames) {
        List<FieldColumn> renamedFields = null;
        if (_fields != null) {
            renamedFields = new ArrayList<>();
            for (FieldColumn fieldColumn : _fields) {
                renamedFields.add(new FieldColumn(fieldColumn.field(),
                        newColumnNames.getOrDefault(fieldColumn.column(), fieldColumn.column())));
            }
        }
        return new BookDetailsOperation(
                _engineConfig.renameColumnDependencies(newColumnNames),
                newColumnNames.getOrDefault(_baseColumnName, _baseColumnName),
                _lookupMode,
                renamedFields,
                _addStatusColumn,
                newColumnNames.getOrDefault(_statusColumnName, _statusColumnName),
                _titleEditions,
                _clientFactory);
    }

    @Override
    public Process createProcess(Project project, Properties options) throws Exception {
        Engine engine = createEngine(project);
        engine.initializeFromConfig(_engineConfig);
        return new BookDetailsProcess(project, engine, getBriefDescription(null));
    }

    /** What happened to one visited row. The status column shows {@link #status}. */
    enum RowOutcome {

        OK("OK"), NOT_FOUND("Not found"), NETWORK_ERROR("Network error"), INVALID_ISBN("Invalid ISBN"), BLANK(null);

        final String status;

        RowOutcome(String status) {
            this.status = status;
        }
    }

    public class BookDetailsProcess extends LongRunningProcess implements Runnable {

        protected final Project _project;
        protected final Engine _engine;
        protected final long _historyEntryID;
        /** One outcome per visited row, by row index. */
        final Map<Integer, RowOutcome> _outcomes = new HashMap<>();

        public BookDetailsProcess(Project project, Engine engine, String description) {
            super(description);
            _project = project;
            _engine = engine;
            _historyEntryID = HistoryEntry.allocateID();
        }

        @Override
        protected Runnable getRunnable() {
            return this;
        }

        @Override
        public void run() {
            try {
                doRun();
            } catch (RuntimeException e) {
                // anything not handled in doRun(): report it, or the process would stay "running" forever
                if (!_canceled) {
                    _project.processManager.onFailedProcess(this, e);
                }
            }
        }

        private void doRun() {
            if (_project.columnModel.getColumnByName(_baseColumnName) == null) {
                _project.processManager.onFailedProcess(this, new Exception("No column named " + _baseColumnName));
                return;
            }
            for (String name : getNewColumnNames()) {
                if (_project.columnModel.getColumnByName(name) != null) {
                    _project.processManager.onFailedProcess(this,
                            new Exception("Another column already named " + name));
                    return;
                }
            }
            boolean titleMode = LOOKUP_TITLE.equals(_lookupMode);
            Map<String, List<Integer>> rowsByKey = new LinkedHashMap<>();
            _engine.getAllFilteredRows().accept(_project, createRowVisitor(rowsByKey));
            if (rowsByKey.isEmpty()) {
                // nothing to look up (every matching row is blank, invalid or has no chosen book): add no columns
                _project.processManager.onFailedProcess(this, new Exception(titleMode
                        ? "No matching row has a title with a chosen book in column " + _baseColumnName
                        : "No matching row has a valid ISBN in column " + _baseColumnName));
                return;
            }

            OpenLibraryClient client;
            try {
                client = createClient();
            } catch (IllegalArgumentException e) {
                _project.processManager.onFailedProcess(this, e);
                return;
            }

            Map<Integer, BookDetails> detailsByRow = new TreeMap<>();
            List<List<String>> batches = Lists.partition(new ArrayList<>(rowsByKey.keySet()),
                    OpenLibraryClient.MAX_BATCH_SIZE);
            int batchesDone = 0;
            for (List<String> batch : batches) {
                if (_canceled) {
                    return;
                }
                Map<String, BookDetails> found = null;
                try {
                    found = titleMode ? client.fetchByEditionKeys(batch) : client.fetchByIsbns(batch);
                } catch (OpenLibraryException e) {
                    if (e.getKind() == OpenLibraryException.Kind.INTERRUPTED) {
                        if (!_canceled) {
                            _project.processManager.onFailedProcess(this, e);
                        }
                        return;
                    }
                    // any other kind: the batch's rows are marked NETWORK_ERROR below and the run goes on
                } catch (IllegalArgumentException e) {
                    _project.processManager.onFailedProcess(this, e);
                    return;
                }
                for (String key : batch) {
                    BookDetails details = found == null ? null : found.get(key);
                    RowOutcome outcome = found == null ? RowOutcome.NETWORK_ERROR
                            : details == null ? RowOutcome.NOT_FOUND : RowOutcome.OK;
                    for (int rowIndex : rowsByKey.get(key)) {
                        _outcomes.put(rowIndex, outcome);
                        if (details != null) {
                            detailsByRow.put(rowIndex, details);
                        }
                    }
                }
                batchesDone++;
                _progress = (batchesDone * 100) / batches.size();
            }

            if (_canceled) {
                return;
            }
            int baseIndex = _project.columnModel.getColumnIndexByName(_baseColumnName);
            List<Change> changes = new ArrayList<>();
            for (int i = 0; i < _fields.size(); i++) {
                FieldColumn fieldColumn = _fields.get(i);
                List<CellAtRow> cells = new ArrayList<>();
                for (Map.Entry<Integer, BookDetails> entry : detailsByRow.entrySet()) {
                    Serializable value = fieldColumn.field().valueFor(entry.getValue());
                    if (value != null) {
                        cells.add(new CellAtRow(entry.getKey(), new Cell(value, null)));
                    }
                }
                changes.add(new ColumnAdditionChange(fieldColumn.column(), baseIndex + 1 + i, cells));
            }
            if (_addStatusColumn) {
                List<CellAtRow> statusCells = new ArrayList<>();
                for (Map.Entry<Integer, RowOutcome> entry : new TreeMap<>(_outcomes).entrySet()) {
                    if (entry.getValue() != RowOutcome.BLANK) {
                        statusCells.add(new CellAtRow(entry.getKey(), new Cell(entry.getValue().status, null)));
                    }
                }
                changes.add(new ColumnAdditionChange(_statusColumnName, baseIndex + 1 + _fields.size(), statusCells));
            }

            _project.history.addEntry(new HistoryEntry(_historyEntryID, _project, _description,
                    BookDetailsOperation.this, new MassChange(changes, false)));
            _project.processManager.onDoneProcess(this);
        }

        /** Groups the rows to look up by {@link #lookupKey}; the other rows get their outcome now. */
        RowVisitor createRowVisitor(Map<String, List<Integer>> rowsByKey) {
            int cellIndex = _project.columnModel.getColumnByName(_baseColumnName).getCellIndex();
            return new RowVisitor() {

                @Override
                public void start(Project project) {
                    // nothing to do
                }

                @Override
                public void end(Project project) {
                    // nothing to do
                }

                @Override
                public boolean visit(Project project, int rowIndex, Row row) {
                    String key = lookupKey(rowIndex, row.getCellValue(cellIndex));
                    if (key != null) {
                        rowsByKey.computeIfAbsent(key, k -> new ArrayList<>()).add(rowIndex);
                    }
                    return false;
                }
            };
        }

        /**
         * What to look up for a row: its clean ISBN, or in title mode the edition key chosen for its title. Null when
         * there is nothing to look up, after recording the row's outcome: blank, invalid ISBN, or a title with no
         * chosen book (no match, or skipped in the picker: "Not found", design.md Kaley K3 and K10).
         */
        private String lookupKey(int rowIndex, Object cellValue) {
            if (LOOKUP_TITLE.equals(_lookupMode)) {
                String title = TitleNormalizer.normalizeTitle(cellValue);
                String editionKey = title == null ? null : _titleEditions.get(title);
                if (editionKey == null) {
                    _outcomes.put(rowIndex, title == null ? RowOutcome.BLANK : RowOutcome.NOT_FOUND);
                }
                return editionKey;
            }
            IsbnCleaner.Result result = IsbnCleaner.check(cellValue);
            switch (result.kind()) {
                case BLANK:
                    _outcomes.put(rowIndex, RowOutcome.BLANK);
                    return null;
                case INVALID:
                    _outcomes.put(rowIndex, RowOutcome.INVALID_ISBN);
                    return null;
                default:
                    return result.isbn();
            }
        }
    }
}
