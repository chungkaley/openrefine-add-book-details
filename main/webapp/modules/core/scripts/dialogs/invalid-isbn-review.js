/*
 * Review of invalid ISBNs for "Add book details" (GroupProject/design.md, Kaley K14-K18).
 *
 * InvalidIsbnReview.kind and InvalidIsbnReview.reason check a cell value by the same rules as the operation's
 * IsbnCleaner, so the dialog's warning counts the rows the operation will skip. InvalidIsbnReview.show goes through the
 * invalid ISBNs of the rows shown on the current page one at a time. "Save fix" writes one cell with edit-one-cell,
 * so each fix is one history entry that Undo reverts.
 */
var InvalidIsbnReview = {};

/**
 * The text IsbnCleaner validates: NFKC, an optional "ISBN" / "ISBN-13:" label, every kind of dash and space removed,
 * upper case (so a lowercase x is accepted). Null for a blank value.
 */
InvalidIsbnReview.cleanText = function(value) {
  if (value === null || value === undefined) return null;
  var text = String(value).normalize('NFKC')
      .replace(/^[\p{Z}\t\n\u000B\f\r\u001C-\u001F]+|[\p{Z}\t\n\u000B\f\r\u001C-\u001F]+$/gu, '');
  var separators = /[\p{Pd}\p{Z}\t\n\u000B\f\r]+/gu;
  var label = /^ISBN(?:[\p{Pd} \t\n\u000B\f\r]?1[03](?=[ \t\n\u000B\f\r:\p{Pd}]))?[ \t\n\u000B\f\r:]*/iu;
  if (text.replace(separators, '') === '') return null;
  text = text.replace(label, '');
  // the Java validator also trims control characters from both ends before checking
  return text.replace(separators, '').replace(/^[\x00-\x20]+|[\x00-\x20]+$/g, '').toUpperCase();
};

/**
 * Why a value is not a valid ISBN: 'characters', 'length', 'prefix' (an ISBN-13 not starting with 978 or 979) or
 * 'check-digit'. Null for a valid ISBN-10 or ISBN-13, and for a blank value.
 */
InvalidIsbnReview.reason = function(value) {
  var text = InvalidIsbnReview.cleanText(value);
  if (text === null) return null;
  var k;
  var sum = 0;
  if (/^\d{9}[\dX]$/.test(text)) {
    for (k = 0; k < 10; k++) sum += (10 - k) * (text[k] === 'X' ? 10 : Number(text[k]));
    return sum % 11 === 0 ? null : 'check-digit';
  }
  if (/^97[89]\d{10}$/.test(text)) {
    for (k = 0; k < 13; k++) sum += Number(text[k]) * (k % 2 === 0 ? 1 : 3);
    return sum % 10 === 0 ? null : 'check-digit';
  }
  // an X is allowed only as the last character of an ISBN-10
  if (/[^0-9X]/.test(text) || /X./.test(text) || (text.length === 13 && /X$/.test(text))) return 'characters';
  if (text.length !== 10 && text.length !== 13) return 'length';
  return 'prefix';
};

/** 'blank', 'invalid' or 'valid'. */
InvalidIsbnReview.kind = function(value) {
  if (InvalidIsbnReview.cleanText(value) === null) return 'blank';
  return InvalidIsbnReview.reason(value) === null ? 'valid' : 'invalid';
};

/** The sentence that says why a value is invalid. */
InvalidIsbnReview.describeReason = function(value) {
  var reason = InvalidIsbnReview.reason(value);
  if (reason === 'length') {
    return $.i18n('core-views/invalid-isbn-review-reason-length', InvalidIsbnReview.cleanText(value).length);
  }
  return reason ? $.i18n('core-views/invalid-isbn-review-reason-' + reason) : '';
};

/**
 * @param {Object} options
 * @param {Array<{row: number, rowIndex: number, cellIndex: number, value: string}>} options.items the invalid ISBNs,
 *     row being the row number shown to the user (rowIndex + 1)
 * @param {function({fixed: number, skipped: number})} [options.onClose] called when the dialog closes: Done, Close or
 *     Escape
 */
