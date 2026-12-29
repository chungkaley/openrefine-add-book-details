# Book Operation Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build the server side of "Add book details…": a command and an undoable background operation that tidies and validates ISBNs, looks them up in batches through Andy's `OpenLibraryClient`, and adds one column per selected field (plus an optional status column) next to the source column.

**Architecture:** Follow "Add column by fetching URLs". `AddBookDetailsCommand` (an `EngineDependentCommand`) builds a `BookDetailsOperation` (an `EngineDependentOperation`). Its `LongRunningProcess` visits the rows that match the facets, checks each ISBN with `IsbnCleaner` (built on Commons Validator's `ISBNValidator`), and sends the distinct ISBNs in batches. It records one history entry: a `MassChange` holding one `ColumnAdditionChange` per new column. A factory creates the client, so tests can use a Mockito mock or `MockWebServer`.

**Tech Stack:** Java 21, Jackson, TestNG, Mockito, OkHttp `mockwebserver3`, Apache Commons Validator 1.11.0 (already in core), Guava `Lists.partition`.

**Spec:** `GroupProject/design.md`, section "Book Operation Design Decisions (`book-operation` branch, owner: Lucien)", decisions 1–13. Read it with this plan.

## Global Constraints

- JDK 21–26 (`AGENTS.md`); records and text blocks are fine.
- The command name and the operation name are both `add-book-details`. The saved JSON says `"op": "core/add-book-details"`.
- Field keys, exactly: `author`, `publisher`, `year`, `pageCount`, `subjects`.
- Status values, exactly: `OK`, `Not found`, `Network error`, `Invalid ISBN`. A blank source cell gets no status.
- Batch size is always `OpenLibraryClient.MAX_BATCH_SIZE` (50), never a literal.
- Only `IsbnCleaner` output is passed to `fetchByIsbns`.
- Never stored in the operation JSON: the contact email, `invalidIsbnAction`, `columnInsertIndex`.
- Tests never call the live Open Library. They use a Mockito mock or `MockWebServer`.
- Title mode is a placeholder: `validate()` refuses any `lookupMode` other than `isbn`.
- Run `./refine lint` (Git Bash) before every commit; CI fails otherwise.
- Commits are Lucien's own (git user `Lucien2714`); when an agent writes the message it ends with `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. Small commits. No force push, no rebase.

## Review Focus

Inputs the spec implies but its test list does not name, most likely first. Each one has a test in the task that owns the code.

1. The same book typed two ways in different rows (`978-0-7432-7356-5` and `9780743273565`): one lookup, both rows filled. Task 3, `sameIsbnWrittenTwoWaysIsLookedUpOnce`.
2. A source cell holding only spaces or a no-break space: blank, not sent, no `Invalid ISBN` status. Task 3, `whitespaceOnlyCellsAreBlankAndNotSent`; Task 7, `statusColumnRecordsEachRowsOutcome`.
3. A source cell holding a number (`9780743273565L`, as after a numeric import): looked up like text. Task 3, `numericCellIsLookedUp`.
4. An active facet: only matching rows are sent and filled; the others stay blank. Task 3, `onlyFacetedRowsAreLookedUp`.
5. Undo, then Redo: the columns disappear and come back with the same values, without a new request. Task 3, `undoRemovesAllColumnsAndRedoRestoresThemWithoutRefetching`.

## Files

| File | Responsibility | Task |
|---|---|---|
| Create `main/src/com/google/refine/openlibrary/IsbnCleaner.java` | Tidy cell text, check ISBN-10/13 format and check digit | 1 |
| Create `main/src/com/google/refine/operations/column/BookDetailsOperation.java` | Operation JSON, validation, columns diff, renames, lookup process | 2, 3, 4, 7 |
| Modify `main/resources/com/google/refine/operations/OperationDescription.properties` (after line 18) | History description | 2 |
| Create `main/src/com/google/refine/commands/column/AddBookDetailsCommand.java` | Read the dialog's parameters | 5 |
| Modify `main/webapp/modules/core/MOD-INF/controller.js` (after lines 111 and 181) | Register command and operation | 5 |
| Tests in `main/tests/server/src/com/google/refine/…`: `openlibrary/IsbnCleanerTests`, `operations/column/BookDetailsOperationTests` (definition), `operations/column/BookDetailsProcessTests` (runs, with a mock client or `MockWebServer`), `commands/column/AddBookDetailsCommandTests` | | 1–8 |
| Modify `GroupProject/AGENTS.md` | Handoff statuses, key files | 8 |

Tasks 1–6 make the checkpoint demo work. Tasks 7–8 come after it.

---

### Setup

- [ ] **Step 1: Build and install the modules once**

`ol-client` changed core's `HttpClient`, and `main`'s tests use core's test jar (`RefineTest`), so install core before testing `main`.

Run: `mvn -pl main -am install -DskipTests`
Expected: `BUILD SUCCESS`. Afterwards, `mvn -pl main test -Dtest=<Class>` runs one test class.

- [ ] **Step 2: Commit the design section and this plan**

```bash
git add GroupProject/design.md GroupProject/plans/2026-11-20-book-operation.md
git commit -m "Add book-operation design decisions and implementation plan"
```

---

### Task 1: ISBN cleanup and validation (`IsbnCleaner`)

Spec: decision 5.

**Files:**
- Create: `main/src/com/google/refine/openlibrary/IsbnCleaner.java`
- Test: `main/tests/server/src/com/google/refine/openlibrary/IsbnCleanerTests.java`

**Interfaces:**
- Consumes: `org.apache.commons.validator.routines.ISBNValidator` (comes with core; no pom change).
- Produces:

```java
public final class IsbnCleaner {
    public enum Kind { BLANK, INVALID, VALID }
    /** {@code isbn} is the clean ISBN-10 or ISBN-13 for VALID, null otherwise. */
    public record Result(Kind kind, String isbn) {}
    /** Checks a cell value (String, Long, … or null). Never throws. */
    public static Result check(Object cellValue);
}
```

- [ ] **Step 1: Write the failing test**

```java
public class IsbnCleanerTests {

    @DataProvider
    public Object[][] valid() {
        return new Object[][] {
                { "0306406152", "0306406152" }, { "0-306-40615-2", "0306406152" }, { "0 306 40615 2", "0306406152" },
                { "080442957X", "080442957X" }, { "080442957x", "080442957X" },
                { "9780306406157", "9780306406157" }, { "978-0-306-40615-7", "9780306406157" },
                { "978-0306406157", "9780306406157" }, { "9791090636071", "9791090636071" },
                { "978\u20130\u2013306\u201340615\u20137", "9780306406157" }, // en dashes
                { "978\u00A00306406157", "9780306406157" }, // no-break space
                { "ISBN 9780306406157", "9780306406157" }, { "ISBN:9780306406157", "9780306406157" },
                { "isbn: 9780306406157", "9780306406157" }, { "ISBN-13: 978-0-306-40615-7", "9780306406157" },
                { "ISBN-10 0-306-40615-2", "0306406152" }, { "ISBN13 9780306406157", "9780306406157" },
                { "ISBN 1300000007", "1300000007" }, // an ISBN-10 starting with 13 is not part of the label
                { "\uFF19\uFF17\uFF18\uFF10\uFF13\uFF10\uFF16\uFF14\uFF10\uFF16\uFF11\uFF15\uFF17", "9780306406157" },
                { 9780306406157L, "9780306406157" }, { "  9780306406157  ", "9780306406157" },
        };
    }

    @DataProvider
    public Object[][] invalid() {
        return new Object[][] { { "9780306406158" }, { "4006381333931" }, { "030640615" }, { "97803064061570" },
                { "ISBN:" }, { "0306406152; 9780306406157" }, { "abc" } };
    }

    @DataProvider
    public Object[][] blank() {
        return new Object[][] { { null }, { "" }, { "   " }, { "\u00A0" } };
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
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `mvn -pl main test -Dtest=IsbnCleanerTests`
Expected: compilation FAILS, `cannot find symbol: class IsbnCleaner`.

- [ ] **Step 3: Implement `IsbnCleaner.check(Object)`**

These steps, in this order, were checked against all 32 cases in jshell on 2026-11-20:

```java
private static final ISBNValidator VALIDATOR = ISBNValidator.getInstance(false); // false: keep ISBN-10 as ISBN-10
// "ISBN", optionally "-10"/"13" etc. only when followed by a separator, then spaces/colons
private static final Pattern LABEL = Pattern.compile("^ISBN(?:[\\p{Pd}\\s]?1[03](?=[\\s:\\p{Pd}]))?[\\s:]*",
        Pattern.CASE_INSENSITIVE);
private static final Pattern SEPARATORS = Pattern.compile("[\\p{Pd}\\p{Z}\\s]+"); // dashes, all spaces
```

1. `null` → BLANK.
2. `text = Normalizer.normalize(value.toString(), Normalizer.Form.NFKC).strip()`.
3. If `text` with `SEPARATORS` removed is empty → BLANK.
4. Remove `LABEL` once, then remove all `SEPARATORS`, then `toUpperCase(Locale.ROOT)`.
5. `VALIDATOR.validate(text)`: non-null → VALID with that string, null → INVALID.

- [ ] **Step 4: Run the test to verify it passes**

Run: `mvn -pl main test -Dtest=IsbnCleanerTests`
Expected: `Tests run: 32, Failures: 0, Errors: 0`

- [ ] **Step 5: Lint and commit**

```bash
./refine lint
git add main/src/com/google/refine/openlibrary/IsbnCleaner.java main/tests/server/src/com/google/refine/openlibrary/IsbnCleanerTests.java
git commit -m "Add IsbnCleaner to tidy and validate ISBN-10 and ISBN-13 cells"
```

---

### Task 2: `BookDetailsOperation`: JSON, validation, columns diff, renames

Spec: decisions 6, 7, 10 (value types), 11 (checks that need no project).

**Files:**
- Create: `main/src/com/google/refine/operations/column/BookDetailsOperation.java`
- Modify: `main/resources/com/google/refine/operations/OperationDescription.properties`: after line 18, add
  `column_add_book_details_brief=Add book details from Open Library based on column {0}`
  (`localizer-maven-plugin` generates `OperationDescription.column_add_book_details_brief(Object)` from it)
- Test: `main/tests/server/src/com/google/refine/operations/column/BookDetailsOperationTests.java`

**Interfaces:**
- Consumes: `BookDetails` getters; `EngineDependentOperation` (copy the structure of `ColumnAdditionByFetchingURLsOperation`).
- Produces:

```java
public class BookDetailsOperation extends EngineDependentOperation {
    public static final String LOOKUP_ISBN = "isbn";
    /** Provisional until design open question 1 (subjects separator) is decided with Nicole. */
    public static final String SUBJECTS_SEPARATOR = "; ";

    public enum BookField {
        AUTHOR("author"), PUBLISHER("publisher"), YEAR("year"), PAGE_COUNT("pageCount"), SUBJECTS("subjects");
        @JsonValue public String getKey();
        @JsonCreator public static BookField fromKey(String key); // IllegalArgumentException if unknown
        /** Value for a new cell, or null for no cell: String (author, publisher), Long (year, pageCount),
         *  subjects joined with SUBJECTS_SEPARATOR. Empty strings, null page count, no subjects → null. */
        public Serializable valueFor(BookDetails details);
    }

    public record FieldColumn(@JsonProperty("field") BookField field, @JsonProperty("column") String column) {}

    @JsonCreator
    public BookDetailsOperation(@JsonProperty("engineConfig") EngineConfig engineConfig,
            @JsonProperty("baseColumnName") String baseColumnName, @JsonProperty("lookupMode") String lookupMode,
            @JsonProperty("fields") List<FieldColumn> fields, @JsonProperty("addStatusColumn") boolean addStatusColumn,
            @JsonProperty("statusColumnName") String statusColumnName);

    /** Same, with the client factory tests pass; the public constructor uses OpenLibraryClient::new. */
    BookDetailsOperation(EngineConfig engineConfig, String baseColumnName, String lookupMode,
            List<FieldColumn> fields, boolean addStatusColumn, String statusColumnName,
            Supplier<OpenLibraryClient> clientFactory);

    @JsonProperty getters: getBaseColumnName(), getLookupMode(), getFields(), getAddStatusColumn(), getStatusColumnName()
    /** New column names in insertion order: each field's column in list order, then the status column if enabled. */
    @JsonIgnore public List<String> getNewColumnNames();
    /** Called once per run (Task 3). */
    protected OpenLibraryClient createClient();
}
```

- [ ] **Step 1: Write the failing tests**

```java
public class BookDetailsOperationTests extends RefineTest {

    static final String JSON = """
            {"op":"core/add-book-details",
             "description":"Add book details from Open Library based on column isbn",
             "engineConfig":{"facets":[],"mode":"row-based"},
             "baseColumnName":"isbn","lookupMode":"isbn",
             "fields":[{"field":"author","column":"author"},{"field":"pageCount","column":"page_count"}],
             "addStatusColumn":true,"statusColumnName":"book_status"}""";

    EngineConfig engine = new EngineConfig(Collections.emptyList(), Engine.Mode.RowBased);

    @BeforeTest
    public void register() {
        OperationRegistry.registerOperation(getCoreModule(), "add-book-details", BookDetailsOperation.class);
    }

    static FieldColumn fc(BookField f, String c) { return new FieldColumn(f, c); }

    BookDetailsOperation op(String mode, List<FieldColumn> fields, boolean status, String statusName) {
        return new BookDetailsOperation(engine, "isbn", mode, fields, status, statusName);
    }

    @Test
    public void serializeBookDetailsOperation() throws Exception {
        TestUtils.isSerializedTo(ParsingUtilities.mapper.readValue(JSON, BookDetailsOperation.class), JSON);
    }

    @Test
    public void unknownFieldKeyIsRejected() {
        assertThrows(JsonProcessingException.class, () -> ParsingUtilities.mapper.readValue(
                JSON.replace("\"pageCount\"", "\"isbn\""), BookDetailsOperation.class));
    }

    @DataProvider
    public Object[][] invalidOperations() {
        List<FieldColumn> author = List.of(fc(BookField.AUTHOR, "author"));
        return new Object[][] {
                { op("title", author, false, "") }, // title mode is a placeholder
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
        BookDetails d = new BookDetails("F. Scott Fitzgerald", "Scribner", "2004", 180, List.of("Fiction", "Classics"));
        assertEquals(BookField.AUTHOR.valueFor(d), "F. Scott Fitzgerald");
        assertEquals(BookField.PUBLISHER.valueFor(d), "Scribner");
        assertEquals(BookField.YEAR.valueFor(d), 2004L);
        assertEquals(BookField.PAGE_COUNT.valueFor(d), 180L);
        assertEquals(BookField.SUBJECTS.valueFor(d), "Fiction; Classics");
        BookDetails empty = new BookDetails("", "", "", null, List.of());
        for (BookField f : BookField.values()) {
            assertNull(f.valueFor(empty), f.getKey());
        }
    }
}
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `mvn -pl main test -Dtest=BookDetailsOperationTests`
Expected: compilation FAILS, `cannot find symbol: class BookDetailsOperation`.

- [ ] **Step 3: Implement the class (without `createProcess`; Task 3 adds it)**

- `validate()`: call `super.validate()`, then throw `IllegalArgumentException` for each case in `invalidOperations`. For title mode the message is `"Title lookup is not available yet"`.
- `getColumnsDiff()`: `ColumnsDiff.builder().addColumn(name, previous)` for each of `getNewColumnNames()`, where `previous` starts at `baseColumnName` and is then the previous new column.
- `getColumnDependenciesWithoutEngine()`: `Optional.of(Set.of(baseColumnName))`.
- `renameColumns(Map)`: as in `ColumnAdditionByFetchingURLsOperation`, using `_engineConfig.renameColumnDependencies(...)` and `getOrDefault` for the base, field and status names. Keep the client factory.
- `getBriefDescription(Project)`: `OperationDescription.column_add_book_details_brief(baseColumnName)`.

- [ ] **Step 4: Run the tests to verify they pass**

Run: `mvn -pl main test -Dtest=BookDetailsOperationTests`
Expected: `Tests run: 14, Failures: 0, Errors: 0` (8 `validateRejects` cases + 6 others).

- [ ] **Step 5: Lint and commit**

```bash
./refine lint
git add main/src/com/google/refine/operations/column/BookDetailsOperation.java main/resources/com/google/refine/operations/OperationDescription.properties main/tests/server/src/com/google/refine/operations/column/BookDetailsOperationTests.java
git commit -m "Add BookDetailsOperation with JSON, validation and column renaming"
```

---

### Task 3: The lookup process: batching, cell values, one history entry

Spec: decisions 8, 9 (not Cancel), 10 (data cells, network error).

**Files:**
- Modify: `main/src/com/google/refine/operations/column/BookDetailsOperation.java`
- Test: `main/tests/server/src/com/google/refine/operations/column/BookDetailsProcessTests.java`

**Interfaces:**
- Consumes: `IsbnCleaner.check(Object)` (Task 1); `BookField.valueFor`, `getNewColumnNames()`, `createClient()` (Task 2); `OpenLibraryClient.fetchByIsbns(List<String>)`, `OpenLibraryClient.MAX_BATCH_SIZE`.
- Produces:
  - `public Process createProcess(Project project, Properties options)`, returning
    `public class BookDetailsProcess extends LongRunningProcess implements Runnable` (inner class).
  - Package-private `enum RowOutcome { OK("OK"), NOT_FOUND("Not found"), NETWORK_ERROR("Network error"), INVALID_ISBN("Invalid ISBN"), BLANK(null); final String status; }`. The process keeps one outcome per visited row (Tasks 4 and 7 use it).

- [ ] **Step 1: Write the failing tests**

```java
public class BookDetailsProcessTests extends RefineTest {

    static final String GATSBY = "9780743273565", HOBBIT = "9780261102217", UNKNOWN = "9799999999990";
    static final BookDetails GATSBY_DETAILS = new BookDetails("F. Scott Fitzgerald", "Scribner", "2004", 180,
            List.of("Fiction", "Classics"));
    static final BookDetails HOBBIT_DETAILS = new BookDetails("J.R.R. Tolkien", "HarperCollins", "2009", 310,
            List.of("Fantasy"));
    static final EngineConfig ALL_ROWS = new EngineConfig(Collections.emptyList(), Engine.Mode.RowBased);

    OpenLibraryClient client;
    Map<String, BookDetails> catalog;
    Project project;

    @BeforeTest
    public void register() {
        OperationRegistry.registerOperation(getCoreModule(), "add-book-details", BookDetailsOperation.class);
    }

    @BeforeMethod
    public void setUp() throws Exception {
        MetaParser.registerLanguageParser("grel", "GREL", Parser.grelParser, "value"); // for the facet test
        client = mock(OpenLibraryClient.class);
        catalog = new HashMap<>(Map.of(GATSBY, GATSBY_DETAILS, HOBBIT, HOBBIT_DETAILS));
        // answers like Open Library: an entry for every ISBN passed, null when unknown
        when(client.fetchByIsbns(anyList())).thenAnswer(inv -> answer(inv.getArgument(0)));
    }

    @AfterMethod
    public void tearDown() {
        MetaParser.unregisterLanguageParser("grel");
    }

    Map<String, BookDetails> answer(List<String> isbns) {
        Map<String, BookDetails> m = new LinkedHashMap<>();
        isbns.forEach(i -> m.put(i, catalog.get(i)));
        return Collections.unmodifiableMap(m);
    }

    BookDetailsOperation op(EngineConfig engine, List<FieldColumn> fields, boolean status) {
        return new BookDetailsOperation(engine, "isbn", "isbn", fields, status, status ? "book_status" : "",
                () -> client);
    }

    /** Starts the process and waits up to 5 s for it to end (RefineTest.runAndWait races with a fast mock). */
    void runToEnd(Process process) throws InterruptedException {
        process.startPerforming(project.getProcessManager());
        for (int i = 0; i < 250 && !process.isDone(); i++) {
            Thread.sleep(20);
        }
        assertTrue(process.isDone(), "process did not finish");
    }

    /** Runs a successful operation and checks that the added columns match getColumnsDiff(). */
    void run(BookDetailsOperation op) throws Exception {
        op.validate();
        List<String> before = new ArrayList<>(project.columnModel.getColumnNames());
        runToEnd(op.createProcess(project, new Properties()));
        List<String> added = project.columnModel.getColumnNames().stream().filter(n -> !before.contains(n)).toList();
        assertEquals(added, op.getColumnsDiff().get().getAddedColumnNames());
    }

    List<Object> values(String column) {
        int index = project.columnModel.getColumnByName(column).getCellIndex();
        return project.rows.stream().map(r -> r.getCellValue(index)).toList();
    }

    @SuppressWarnings("unchecked")
    List<List<String>> requests() throws Exception {
        ArgumentCaptor<List<String>> captor = ArgumentCaptor.forClass(List.class);
        verify(client, atLeastOnce()).fetchByIsbns(captor.capture());
        return captor.getAllValues();
    }

    static String isbn13(int n) { /* "978" + 9-digit zero-padded n + ISBN-13 check digit (weights 1, 3) */ }

    static final List<FieldColumn> AUTHOR = List.of(new FieldColumn(BookField.AUTHOR, "author"));
    static final List<FieldColumn> ALL_FIVE = List.of(new FieldColumn(BookField.AUTHOR, "author"),
            new FieldColumn(BookField.PUBLISHER, "publisher"), new FieldColumn(BookField.YEAR, "year"),
            new FieldColumn(BookField.PAGE_COUNT, "page_count"), new FieldColumn(BookField.SUBJECTS, "subjects"));

    @Test
    public void addsAuthorColumnNextToIsbnColumn() throws Exception { // the checkpoint demo
        project = createProject(new String[] { "isbn", "title" },
                new Serializable[][] { { GATSBY, "Gatsby" }, { "978-0-261-10221-7", "Hobbit" } });
        run(op(ALL_ROWS, AUTHOR, false));
        assertEquals(project.columnModel.getColumnNames(), List.of("isbn", "author", "title"));
        assertEquals(values("author"), List.of("F. Scott Fitzgerald", "J.R.R. Tolkien"));
        assertEquals(project.history.getLastPastEntries(0).size(), 1);
    }

    @Test
    public void writesEverySelectedField() throws Exception {
        project = createProject(new String[] { "isbn" }, new Serializable[][] { { GATSBY } });
        run(op(ALL_ROWS, ALL_FIVE, false));
        assertEquals(project.columnModel.getColumnNames(),
                List.of("isbn", "author", "publisher", "year", "page_count", "subjects"));
        assertEquals(project.rows.get(0).cells.stream().skip(1).map(c -> c.value).toList(),
                List.of("F. Scott Fitzgerald", "Scribner", 2004L, 180L, "Fiction; Classics"));
    }

    @Test
    public void invalidBlankAndNotFoundRowsGetNoCellAndOnlyValidIsbnsAreSent() throws Exception {
        project = createProject(new String[] { "isbn" },
                new Serializable[][] { { GATSBY }, { "9780306406158" }, { "" }, { null }, { UNKNOWN } });
        run(op(ALL_ROWS, AUTHOR, false));
        assertEquals(values("author"), Arrays.asList("F. Scott Fitzgerald", null, null, null, null));
        assertEquals(requests(), List.of(List.of(GATSBY, UNKNOWN)));
    }

    @Test
    public void sendsDistinctIsbnsInBatchesOfMaxBatchSize() throws Exception {
        Serializable[][] grid = new Serializable[130][];
        for (int i = 0; i < 130; i++) {
            grid[i] = new Serializable[] { isbn13(i % 120) }; // 120 distinct, the first 10 twice
        }
        project = createProject(new String[] { "isbn" }, grid);
        run(op(ALL_ROWS, AUTHOR, false));
        assertEquals(requests().stream().map(List::size).toList(), List.of(50, 50, 20));
    }

    @Test
    public void failedBatchLeavesItsRowsBlankAndTheRunContinues() throws Exception {
        Serializable[][] grid = new Serializable[60][];
        for (int i = 0; i < 60; i++) {
            grid[i] = new Serializable[] { isbn13(i) };
            catalog.put(isbn13(i), GATSBY_DETAILS);
        }
        project = createProject(new String[] { "isbn" }, grid);
        when(client.fetchByIsbns(anyList()))
                .thenThrow(new OpenLibraryException(Kind.TIMEOUT, null, "u", 50, null, "timeout", null))
                .thenAnswer(inv -> answer(inv.getArgument(0)));
        run(op(ALL_ROWS, AUTHOR, false));
        assertTrue(values("author").subList(0, 50).stream().allMatch(Objects::isNull));
        assertTrue(values("author").subList(50, 60).stream().allMatch("F. Scott Fitzgerald"::equals));
    }

    @Test
    public void sameIsbnWrittenTwoWaysIsLookedUpOnce() throws Exception { // Review Focus 1
        project = createProject(new String[] { "isbn" }, new Serializable[][] { { "978-0-7432-7356-5" }, { GATSBY } });
        run(op(ALL_ROWS, AUTHOR, false));
        assertEquals(requests(), List.of(List.of(GATSBY)));
        assertEquals(values("author"), List.of("F. Scott Fitzgerald", "F. Scott Fitzgerald"));
    }

    @Test
    public void whitespaceOnlyCellsAreBlankAndNotSent() throws Exception { // Review Focus 2
        project = createProject(new String[] { "isbn" }, new Serializable[][] { { "   " }, { "\u00A0" } });
        run(op(ALL_ROWS, AUTHOR, false));
        verify(client, never()).fetchByIsbns(anyList());
        assertEquals(values("author"), Arrays.asList(null, null));
    }

    @Test
    public void numericCellIsLookedUp() throws Exception { // Review Focus 3
        project = createProject(new String[] { "isbn" }, new Serializable[][] { { 9780743273565L } });
        run(op(ALL_ROWS, AUTHOR, false));
        assertEquals(values("author"), List.of("F. Scott Fitzgerald"));
    }

    @Test
    public void onlyFacetedRowsAreLookedUp() throws Exception { // Review Focus 4
        project = createProject(new String[] { "isbn", "group" },
                new Serializable[][] { { GATSBY, "a" }, { HOBBIT, "b" } });
        EngineConfig groupA = EngineConfig.deserialize("{\"facets\":[{\"type\":\"list\",\"name\":\"group\","
                + "\"columnName\":\"group\",\"expression\":\"value\",\"omitBlank\":false,\"omitError\":false,"
                + "\"selection\":[{\"v\":{\"v\":\"a\",\"l\":\"a\"}}],\"selectBlank\":false,\"selectError\":false,"
                + "\"invert\":false}],\"mode\":\"row-based\"}");
        run(op(groupA, AUTHOR, false));
        assertEquals(requests(), List.of(List.of(GATSBY)));
        assertEquals(values("author"), Arrays.asList("F. Scott Fitzgerald", null));
    }

    @Test
    public void undoRemovesAllColumnsAndRedoRestoresThemWithoutRefetching() throws Exception { // Review Focus 5
        project = createProject(new String[] { "isbn" }, new Serializable[][] { { GATSBY } });
        run(op(ALL_ROWS, List.of(new FieldColumn(BookField.AUTHOR, "author"),
                new FieldColumn(BookField.YEAR, "year")), false));
        long entryId = project.history.getLastPastEntries(1).get(0).id;
        project.history.undoRedo(0);
        assertEquals(project.columnModel.getColumnNames(), List.of("isbn"));
        project.history.undoRedo(entryId);
        assertEquals(project.columnModel.getColumnNames(), List.of("isbn", "author", "year"));
        assertEquals(values("year"), List.of(2004L));
        verify(client, times(1)).fetchByIsbns(anyList());
    }
}
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `mvn -pl main test -Dtest=BookDetailsProcessTests`
Expected: FAIL. The operation has no lookup process yet, so `runToEnd` throws or the columns are missing.

- [ ] **Step 3: Implement `createProcess` and `BookDetailsProcess.run()`**

`createProcess` follows `ColumnAdditionByFetchingURLsOperation.createProcess` (engine from `_engineConfig`, description from `getBriefDescription(null)`, `HistoryEntry.allocateID()` in the process constructor). `run()`:

1. `OpenLibraryClient client = createClient();` (once per run).
2. Visit `engine.getAllFilteredRows()`. For each row, call `IsbnCleaner.check(row.getCellValue(baseColumn.getCellIndex()))`: BLANK → `RowOutcome.BLANK`; INVALID → `INVALID_ISBN`; VALID → add the row index to `LinkedHashMap<String, List<Integer>> rowsByIsbn`.
3. For each `batch` of `Lists.partition(new ArrayList<>(rowsByIsbn.keySet()), OpenLibraryClient.MAX_BATCH_SIZE)`: call `client.fetchByIsbns(batch)`. A non-null value gives its rows `OK` and remembers the `BookDetails`; a null value gives `NOT_FOUND`. On `OpenLibraryException`, the batch's rows get `NETWORK_ERROR`. After each batch, set `_progress = (batchesDone * 100) / batchCount`.
4. `int baseIndex = columnModel.getColumnIndexByName(baseColumnName)`. For field `i`: the cells are the `OK` rows whose `valueFor` is non-null, as `CellAtRow(row, new Cell(value, null))`; then `new ColumnAdditionChange(column, baseIndex + 1 + i, cells)`.
5. `_project.history.addEntry(new HistoryEntry(_historyEntryID, _project, _description, BookDetailsOperation.this, new MassChange(changes, false)))`, then `_project.processManager.onDoneProcess(this)`.

- [ ] **Step 4: Run the tests to verify they pass**

Run: `mvn -pl main test -Dtest='BookDetails*Tests'`
Expected: `Failures: 0, Errors: 0` (10 new tests and Task 2's 14).

- [ ] **Step 5: Lint and commit**

```bash
./refine lint
git add main/src/com/google/refine/operations/column/BookDetailsOperation.java main/tests/server/src/com/google/refine/operations/column/BookDetailsProcessTests.java
git commit -m "Look up ISBNs in batches and add book detail columns in one history entry"
```

---

### Task 4: Cancel and failures that stop the run

Spec: decision 9 (Cancel), decision 11.

**Files:**
- Modify: `main/src/com/google/refine/operations/column/BookDetailsOperation.java` (`BookDetailsProcess.run()`)
- Test: `main/tests/server/src/com/google/refine/operations/column/BookDetailsProcessTests.java`

**Interfaces:**
- Consumes: Task 3's test helpers and process.
- Produces: nothing new. `run()` reports failures with `_project.processManager.onFailedProcess(this, exception)`.

- [ ] **Step 1: Write the failing tests** (in `BookDetailsProcessTests`)

```java
    String failureMessage() {
        return project.getProcessManager().getJsonExceptions().get(0).message;
    }

    void assertNothingAdded(String... columns) {
        assertEquals(project.columnModel.getColumnNames(), List.of(columns));
        assertEquals(project.history.getLastPastEntries(0).size(), 0);
    }

    @Test
    public void cancelBetweenBatchesStopsAndAddsNoHistoryEntry() throws Exception {
        Serializable[][] grid = new Serializable[60][];
        for (int i = 0; i < 60; i++) grid[i] = new Serializable[] { isbn13(i) };
        project = createProject(new String[] { "isbn" }, grid);
        Process process = op(ALL_ROWS, AUTHOR, false).createProcess(project, new Properties());
        when(client.fetchByIsbns(anyList())).thenAnswer(inv -> {
            process.cancel(); // the user clicks Cancel while batch 1 is in flight
            return answer(inv.getArgument(0));
        });
        runToEnd(process);
        verify(client, times(1)).fetchByIsbns(anyList());
        assertNothingAdded("isbn");
    }

    @Test
    public void interruptedLookupFailsTheRunAndAddsNoHistoryEntry() throws Exception {
        project = createProject(new String[] { "isbn" }, new Serializable[][] { { GATSBY } });
        when(client.fetchByIsbns(anyList()))
                .thenThrow(new OpenLibraryException(Kind.INTERRUPTED, null, "u", 1, null, "interrupted", null));
        runToEnd(op(ALL_ROWS, AUTHOR, false).createProcess(project, new Properties()));
        assertNothingAdded("isbn");
        assertTrue(failureMessage().contains("INTERRUPTED"));
    }

    @Test
    public void failsBeforeStartWhenSourceColumnIsMissing() throws Exception {
        project = createProject(new String[] { "other" }, new Serializable[][] { { GATSBY } });
        runToEnd(op(ALL_ROWS, AUTHOR, false).createProcess(project, new Properties()));
        assertEquals(failureMessage(), "No column named isbn");
        assertNothingAdded("other");
        verify(client, never()).fetchByIsbns(anyList());
    }

    @Test
    public void failsBeforeStartWhenANewColumnNameExists() throws Exception {
        project = createProject(new String[] { "isbn", "author" }, new Serializable[][] { { GATSBY, "x" } });
        runToEnd(op(ALL_ROWS, AUTHOR, false).createProcess(project, new Properties()));
        assertEquals(failureMessage(), "Another column already named author");
        assertNothingAdded("isbn", "author");
    }

    @Test
    public void failsWhenTheClientCannotBeCreated() throws Exception {
        project = createProject(new String[] { "isbn" }, new Serializable[][] { { GATSBY } });
        BookDetailsOperation op = new BookDetailsOperation(ALL_ROWS, "isbn", "isbn", AUTHOR, false, "", () -> {
            throw new IllegalArgumentException("Invalid Java system property refine.openlibrary.url='x'");
        });
        runToEnd(op.createProcess(project, new Properties()));
        assertTrue(failureMessage().contains("refine.openlibrary.url"));
        assertNothingAdded("isbn");
    }

    @Test
    public void clientRejectingAnIsbnFailsTheRunInsteadOfWritingNetworkError() throws Exception {
        project = createProject(new String[] { "isbn" }, new Serializable[][] { { GATSBY } });
        when(client.fetchByIsbns(anyList())).thenThrow(new IllegalArgumentException("Not a clean ISBN"));
        runToEnd(op(ALL_ROWS, AUTHOR, false).createProcess(project, new Properties()));
        assertTrue(failureMessage().contains("Not a clean ISBN"));
        assertNothingAdded("isbn");
    }
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `mvn -pl main test -Dtest=BookDetailsProcessTests`
Expected: the 6 new tests FAIL (no failure message is recorded, or a column is added); Task 3's tests still pass.

- [ ] **Step 3: Add the checks to `run()`**

- Before step 1 of Task 3: if the base column is missing, fail with `new Exception("No column named " + baseColumnName)`. If any of `getNewColumnNames()` already exists, fail with `new Exception("Another column already named " + name)`.
- Put `createClient()` in a `try`; on `IllegalArgumentException e`, fail with `e`.
- Before each batch, and once more before building the changes: `if (_canceled) return;` (no history entry; `ProcessManager.cancelAll()` removes the process).
- In the batch `catch (OpenLibraryException e)`: if `e.getKind() == OpenLibraryException.Kind.INTERRUPTED` (not `IsbnCleaner.Kind`), then return if `_canceled`, otherwise fail with `e`. Any other kind keeps Task 3's `NETWORK_ERROR`.
- `catch (IllegalArgumentException e)` around `fetchByIsbns`: fail with `e`.

"Fail with `e`" means `_project.processManager.onFailedProcess(this, e); return;`.

- [ ] **Step 4: Run the tests to verify they pass**

Run: `mvn -pl main test -Dtest='BookDetails*Tests'`
Expected: `Failures: 0, Errors: 0`

- [ ] **Step 5: Lint and commit**

```bash
./refine lint
git add main/src/com/google/refine/operations/column/BookDetailsOperation.java main/tests/server/src/com/google/refine/operations/column/BookDetailsProcessTests.java
git commit -m "Stop book lookups on cancel and fail clearly on bad setup"
```

---

### Task 5: `AddBookDetailsCommand` and registration

Spec: decision 6.

**Files:**
- Create: `main/src/com/google/refine/commands/column/AddBookDetailsCommand.java`
- Modify: `main/webapp/modules/core/MOD-INF/controller.js`
  - after line 111: `RS.registerCommand(module, "add-book-details", new Packages.com.google.refine.commands.column.AddBookDetailsCommand());`
  - after line 181: `OR.registerOperation(module, "add-book-details", Packages.com.google.refine.operations.column.BookDetailsOperation);`
- Test: `main/tests/server/src/com/google/refine/commands/column/AddBookDetailsCommandTests.java`

**Interfaces:**
- Consumes: `BookDetailsOperation`'s public constructor, getters and `FieldColumn` JSON (Task 2).
- Produces: `protected AbstractOperation createOperation(Project, HttpServletRequest, EngineConfig)`, which reads the parameters Nicole's dialog posts (`git show origin/book-dialog:main/webapp/modules/core/scripts/views/data-table/menu-edit-column.js`, `doAddBookDetails`).

- [ ] **Step 1: Write the failing tests**

```java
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
    public void titleModeIsRefused() throws Exception { // doPost calls validate() and shows the message
        dialogSends("title", "false", "");
        AbstractOperation op = command.createOperation(new Project(), request, engine);
        IllegalArgumentException e = expectThrows(IllegalArgumentException.class, op::validate);
        assertTrue(e.getMessage().contains("Title lookup is not available yet"));
    }
}
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `mvn -pl main test -Dtest=AddBookDetailsCommandTests`
Expected: compilation FAILS, `cannot find symbol: class AddBookDetailsCommand`.

- [ ] **Step 3: Implement the command and register it**

Parse `fields` with `ParsingUtilities.mapper.readValue(..., new TypeReference<List<FieldColumn>>() {})` and `addStatusColumn` with `Boolean.parseBoolean`. Ignore `invalidIsbnAction` and `columnInsertIndex`. Add the two `controller.js` lines listed under Files.

- [ ] **Step 4: Run the tests to verify they pass**

Run: `mvn -pl main test -Dtest='AddBookDetailsCommandTests,BookDetails*Tests,IsbnCleanerTests'`
Expected: `Failures: 0, Errors: 0`

- [ ] **Step 5: Lint and commit**

```bash
./refine lint
git add main/src/com/google/refine/commands/column/AddBookDetailsCommand.java main/webapp/modules/core/MOD-INF/controller.js main/tests/server/src/com/google/refine/commands/column/AddBookDetailsCommandTests.java
git commit -m "Add add-book-details command and register the book operation"
```

---

### Task 6: Checkpoint demo against the real Open Library

Spec: decisions 1, 4, 13.

**Files:**
- Modify (merge): `GroupProject/design.md`, plus Nicole's files from `origin/book-dialog`

**Interfaces:**
- Consumes: Nicole's dialog, which posts `add-book-details`; Tasks 1–5.

- [ ] **Step 1: Merge Nicole's branch**

Run: `git fetch origin && git merge --no-ff origin/book-dialog`
Expected: one conflict, in `GroupProject/design.md` (both branches create it). Resolve it by keeping one title and overview, then every section: Nicole's "Book Dialog Design Decisions", the shared "Architecture Decisions" and her "Open Questions", Andy's "OL Client Design Decisions", and the "Book Operation Design Decisions". Then `git add GroupProject/design.md && git commit`.

- [ ] **Step 2: Build**

Run: `./refine build`
Expected: `BUILD SUCCESS`.

- [ ] **Step 3: Run the demo**

Start OpenRefine (`./refine`, or `refine.bat` in a Windows shell) and open `http://127.0.0.1:3333`. Create a project from a CSV with one column `isbn` and the rows `9780743273565`, `978-0-261-10221-7`, `9780306406158` and an empty cell. Keep the CSV out of the repo, because Kaley owns the sample data. Choose `isbn` ▸ Edit column ▸ Add book details…, keep Author checked, and click Fetch details.
Expected: the dialog closes and the progress bar runs. An `author` column appears right after `isbn`, reading `F. Scott Fitzgerald`, `J.R.R. Tolkien`, blank, blank. Undo removes it.

- [ ] **Step 4: Check the title-mode placeholder**

Open the dialog again, choose Title and click Fetch details.
Expected: an alert containing "Title lookup is not available yet"; the dialog stays open and nothing is added.

---

### Task 7: Status column

Spec: decision 10 (status column), `book-dialog` decision 10.

**Files:**
- Modify: `main/src/com/google/refine/operations/column/BookDetailsOperation.java` (`run()` step 4)
- Test: `main/tests/server/src/com/google/refine/operations/column/BookDetailsProcessTests.java`

**Interfaces:**
- Consumes: `RowOutcome` and the per-row outcomes (Task 3).

- [ ] **Step 1: Write the failing tests**

```java
    @Test
    public void statusColumnRecordsEachRowsOutcome() throws Exception { // includes Review Focus 2
        project = createProject(new String[] { "isbn" },
                new Serializable[][] { { GATSBY }, { UNKNOWN }, { "9780306406158" }, { "  " } });
        run(op(ALL_ROWS, AUTHOR, true));
        assertEquals(project.columnModel.getColumnNames(), List.of("isbn", "author", "book_status"));
        assertEquals(values("book_status"), Arrays.asList("OK", "Not found", "Invalid ISBN", null));
    }

    @Test
    public void statusColumnShowsNetworkErrorForAFailedBatch() throws Exception {
        project = createProject(new String[] { "isbn" }, new Serializable[][] { { GATSBY } });
        when(client.fetchByIsbns(anyList()))
                .thenThrow(new OpenLibraryException(Kind.SERVER_ERROR, 503, "u", 1, null, "down", null));
        run(op(ALL_ROWS, AUTHOR, true));
        assertEquals(values("book_status"), List.of("Network error"));
        assertEquals(values("author"), Arrays.asList((Object) null));
    }
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `mvn -pl main test -Dtest=BookDetailsProcessTests`
Expected: the 2 new tests FAIL, because `book_status` is missing and `run()`'s columns-diff check fails.

- [ ] **Step 3: Add the status column**

If `addStatusColumn` is set, add one more `ColumnAdditionChange(statusColumnName, baseIndex + 1 + fields.size(), cells)`. Its cells are `new Cell(outcome.status, null)` for every visited row whose outcome is not `BLANK`.

- [ ] **Step 4: Run the tests to verify they pass**

Run: `mvn -pl main test -Dtest='BookDetails*Tests'`
Expected: `Failures: 0, Errors: 0`

- [ ] **Step 5: Lint and commit**

```bash
./refine lint
git add main/src/com/google/refine/operations/column/BookDetailsOperation.java main/tests/server/src/com/google/refine/operations/column/BookDetailsProcessTests.java
git commit -m "Add optional book_status column with each row's lookup outcome"
```

---

### Task 8: Test through Andy's real client, then hand off

Spec: decision 12 (the `MockWebServer` test).

**Files:**
- Test: `main/tests/server/src/com/google/refine/operations/column/BookDetailsProcessTests.java` (reuses its helpers)
- Modify: `GroupProject/AGENTS.md` (Handoffs table, "Key files to know")

**Interfaces:**
- Consumes: the package-private operation constructor (Task 2); `new OpenLibraryClient(baseUrl, contact, httpClient)`; the fixture `main/tests/data/openlibrary/books-api-two-isbns.json` (on the test classpath as `openlibrary/books-api-two-isbns.json`). For `MockWebServer` and `RecordedRequest.getUrl()`, follow `OpenLibraryClientTests` lines 109–141 and 215.

- [ ] **Step 1: Write the test** (in `BookDetailsProcessTests`)

```java
    @Test
    public void fillsEveryFieldFromARealBooksApiResponse() throws Exception {
        String fixture;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("openlibrary/books-api-two-isbns.json")) {
            fixture = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse.Builder().setHeader("Content-Type", "application/json").body(fixture).build());
            project = createProject(new String[] { "isbn" },
                    new Serializable[][] { { "978-0-7432-7356-5" }, { "9780261102217" }, { "9780306406158" } });
            run(new BookDetailsOperation(ALL_ROWS, "isbn", "isbn", ALL_FIVE, true, "book_status",
                    () -> new OpenLibraryClient(server.url("/").toString(), null, new HttpClient(0, 1, 30))));
            assertEquals(server.getRequestCount(), 1);
            assertEquals(server.takeRequest().getUrl().queryParameter("bibkeys"),
                    "ISBN:9780743273565,ISBN:9780261102217");
        }
        assertEquals(values("author"), Arrays.asList("F. Scott Fitzgerald", "J.R.R. Tolkien", null));
        assertEquals(values("publisher"), Arrays.asList("Independently Published", "HarperCollins", null));
        assertEquals(values("year"), Arrays.asList(2021L, 2009L, null));
        assertEquals(values("page_count"), Arrays.asList(208L, 310L, null));
        assertEquals(values("subjects"), Arrays.asList(
                "Modern fiction; Traffic accidents; First loves; Classics; Literature; Fiction",
                "Fantasy; Arkenstone; Battle of Five Armies; invisibility; thrushes; eagles", null));
        assertEquals(values("book_status"), Arrays.asList("OK", "OK", "Invalid ISBN"));
    }
