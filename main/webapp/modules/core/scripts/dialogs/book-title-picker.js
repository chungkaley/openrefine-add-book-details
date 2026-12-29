/*
 * Title picker for "Add book details" in title mode (GroupProject/design.md, Kaley K1-K13).
 *
 * BookTitlePicker.start searches Open Library for the distinct titles of a column (command search-book-titles), lets
 * the user choose a book for each title that matches several, and then calls onRun with the titleEditions mapping
 * {normalized title: edition key} that add-book-details stores. A title with one match is chosen automatically (K2),
 * a title with no match or skipped gets no entry, so its rows stay blank (K3, K10), and Cancel changes nothing.
 */
var BookTitlePicker = {};

/**
 * @param {Object} options
 * @param {string} options.columnName the column with the titles
 * @param {string} options.editionPreference best-match, newest or oldest
 * @param {string} options.language a MARC code such as eng, or '' for any language
 * @param {function(Object)} options.onRun called with the titleEditions mapping, unless the user cancels
 */
BookTitlePicker.start = function(options) {
  var dismissBusy = DialogSystem.showBusy($.i18n('core-views/book-title-picker-searching'));
  Refine.postCSRF(
    "command/core/search-book-titles?" + $.param({ project: theProject.id }),
    {
      columnName: options.columnName,
      editionPreference: options.editionPreference,
      language: options.language,
      // the same row filter add-book-details gets, so the search and the operation see the same rows
      engine: JSON.stringify(ui.browsingEngine.getJSON())
    },
    function(o) {
      dismissBusy();
      if (o.code === 'error') {
        alert($.i18n('core-views/book-title-picker-search-error', o.message));
        return;
      }
      var needsChoice = o.titles.some(function(t) { return t.candidates.length > 1; });
      if (needsChoice) {
        BookTitlePicker.show(o.titles, options.onRun);
      } else {
        // no title needs a choice: the picker does not open (K2)
        options.onRun(BookTitlePicker.autoChosen(o.titles));
      }
    },
    "json",
    function(xhr) {
      dismissBusy();
      alert($.i18n('core-views/book-title-picker-search-error', xhr.statusText || ''));
    }
  );
};

/** The mapping for the titles with exactly one match (K2). */
BookTitlePicker.autoChosen = function(titles) {
  var titleEditions = {};
  titles.forEach(function(t) {
    if (t.candidates.length === 1) {
      titleEditions[t.title] = t.candidates[0].editionKey;
    }
  });
  return titleEditions;
};

/** Most author names shown for a candidate. */
BookTitlePicker.MAX_AUTHORS = 3;

/**
 * The author names to show: repeats left out (ignoring case and spaces at the ends) and at most MAX_AUTHORS, then
 * "and N more". Open Library's lists can repeat names and run to dozens, e.g. for an omnibus.
 */
BookTitlePicker.authors = function(names) {
  var seen = {};
  var unique = names.map(function(n) { return n.trim(); }).filter(function(n) {
    var key = n.toLowerCase();
    if (!key || seen[key]) {
      return false;
    }
    seen[key] = true;
    return true;
  });
  var shown = unique.slice(0, BookTitlePicker.MAX_AUTHORS).join(', ');
  return unique.length > BookTitlePicker.MAX_AUTHORS
    ? $.i18n('core-views/book-title-picker-more-authors', shown, unique.length - BookTitlePicker.MAX_AUTHORS)
    : shown;
};

/** One line about a candidate: authors, first publication, the edition that would be fetched, readers (K4, K5). */
BookTitlePicker.describe = function(candidate) {
  var parts = [];
  var authors = BookTitlePicker.authors(candidate.authorNames);
  if (authors) {
    parts.push($.i18n('core-views/book-title-picker-by', authors));
  }
  if (candidate.firstPublishYear != null) {
    parts.push($.i18n('core-views/book-title-picker-first-published', candidate.firstPublishYear));
  }
  var edition = [candidate.editionPublisher, candidate.editionPublishDate, candidate.editionLanguage]
      .filter(function(s) { return s; }).join(', ');
  if (edition) {
    parts.push($.i18n('core-views/book-title-picker-edition', edition));
  }
  if (candidate.readerCount != null) { // no count: show nothing (K5)
    parts.push($.i18n('core-views/book-title-picker-readers', candidate.readerCount));
  }
  return parts.join(' · ');
};

