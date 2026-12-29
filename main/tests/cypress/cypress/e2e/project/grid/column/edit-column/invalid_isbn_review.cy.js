describe(__filename, function () {
  // one valid ISBN, one of each kind of invalid ISBN, and a blank cell (not invalid)
  const fixture = [
    ['isbn'],
    ['9780743273565'], // row 1: valid
    ['978074327356'], // row 2: 12 characters
    ['0-306-40615-3'], // row 3: wrong check digit (0-306-40615-2 is right)
    ['9780A43273565'], // row 4: a letter
    ['1234567890123'], // row 5: 13 digits not starting with 978 or 979
    [''],
  ];

  // the review dialog opens on top of the Add book details dialog
  const review = () => cy.get('.dialog-container').last();
  const bookDialog = () => cy.get('.dialog-container').first();

  function openBookDialog(invalidCount) {
    cy.columnActionClick('isbn', ['Edit column', 'Add book details…']);
    cy.waitForDialogPanel();
    bookDialog().find('[bind="invalidCount"]').should('contain', invalidCount);
  }

  function openReview(invalidCount = '4') {
    openBookDialog(invalidCount);
    bookDialog().find('[bind="reviewButton"]').should('have.text', 'Review invalid ISBNs').click();
    cy.get('.dialog-container').should('have.length', 2);
  }

  function typeFix(value) {
    review().find('[bind="fixInput"]').clear();
    review().find('[bind="fixInput"]').type(value);
  }

  function shows(position, row, value, reason) {
    review().find('[bind="position"]').should('have.text', position);
    review().find('[bind="rowNumber"]').should('have.text', row);
    review().find('[bind="currentValue"]').should('have.text', value);
    review().find('[bind="reason"]').should('contain', reason);
  }

  function stepButtonsEnabled() {
    review().find('[bind="closeButton"]').should('not.be.disabled');
    review().find('[bind="nextButton"]').should('not.be.disabled');
    review().find('[bind="skipButton"]').should('not.be.disabled');
    review().find('[bind="saveButton"]').should('not.be.disabled');
  }

  beforeEach(function () {
    cy.intercept('POST', '**/command/core/edit-one-cell*').as('editOneCell');
  });

  it('Steps through the invalid ISBNs of the page and says why each is invalid', function () {
    cy.loadAndVisitProject(fixture);
    openReview();

    review().find('[bind="dialogHeader"]').should('contain', 'on this page');
    review().find('[bind="scope"]').should('contain', 'current page');
    shows('Invalid ISBN 1 of 4', '2', '978074327356', 'Wrong length: it has 12 characters');
    review().find('[bind="reasonLabel"]').should('have.text', 'Why it is invalid');
    review().find('[bind="previousButton"]').should('be.disabled');

    review().find('[bind="nextButton"]').click();
    shows('Invalid ISBN 2 of 4', '3', '0-306-40615-3', 'Wrong check digit');
    review().find('[bind="nextButton"]').click();
    shows('Invalid ISBN 3 of 4', '4', '9780A43273565', 'Bad characters');
    review().find('[bind="nextButton"]').click();
    shows('Invalid ISBN 4 of 4', '5', '1234567890123', 'must start with 978 or 979');

    review().find('[bind="previousButton"]').click();
    shows('Invalid ISBN 3 of 4', '4', '9780A43273565', 'Bad characters');
  });

  it('Saves a valid fix as one undoable edit and rejects an invalid or blank one', function () {
    cy.loadAndVisitProject(fixture);
    openReview();

    // still invalid: not saved, the dialog stays on the same ISBN
    typeFix('97807432735');
    review().find('[bind="saveButton"]').click();
    review()
      .find('[bind="fixError"]')
      .should('be.visible')
      .and('contain', 'still invalid')
      .and('contain', '11 characters');
    review().find('[bind="position"]').should('have.text', 'Invalid ISBN 1 of 4');

    // one character: the reason says "1 character", not "1 characters"
    typeFix('5');
    review().find('[bind="saveButton"]').click();
    review().find('[bind="fixError"]').should('be.visible').and('contain', 'it has 1 character,');

    // blank: not saved either
    review().find('[bind="fixInput"]').clear();
    review().find('[bind="saveButton"]').click();
    review().find('[bind="fixError"]').should('be.visible').and('have.text', 'Enter an ISBN, or use Skip.');
    review().find('[bind="position"]').should('have.text', 'Invalid ISBN 1 of 4');
    cy.get('#or-proj-undoRedo').should('contain', '0 / 0');

    // valid, typed with hyphens and spaces round it: saved as typed, trimmed
    typeFix('  978-0-7432-7356-5 ');
    review().find('[bind="saveButton"]').click();
    cy.wait('@editOneCell').then((interception) => {
      const body = new URLSearchParams(interception.request.body);
      expect(body.get('row')).to.equal('1');
      expect(body.get('value')).to.equal('978-0-7432-7356-5');
    });
    review().find('[bind="position"]').should('have.text', 'Invalid ISBN 2 of 4');
    cy.assertCellEquals(1, 'isbn', '978-0-7432-7356-5');
    cy.get('#or-proj-undoRedo').should('contain', '1 / 1');

    // going back shows the fix and the value it replaced, not why that value was invalid
    review().find('[bind="previousButton"]').click();
    review().find('[bind="status"]').should('contain', 'fixed');
    review().find('[bind="currentValue"]').should('have.text', '978-0-7432-7356-5');
    review().find('[bind="reasonLabel"]').should('have.text', 'Status');
    review().find('[bind="reason"]').should('have.text', 'Fixed (was 978074327356)');
    review().find('[bind="skipButton"]').should('be.disabled');

    // saving the same value again moves on without a second edit
    review().find('[bind="saveButton"]').click();
    review().find('[bind="position"]').should('have.text', 'Invalid ISBN 2 of 4');
    cy.get('@editOneCell.all').should('have.length', 1);
    cy.get('#or-proj-undoRedo').should('contain', '1 / 1');

    // Undo reverts just that cell
    review().find('[bind="nextButton"]').click();
    review().find('[bind="nextButton"]').click();
    review().find('[bind="nextButton"]').click();
    review().find('[bind="doneButton"]').click();
    cy.get('.dialog-container').should('have.length', 1);
    bookDialog().find('[bind="cancelButton"]').click();
    cy.get('#notification-container a[bind="undoLink"]').click();
    cy.assertCellEquals(1, 'isbn', '978074327356');
  });

  it('Skips ISBNs, shows the counts and goes back with the warning updated', function () {
    cy.loadAndVisitProject(fixture);
    openReview();

    // a lowercase x is accepted: 0-8044-2957-X
    typeFix('080442957x');
    review().find('[bind="saveButton"]').click();
    cy.wait('@editOneCell');
    review().find('[bind="position"]').should('have.text', 'Invalid ISBN 2 of 4');

    review().find('[bind="skipButton"]').click();
    review().find('[bind="position"]').should('have.text', 'Invalid ISBN 3 of 4');
    review().find('[bind="previousButton"]').click();
    review().find('[bind="status"]').should('contain', 'skipped');
    review().find('[bind="nextButton"]').click();
    review().find('[bind="skipButton"]').click();
    review().find('[bind="skipButton"]').click();

    review().find('[bind="summary"]').should('have.text', 'Review finished. Fixed: 1. Skipped: 3.');
    review().find('[bind="previousButton"]').should('not.be.visible');
    review().find('[bind="closeButton"]').should('not.be.visible');
    review().find('[bind="doneButton"]').click();

    cy.get('.dialog-container').should('have.length', 1);
    bookDialog().find('[bind="invalidIsbnWarning"]').should('be.visible');
    bookDialog().find('[bind="invalidCount"]').should('contain', '3');
    // the skipped rows are unchanged
    cy.assertCellEquals(2, 'isbn', '0-306-40615-3');
  });

  it('Closes early with the Close button and counts the warning again', function () {
    cy.loadAndVisitProject(fixture);
    openReview();

    typeFix('0-8044-2957-X');
    review().find('[bind="saveButton"]').click();
    cy.wait('@editOneCell');
    review().find('[bind="position"]').should('have.text', 'Invalid ISBN 2 of 4');

    review().find('[bind="closeButton"]').should('have.text', 'Close').click();
    cy.get('.dialog-container').should('have.length', 1);
    bookDialog().find('[bind="invalidIsbnWarning"]').should('be.visible');
    bookDialog().find('[bind="invalidCount"]').should('contain', '3');

    // Escape still closes the Add book details dialog
    cy.get('body').type('{esc}');
    cy.get('.dialog-container').should('not.exist');
  });

  it('Keeps the grid on page 2 after a fix, so the warning counts the same rows', function () {
    // 10 valid ISBNs on page 1 (Show: 10), then 3 invalid ones on page 2
    const pagedFixture = [['isbn']];
    for (let i = 0; i < 10; i++) {
      pagedFixture.push(['9780743273565']);
    }
    pagedFixture.push(['978074327356'], ['0-306-40615-3'], ['9780A43273565']);
    cy.intercept('POST', '**/command/core/get-rows*').as('getRows');
    cy.loadAndVisitProject(pagedFixture);

    cy.get('.viewpanel-paging').find('a').contains('next').click();
    cy.get('#viewpanel-paging-current-min-row').should('have.value', 11);
    openReview('3');
    shows('Invalid ISBN 1 of 3', '11', '978074327356', 'Wrong length');

    typeFix('978-0-7432-7356-5');
    review().find('[bind="saveButton"]').click();
    cy.wait('@editOneCell');
    // the grid reloads after the edit: it stays on page 2
    cy.wait('@getRows');
    cy.get('#viewpanel-paging-current-min-row').should('have.value', 11);
    cy.assertCellEquals(0, 'isbn', '978-0-7432-7356-5');

    review().find('[bind="skipButton"]').click();
    review().find('[bind="skipButton"]').click();
    review().find('[bind="summary"]').should('have.text', 'Review finished. Fixed: 1. Skipped: 2.');
    review().find('[bind="doneButton"]').click();

    cy.get('.dialog-container').should('have.length', 1);
    bookDialog().find('[bind="invalidIsbnWarning"]').should('be.visible');
    bookDialog().find('[bind="invalidCount"]').should('contain', '2');
    cy.get('#viewpanel-paging-current-min-row').should('have.value', 11);
  });

  it('Closes only the review with Escape, and hides the warning when every ISBN is fixed', function () {
    cy.loadAndVisitProject([['isbn'], ['9780743273565'], ['0-306-40615-3']]);
    openBookDialog('1');

    // focus in the review
    bookDialog().find('[bind="reviewButton"]').click();
    review().find('[bind="fixInput"]').type('{esc}');
    cy.get('.dialog-container').should('have.length', 1);

    // focus outside the review: after a click on the grey backdrop
    bookDialog().find('[bind="reviewButton"]').click();
    cy.get('.dialog-overlay').last().click('topLeft');
    cy.get('body').type('{esc}');
    cy.get('.dialog-container').should('have.length', 1);

    // a key event from the backdrop itself
    bookDialog().find('[bind="reviewButton"]').click();
    cy.get('.dialog-overlay').last().trigger('keydown', { key: 'Escape' });
    cy.get('.dialog-container').should('have.length', 1);

    bookDialog().find('[bind="reviewButton"]').click();
    typeFix('0-306-40615-2{enter}');
    cy.wait('@editOneCell');
    review().find('[bind="summary"]').should('have.text', 'Review finished. Fixed: 1. Skipped: 0.');
    review().find('[bind="doneButton"]').click();

    cy.get('.dialog-container').should('have.length', 1);
    bookDialog().find('[bind="invalidIsbnWarning"]').should('not.be.visible');
    // Escape still closes the Add book details dialog
    cy.get('body').type('{esc}');
    cy.get('.dialog-container').should('not.exist');
  });

  it('Ignores Escape while a fix is being saved', function () {
    cy.loadAndVisitProject(fixture);
    cy.intercept('POST', '**/command/core/edit-one-cell*', (req) => {
      req.on('response', (res) => {
        res.setDelay(1000);
      });
    }).as('slowEdit');
    openReview();

    typeFix('978-0-7432-7356-5');
    review().find('[bind="saveButton"]').click();
    review().find('[bind="saveButton"]').should('be.disabled');
    cy.get('body').type('{esc}');
    cy.wait('@slowEdit');
    // the review stayed open and moved on once the edit was saved
    cy.get('.dialog-container').should('have.length', 2);
    review().find('[bind="position"]').should('have.text', 'Invalid ISBN 2 of 4');
    stepButtonsEnabled();
  });

  it('Shows the server error and lets the user go on', function () {
    cy.loadAndVisitProject(fixture);
    cy.intercept('POST', '**/command/core/edit-one-cell*', {
      body: { code: 'error', message: 'Something went wrong on the server.' },
    }).as('editError');
    openReview();

    typeFix('978-0-7432-7356-5');
    review().find('[bind="saveButton"]').click();
    cy.wait('@editError');
    review()
      .find('[bind="fixError"]')
      .should('be.visible')
      .and('contain', 'could not be saved')
      .and('contain', 'Something went wrong on the server.');
    review().find('[bind="position"]').should('have.text', 'Invalid ISBN 1 of 4');
    review().find('[bind="fixInput"]').should('have.value', '978-0-7432-7356-5');
    stepButtonsEnabled();

    review().find('[bind="nextButton"]').click();
    review().find('[bind="position"]').should('have.text', 'Invalid ISBN 2 of 4');
    cy.assertCellEquals(1, 'isbn', '978074327356');
  });

  it('Stays usable when the history erasure confirmation is cancelled', function () {
    cy.loadAndVisitProject(fixture);

    // make a fix and undo it, so that the next edit would erase it from the history
    openReview();
    typeFix('978-0-7432-7356-5');
    review().find('[bind="saveButton"]').click();
    cy.wait('@editOneCell');
    review().find('[bind="closeButton"]').click();
    bookDialog().find('[bind="cancelButton"]').click();
    cy.get('#notification-container a[bind="undoLink"]').click();
    cy.assertCellEquals(1, 'isbn', '978074327356');
    cy.get('#or-proj-undoRedo').should('contain', '0 / 1');

    openReview();
    typeFix('978-0-7432-7356-5');

    // Cancel
    review().find('[bind="saveButton"]').click();
    cy.get('.history-erasure-dialog').should('be.visible');
    cy.get('.history-erasure-dialog [bind="cancelButton"]').click();
    cy.get('.history-erasure-dialog').should('not.exist');
    cy.get('.dialog-container').should('have.length', 2);
    review().find('[bind="position"]').should('have.text', 'Invalid ISBN 1 of 4');
    stepButtonsEnabled();

    // Escape closes only the confirmation
    review().find('[bind="saveButton"]').click();
    cy.get('.history-erasure-dialog').should('be.visible');
    cy.get('body').type('{esc}');
    cy.get('.history-erasure-dialog').should('not.exist');
    cy.get('.dialog-container').should('have.length', 2);
    stepButtonsEnabled();
    cy.get('#or-proj-undoRedo').should('contain', '0 / 1');

    // Apply anyway saves the fix
    review().find('[bind="saveButton"]').click();
    cy.get('.history-erasure-dialog [bind="okButton"]').click();
    cy.wait('@editOneCell');
    review().find('[bind="position"]').should('have.text', 'Invalid ISBN 2 of 4');
    cy.assertCellEquals(1, 'isbn', '978-0-7432-7356-5');
    cy.get('#or-proj-undoRedo').should('contain', '1 / 1');
  });
});
