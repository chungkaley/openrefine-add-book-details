describe(__filename, function () {
  const fixture = [['title'], ['The Great Gatsby'], ['the great gatsby'], ['Dracula'], ['Zxqv Plorbin'], ['']];

  function candidate(title, editionKey, extra) {
    return Object.assign(
      {
        workKey: 'OL1W',
        title: title,
        authorNames: [],
        firstPublishYear: null,
        editionCount: null,
        readerCount: null,
        editionKey: editionKey,
        editionPublishDate: '',
        editionPublisher: '',
        editionLanguage: '',
      },
      extra
    );
  }

  // What search-book-titles answers: one match for Gatsby, three for Dracula, none for the made-up title
  const gatsby = {
    title: 'the great gatsby',
    text: 'The Great Gatsby',
    rows: 2,
    candidates: [candidate('The Great Gatsby', 'OL1M')],
  };
  const dracula = {
    title: 'dracula',
    text: 'Dracula',
    rows: 1,
    candidates: [
      candidate('Dracula', 'OL2M', {
        authorNames: ['Bram Stoker'],
        firstPublishYear: 1897,
        readerCount: 120,
        editionPublisher: 'Penguin',
        editionPublishDate: '2003',
        editionLanguage: 'eng',
      }),
      candidate("Bram Stoker's Dracula", 'OL3M'),
      // Open Library's author lists can repeat names and run to dozens
      candidate("Dracula's Guest", 'OL4M', {
        authorNames: ['Bram Stoker', 'Bram Stoker', 'Mary Shelley', 'R. L. Stevenson', 'Fay Weldon', 'BRAM STOKER '],
      }),
    ],
  };
  const noMatch = { title: 'zxqv plorbin', text: 'Zxqv Plorbin', rows: 1, candidates: [] };

  function stubCommands(titles) {
    cy.intercept('POST', '**/command/core/search-book-titles*', { body: { code: 'ok', titles: titles } }).as('search');
    cy.intercept('POST', '**/command/core/add-book-details*', { body: { code: 'ok' } }).as('addBookDetails');
  }

  function fetchInTitleMode() {
    cy.columnActionClick('title', ['Edit column', 'Add book details…']);
    cy.waitForDialogPanel();
    cy.get('.dialog-container input[name="book-details-mode"][value="title"]').check();
  }

  function titleEditionsSent() {
    return cy.wait('@addBookDetails').then((interception) => {
      const query = new URL(interception.request.url).searchParams;
      expect(query.get('lookupMode')).to.equal('title');
      return JSON.parse(query.get('titleEditions'));
    });
  }

  it('Lets the user choose a book for a title with several matches', function () {
    stubCommands([gatsby, dracula, noMatch]);
    cy.loadAndVisitProject(fixture);
    fetchInTitleMode();
    cy.get('.dialog-container [bind="editionSelect"]').select('newest');
    cy.get('.dialog-container [bind="languageSelect"]').select('chi');
    cy.get('.dialog-container [bind="okButton"]').click();

    cy.wait('@search').then((interception) => {
      const body = new URLSearchParams(interception.request.body);
      expect(body.get('columnName')).to.equal('title');
      expect(body.get('editionPreference')).to.equal('newest');
      expect(body.get('language')).to.equal('chi');
      expect(JSON.parse(body.get('engine'))).to.have.property('facets');
    });

    // one combined list with the titles that matched; the title with no match is only counted
    cy.get('.book-title-picker-title').should('have.length', 2);
    cy.get('.dialog-container [bind="notFound"]').should('be.visible').and('contain', '1');
    cy.get('.book-title-picker-title[data-title="the great gatsby"] input[value="OL1M"]').should('be.checked');
    cy.get('.book-title-picker-title[data-title="dracula"] .book-title-picker-candidate')
      .first()
      .should('contain', 'by Bram Stoker')
      .and('contain', 'first published 1897')
      .and('contain', 'edition: Penguin, 2003, eng')
      .and('contain', 'readers: 120');
    // repeats left out, at most 3 names shown
    cy.get('.book-title-picker-title[data-title="dracula"] .book-title-picker-candidate')
      .eq(2)
      .should('contain', 'by Bram Stoker, Mary Shelley, R. L. Stevenson and 1 more');
    cy.get('.book-title-picker-title[data-title="dracula"] input[type="radio"]:checked').should('not.exist');

    cy.get('.book-title-picker-title[data-title="dracula"] input[value="OL3M"]').check();
    cy.get('.dialog-container [bind="continueButton"]').click();

    titleEditionsSent().should('deep.equal', { 'the great gatsby': 'OL1M', dracula: 'OL3M' });
  });

  it('Needs a choice or Skip for every title, and a skipped title gets no book', function () {
    stubCommands([gatsby, dracula]);
    cy.loadAndVisitProject(fixture);
    fetchInTitleMode();
    cy.get('.dialog-container [bind="okButton"]').click();

    cy.get('.dialog-container [bind="continueButton"]').click();
    cy.get('.dialog-container [bind="chooseAll"]').should('be.visible');
    cy.get('.book-title-picker-title').should('have.length', 2); // the picker stays open

    cy.get('.book-title-picker-title[data-title="dracula"] .book-title-picker-skip input').check();
    cy.get('.dialog-container [bind="continueButton"]').click();

    titleEditionsSent().should('deep.equal', { 'the great gatsby': 'OL1M' });
  });

  it('Changes nothing when the picker is cancelled', function () {
    stubCommands([gatsby, dracula]);
    cy.intercept('POST', '**/command/core/add-book-details*', cy.spy().as('addBookDetailsSpy'));
    cy.loadAndVisitProject(fixture);
    fetchInTitleMode();
    cy.get('.dialog-container [bind="okButton"]').click();

    cy.get('.book-title-picker-title').should('have.length', 2);
    cy.get('.dialog-container [bind="cancelButton"]').click();

    cy.get('.book-title-picker-title').should('not.exist');
    // a request sent by mistake would arrive after a CSRF token fetch, so give it time
    // eslint-disable-next-line cypress/no-unnecessary-waiting
    cy.wait(1000);
    cy.get('@addBookDetailsSpy').should('not.have.been.called');
  });

  it('Runs straight away when no title needs a choice', function () {
    stubCommands([gatsby, noMatch]);
    cy.loadAndVisitProject(fixture);
    fetchInTitleMode();
    cy.get('.dialog-container [bind="okButton"]').click();

    titleEditionsSent().should('deep.equal', { 'the great gatsby': 'OL1M' });
    cy.get('.book-title-picker-title').should('not.exist');
  });
});