/** Shows every title with a match in one combined list (K7), single matches pre-selected (K2). */
BookTitlePicker.show = function(titles, onRun) {
  var frame = $(DOM.loadHTML("core", "scripts/dialogs/book-title-picker.html"));
  var elmts = DOM.bind(frame);
  elmts.dialogHeader.text($.i18n('core-views/book-title-picker-title'));
  elmts.intro.text($.i18n('core-views/book-title-picker-intro'));
  elmts.continueButton.text($.i18n('core-views/book-title-picker-continue'));
  elmts.cancelButton.text($.i18n('core-buttons/cancel'));

  var failed = titles.filter(function(t) { return t.error; }).length;
  var notFound = titles.filter(function(t) { return !t.error && t.candidates.length === 0; }).length;
  if (notFound > 0) {
    elmts.notFound.text($.i18n('core-views/book-title-picker-not-found', notFound)).show();
  }
  if (failed > 0) {
    elmts.searchFailed.text($.i18n('core-views/book-title-picker-search-failed', failed)).show();
  }

  titles.filter(function(t) { return t.candidates.length > 0; }).forEach(function(t, i) {
    var name = 'book-title-picker-' + i;
    var block = $('<div>').addClass('book-title-picker-title').attr('data-title', t.title)
        .css({ 'margin-bottom': '1em' }).appendTo(elmts.titleList);
    var heading = $('<div>').css({ 'font-weight': 'bold', 'margin-bottom': '0.3em' }).text(t.text).appendTo(block);
    $('<span>').css({ 'font-weight': 'normal', 'color': '#666' })
        .text(' (' + $.i18n('core-views/book-title-picker-rows', t.rows) + ')').appendTo(heading);

    t.candidates.forEach(function(c) {
      var label = $('<label>').addClass('book-title-picker-candidate').css({ 'display': 'block', 'margin': '0.2em 0' })
          .appendTo(block);
      var radio = $('<input type="radio">').attr('name', name).val(c.editionKey).appendTo(label);
      if (t.candidates.length === 1) {
        radio.prop('checked', true);
      }
      $('<span>').text(' ' + c.title).appendTo(label);
      $('<span>').css({ 'color': '#666', 'font-size': '0.9em' }).text(' — ' + BookTitlePicker.describe(c))
          .appendTo(label);
    });
    var skip = $('<label>').addClass('book-title-picker-skip').css({ 'display': 'block', 'margin': '0.2em 0' })
        .appendTo(block);
    $('<input type="radio">').attr('name', name).val('').appendTo(skip);
    $('<span>').text(' ' + $.i18n('core-views/book-title-picker-skip')).appendTo(skip);
  });

  var level = DialogSystem.showDialog(frame);
  var dismiss = function() { DialogSystem.dismissUntil(level - 1); };

  elmts.cancelButton.on('click', dismiss); // K10: nothing changes
  elmts.continueButton.on('click', function() {
    var titleEditions = {};
    var unanswered = false;
    elmts.titleList.find('.book-title-picker-title').each(function() {
      var checked = $(this).find('input[type="radio"]:checked');
      if (checked.length === 0) {
        unanswered = true;
      } else if (checked.val()) {
        titleEditions[$(this).attr('data-title')] = checked.val();
      }
    });
    if (unanswered) {
      elmts.chooseAll.text($.i18n('core-views/book-title-picker-choose-all')).show();
      return;
    }
    dismiss();
    onRun(titleEditions);
  });
};
