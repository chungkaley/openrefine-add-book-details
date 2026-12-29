describe(__filename, function () {
  // Inline fixture: one valid ISBN-13, one invalid, one valid ISBN-10 with lowercase x.
  // 080442957x is valid: its weighted sum (digits x 10..1, x = 10) is 209, which is divisible by 11.
  const fixture = [
    ['title', 'isbn'],
    ['Good Omens', '9780060853983'],
    ['Bad Data', '0000000000000'],
    ['Lowercase x', '080442957x'],
  ];

  it('Opens the Add book details dialog from the column menu', function () {
    cy.loadAndVisitProject(fixture);

    cy.columnActionClick('isbn', ['Edit column', 'Add book details…']);
    cy.waitForDialogPanel();

    cy.get('.dialog-container .dialog-header').should('be.visible');
    cy.get('.dialog-container [bind="sourceColumnSelect"]').should('be.visible');
  });

  it('Closes the dialog when Cancel is clicked without submitting', function () {
    cy.loadAndVisitProject(fixture);

    // Record every add-book-details request (the spy lets it through unchanged)
    cy.intercept('POST', '**/command/core/add-book-details*', cy.spy().as('addBookDetails'));

    cy.columnActionClick('isbn', ['Edit column', 'Add book details…']);
    cy.waitForDialogPanel();

    cy.get('.dialog-container [bind="cancelButton"]').click();

    cy.get('body > .dialog-container > .dialog-frame').should('not.exist');
    // If Cancel submitted the form, the request would arrive only after a CSRF token fetch, so give it time
    // eslint-disable-next-line cypress/no-unnecessary-waiting
    cy.wait(1000);
    cy.get('@addBookDetails').should('not.have.been.called');
  });

  it('Shows an alert and keeps dialog open when no fields are selected', function () {
    cy.loadAndVisitProject(fixture);

    cy.columnActionClick('isbn', ['Edit column', 'Add book details…']);
    cy.waitForDialogPanel();

    // Uncheck all field checkboxes
    cy.get('.dialog-container [bind="authorCheckbox"]').uncheck();
    cy.get('.dialog-container [bind="publisherCheckbox"]').uncheck();
    cy.get('.dialog-container [bind="yearCheckbox"]').uncheck();
    cy.get('.dialog-container [bind="pagecountCheckbox"]').uncheck();
    cy.get('.dialog-container [bind="subjectsCheckbox"]').uncheck();

    // Stub the alert so the test doesn't hang
    cy.window().then((win) => {
      cy.stub(win, 'alert').as('alertStub');
    });

    cy.get('.dialog-container [bind="okButton"]').click();

    cy.get('@alertStub').should('have.been.calledOnce');

    // Dialog must still be open
    cy.get('body > .dialog-container > .dialog-frame').should('be.visible');
  });

  it('Shows invalid-ISBN warning for visible rows with bad ISBNs', function () {
    cy.loadAndVisitProject(fixture);

    cy.columnActionClick('isbn', ['Edit column', 'Add book details…']);
    cy.waitForDialogPanel();

    // ISBN mode is the default. Only row 2 (0000000000000) is invalid; if the lowercase x row were
    // wrongly flagged too, the count would be 2
    cy.get('.dialog-container [bind="invalidIsbnWarning"]').should('be.visible');
    cy.get('.dialog-container [bind="invalidCount"]').invoke('text').should('match', /^1 /);
  });

  it('Hides invalid-ISBN warning when switching to title mode', function () {
    cy.loadAndVisitProject(fixture);

    cy.columnActionClick('isbn', ['Edit column', 'Add book details…']);
    cy.waitForDialogPanel();

    cy.get('.dialog-container input[name="book-details-mode"][value="title"]').check();

    cy.get('.dialog-container [bind="invalidIsbnWarning"]').should('not.be.visible');
  });

  it('Offers Open Library language codes in title mode, with English selected', function () {
    cy.loadAndVisitProject(fixture);

    cy.columnActionClick('isbn', ['Edit column', 'Add book details…']);
    cy.waitForDialogPanel();
    cy.get('.dialog-container input[name="book-details-mode"][value="title"]').check();

    cy.get('.dialog-container [bind="languageSelect"]').should('be.visible').and('have.value', 'eng');
    // Open Library uses the MARC code "chi" for Chinese; "zho" finds nothing
    cy.get('.dialog-container [bind="languageSelect"] option[value="chi"]').should('have.text', 'Chinese');
    cy.get('.dialog-container [bind="languageSelect"] option[value="zho"]').should('not.exist');
    // "Any language" sends an empty value: no language filter
    cy.get('.dialog-container [bind="languageSelect"] option[value=""]').should('have.text', 'Any language');
  });

  describe('Book title and ISBN-13 fields', function () {
    // The fields the dialog sent to add-book-details
    function fieldsSent() {
      return cy.wait('@addBookDetails').then((interception) => {
        return JSON.parse(new URL(interception.request.url).searchParams.get('fields'));
      });
    }

    beforeEach(function () {
      // Answer for the server, so nothing is looked up on Open Library
      cy.intercept('POST', '**/command/core/add-book-details*', { body: { code: 'ok' } }).as('addBookDetails');
    });

    it('Offers the book title in ISBN mode and the ISBN-13 in title mode', function () {
      cy.loadAndVisitProject(fixture);

      cy.columnActionClick('isbn', ['Edit column', 'Add book details…']);
      cy.waitForDialogPanel();

      // ISBN mode is the default: the source column has ISBNs, so the book's title is offered
      cy.get('.dialog-container [bind="bookTitleRow"]').should('be.visible');
      cy.get('.dialog-container [bind="isbn13Row"]').should('not.be.visible');
      cy.get('.dialog-container [bind="or_views_bookTitle"]').should('have.text', 'Book title');
      cy.get('.dialog-container [bind="bookTitleCheckbox"]').should('not.be.checked');
      // not "title": the data often has a "title" column already, as this fixture does
      cy.get('.dialog-container [bind="bookTitleColInput"]').should('have.value', 'book_title');

      cy.get('.dialog-container input[name="book-details-mode"][value="title"]').check();

      cy.get('.dialog-container [bind="bookTitleRow"]').should('not.be.visible');
      cy.get('.dialog-container [bind="isbn13Row"]').should('be.visible');
      cy.get('.dialog-container [bind="or_views_isbn13"]').should('have.text', 'ISBN-13');
      cy.get('.dialog-container [bind="isbn13Checkbox"]').should('not.be.checked');
      cy.get('.dialog-container [bind="isbn13ColInput"]').should('have.value', 'isbn_13');

      cy.get('.dialog-container input[name="book-details-mode"][value="isbn"]').check();

      cy.get('.dialog-container [bind="bookTitleRow"]').should('be.visible');
      cy.get('.dialog-container [bind="isbn13Row"]').should('not.be.visible');
    });

    it('Sends the book title first in ISBN mode', function () {
      cy.loadAndVisitProject(fixture);

      cy.columnActionClick('isbn', ['Edit column', 'Add book details…']);
      cy.waitForDialogPanel();
      cy.get('.dialog-container [bind="bookTitleCheckbox"]').check();
      cy.get('.dialog-container [bind="okButton"]').click();

      fieldsSent().should('deep.equal', [
        { field: 'title', column: 'book_title' },
        { field: 'author', column: 'author' },
        { field: 'publisher', column: 'publisher' },
        { field: 'year', column: 'year' },
      ]);
    });

    it('Ignores a checked ISBN-13 box after switching back to ISBN mode', function () {
      cy.loadAndVisitProject(fixture);

      cy.columnActionClick('isbn', ['Edit column', 'Add book details…']);
      cy.waitForDialogPanel();
      cy.get('.dialog-container input[name="book-details-mode"][value="title"]').check();
      cy.get('.dialog-container [bind="isbn13Checkbox"]').check();
      cy.get('.dialog-container input[name="book-details-mode"][value="isbn"]').check();
      cy.get('.dialog-container [bind="okButton"]').click();

      fieldsSent().should('deep.equal', [
        { field: 'author', column: 'author' },
        { field: 'publisher', column: 'publisher' },
        { field: 'year', column: 'year' },
      ]);
    });

    it('Sends the ISBN-13 first in title mode', function () {
      // One match for the title, so the picker does not ask and the run starts at once
      const goodOmens = {
        title: 'good omens',
        text: 'Good Omens',
        rows: 1,
        candidates: [
          {
            workKey: 'OL1W',
            title: 'Good Omens',
            authorNames: [],
            firstPublishYear: null,
            editionCount: null,
            readerCount: null,
            editionKey: 'OL1M',
            editionPublishDate: '',
            editionPublisher: '',
            editionLanguage: '',
          },
        ],
      };
      cy.intercept('POST', '**/command/core/search-book-titles*', { body: { code: 'ok', titles: [goodOmens] } });
      cy.loadAndVisitProject(fixture);

      cy.columnActionClick('title', ['Edit column', 'Add book details…']);
      cy.waitForDialogPanel();
      cy.get('.dialog-container input[name="book-details-mode"][value="title"]').check();
      cy.get('.dialog-container [bind="isbn13Checkbox"]').check();
      cy.get('.dialog-container [bind="isbn13ColInput"]').clear();
      cy.get('.dialog-container [bind="isbn13ColInput"]').type('found_isbn');
      cy.get('.dialog-container [bind="okButton"]').click();

      fieldsSent().should('deep.equal', [
        { field: 'isbn13', column: 'found_isbn' },
        { field: 'author', column: 'author' },
        { field: 'publisher', column: 'publisher' },
        { field: 'year', column: 'year' },
      ]);
    });
  });

  describe('Saved contact email', function () {
    beforeEach(function () {
      // The dialog reads the saved email when it opens
      cy.intercept({
        method: 'GET',
        pathname: '/command/core/get-preference',
        query: { name: 'openlibrary.contact' },
      }).as('contactPreference');
    });

    afterEach(function () {
      cy.deletePreference('openlibrary.contact');
    });

    it('Pre-fills the contact email saved by an earlier fetch', function () {
      // Fetch details saves the email the same way: as a JSON string
      cy.setPreference('openlibrary.contact', '"reader@example.com"');
      cy.loadAndVisitProject(fixture);

      cy.columnActionClick('isbn', ['Edit column', 'Add book details…']);
      cy.waitForDialogPanel();
      cy.wait('@contactPreference');

      cy.get('.dialog-container [bind="contactEmailInput"]').should('have.value', 'reader@example.com');
    });

    it('Opens with an empty contact email when a blank one was saved', function () {
      // Fetch details with the field left blank saves an empty string
      cy.setPreference('openlibrary.contact', '""');
      cy.loadAndVisitProject(fixture);

      cy.columnActionClick('isbn', ['Edit column', 'Add book details…']);
      cy.waitForDialogPanel();
      cy.wait('@contactPreference');

      cy.get('.dialog-container [bind="contactEmailInput"]').should('have.value', '');
      cy.get('body > .dialog-container > .dialog-frame').should('be.visible');
    });
  });
});