```

- [ ] **Step 2: Run it**

Run: `mvn -pl main test -Dtest='BookDetailsProcessTests#fillsEveryFieldFromARealBooksApiResponse'`
Expected: `Tests run: 1, Failures: 0`. If a value differs, the fixture is the reference: check it before changing code.

- [ ] **Step 3: Update `GroupProject/AGENTS.md`**

In the Handoffs table, set the three "Andy → Lucien" rows about batching, result mapping and the factory method to `Done (book-operation)`. Under "Key files to know", add `IsbnCleaner`, `BookDetailsOperation` and `AddBookDetailsCommand` with their paths.

- [ ] **Step 4: Run every related test and the whole `main` suite**

Run: `mvn -pl main test -Dtest='IsbnCleanerTests,BookDetails*Tests,AddBookDetailsCommandTests,OpenLibrary*Tests,ColumnAdditionByFetchingURLsOperationTests'`
Expected: `Failures: 0, Errors: 0`
Run: `mvn -pl main test`
Expected: `BUILD SUCCESS`

- [ ] **Step 5: Lint and commit**

```bash
./refine lint
git add main/tests/server/src/com/google/refine/operations/column/BookDetailsProcessTests.java GroupProject/AGENTS.md
git commit -m "Test the book operation through the Open Library client against a mock server"
```