InvalidIsbnReview.show = function(options) {
  if (!options.items || options.items.length === 0) return;
  var items = options.items.map(function(item) {
    return $.extend({}, item, {
      originalValue: item.value,
      reasonText: InvalidIsbnReview.describeReason(item.value),
      status: null
    });
  });
  var current = 0;
  var saving = false;

  var frame = $(DOM.loadHTML("core", "scripts/dialogs/invalid-isbn-review.html"));
  var elmts = DOM.bind(frame);
  elmts.dialogHeader.text($.i18n('core-views/invalid-isbn-review-title'));
  elmts.scope.text($.i18n('core-views/invalid-isbn-review-scope'));
  elmts.rowLabel.text($.i18n('core-views/invalid-isbn-review-row'));
  elmts.valueLabel.text($.i18n('core-views/invalid-isbn-review-value'));
  elmts.fixLabel.text($.i18n('core-views/invalid-isbn-review-fix'));
  elmts.closeButton.text($.i18n('core-views/invalid-isbn-review-close'));
  elmts.previousButton.text($.i18n('core-views/invalid-isbn-review-previous'));
  elmts.nextButton.text($.i18n('core-views/invalid-isbn-review-next'));
  elmts.skipButton.text($.i18n('core-views/invalid-isbn-review-skip'));
  elmts.saveButton.text($.i18n('core-views/invalid-isbn-review-save'));
  elmts.doneButton.text($.i18n('core-views/invalid-isbn-review-done'));

  var counts = function() {
    var fixed = items.filter(function(item) { return item.status === 'fixed'; }).length;
    // an ISBN passed over with Next counts as skipped: its row is still skipped by the fetch
    return { fixed: fixed, skipped: items.length - fixed };
  };

  var render = function() {
    var item = items[current];
    elmts.position.text($.i18n('core-views/invalid-isbn-review-position', current + 1, items.length));
    elmts.status.text(item.status ? $.i18n('core-views/invalid-isbn-review-status-' + item.status) : '');
    elmts.rowNumber.text(item.row);
    elmts.currentValue.text(item.value);
    if (item.status === 'fixed') {
      // the value shown is the valid fix, so say what it replaced rather than why the old one was invalid
      elmts.reasonLabel.text($.i18n('core-views/invalid-isbn-review-status'));
      elmts.reason.text($.i18n('core-views/invalid-isbn-review-fixed-was', item.originalValue));
    } else {
      elmts.reasonLabel.text($.i18n('core-views/invalid-isbn-review-reason'));
      elmts.reason.text(item.reasonText);
    }
    elmts.fixInput.val(item.value);
    elmts.fixError.hide();
    updateButtons();
    elmts.fixInput.trigger('focus');
  };

  var updateButtons = function() {
    elmts.stepButtons.find('button').prop('disabled', saving);
    if (!saving) {
      elmts.previousButton.prop('disabled', current === 0);
      elmts.skipButton.prop('disabled', items[current].status === 'fixed');
    }
  };

  var showSummary = function() {
    var c = counts();
    elmts.itemPanel.hide();
    elmts.stepButtons.hide();
    elmts.summary.text($.i18n('core-views/invalid-isbn-review-summary', c.fixed, c.skipped));
    elmts.summaryPanel.show();
    elmts.doneButton.show().trigger('focus');
  };

  var advance = function() {
    if (current < items.length - 1) {
      current++;
      render();
    } else {
      showSummary();
    }
  };

  var showError = function(message) {
    elmts.fixError.text(message).show();
  };

  var setBusy = function(busy) {
    saving = busy;
    updateButtons();
  };

  var save = function() {
    if (saving) return;
    var item = items[current];
    var value = jQueryTrim(elmts.fixInput.val());
    if (InvalidIsbnReview.kind(value) === 'blank') {
      showError($.i18n('core-views/invalid-isbn-review-empty'));
      return;
    }
    if (InvalidIsbnReview.kind(value) === 'invalid') {
      showError($.i18n('core-views/invalid-isbn-review-still-invalid', InvalidIsbnReview.describeReason(value)));
      return;
    }
    if (item.status === 'fixed' && value === item.value) {
      advance(); // already saved: no second, identical history entry
      return;
    }
    setBusy(true);
    Refine.postCoreProcess(
      "edit-one-cell",
      {},
      { row: item.rowIndex, cell: item.cellIndex, value: value, type: 'text' },
      // the rows stay where they are, so the grid stays on the same page and the warning counts the same rows
      { cellsChanged: true, rowIdsPreserved: true, recordIdsPreserved: true },
      {
        onDone: function(o) {
          item.value = value;
          item.status = 'fixed';
          setBusy(false);
          advance();
          if (o.cell) {
            if (o.cell.r) {
              o.cell.r = o.pool.recons[o.cell.r];
            }
            // the page's rows are what the dialog's warning counts, so it is right before the grid reloads
            ui.dataTableView._updateCell(item.rowIndex, item.cellIndex, o.cell);
          }
        },
        onError: function(o) {
          setBusy(false); // the typed value stays, to correct and save again
          showError($.i18n('core-views/invalid-isbn-review-save-error', o.message || ''));
        },
        // "Confirm erasure of project history" closed with Cancel or Escape: nothing was sent
        onCancel: function() {
          setBusy(false);
        }
      }
    );
  };

  var level = DialogSystem.showDialog(frame, function() {
    $(document).off('keydown.invalid-isbn-review');
    // DialogSystem.dismissUntil turns Escape off for every dialog after this runs, so turn it back on for the dialogs
    // still open (Add book details) once the dismissal is done
    setTimeout(function() {
      if (DialogSystem._layers.length > 0) {
        DialogSystem.setupEscapeKeyHandling();
      }
    }, 0);
    if (options.onClose) {
      options.onClose(counts());
    }
  });
  var dismiss = function() { DialogSystem.dismissUntil(level - 1); };

  // DialogSystem binds one Escape handler on window per open dialog, so with Add book details below, one Escape would
  // close both. Turn those off while the review is open and close only the review. On document, so this runs before
  // the window handler of a dialog opened on top (the history confirmation, the busy dialog), which closes that one.
  DialogSystem.pauseEscapeKeyHandling();
  $(document).on('keydown.invalid-isbn-review', function(event) {
    if (event.key !== 'Escape') return;
    // while saving, the warning must not be counted again before edit-one-cell is done
    if (saving || DialogSystem._layers.length !== level) return;
    dismiss();
  });

  elmts.previousButton.on('click', function() {
    if (current > 0) {
      current--;
      render();
    }
  });
  elmts.nextButton.on('click', advance);
  elmts.skipButton.on('click', function() {
    items[current].status = 'skipped';
    advance();
  });
  elmts.saveButton.on('click', save);
  elmts.fixInput.on('keydown', function(event) {
    if (event.key === 'Enter') {
      event.preventDefault();
      save();
    }
  });
  elmts.closeButton.on('click', dismiss);
  elmts.doneButton.on('click', dismiss);

  render();
};
