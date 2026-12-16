/**
 * Reader's World Atlas: public live reads and authenticated, append-only writes.
 * Bind this project to the existing reading sheet and deploy as the authorized setup account.
 * Never put a connection code in this file, the website, or the Android APK.
 */
const BOOK_MAP = Object.freeze({
  sheetId: '1vA4ALaNS7Zzmreb69lO7c04d4bb8k2chWaQFKOx5eUU',
  tabId: 0,
  headers: ['Title', 'Author', 'Genre', 'Gender', 'Country'],
  limits: [300, 240, 120, 80, 120],
  keyProperty: 'BOOK_MAP_WRITE_KEY_HASH',
  pendingProperty: 'BOOK_MAP_PENDING_WRITE',
  metadataPrefix: 'BOOK_MAP_REQUEST_',
  maxRequestLength: 16384,
  lockWaitMs: 10000
});

/** Public, read-only feed. The underlying reading sheet is already public. */
function doGet(event) {
  const callback = event && event.parameter && event.parameter.callback;
  if (callback !== undefined &&
      (typeof callback !== 'string' || callback.length > 128 ||
       !/^__bookMap_[A-Za-z0-9_]+$/.test(callback))) {
    return jsonOutput_(failure_('INVALID_CALLBACK', 'Invalid callback name.', false));
  }
  let response;
  try {
    response = withLock_(function () { return snapshot_(openBookSheet_()); });
  } catch (error) {
    response = publicError_(error);
  }
  return jsonOutput_(response, callback);
}

/** text/plain JSON avoids a browser CORS preflight; never use GET to write. */
function doPost(event) {
  let requestId;
  try {
    const request = parseRequest_(event);
    authenticate_(request.key); // No sheet access or lock before authentication.
    requestId = validRequestId_(request.requestId);
    if (request.action !== 'status' && request.action !== 'addBook') {
      fail_('INVALID_ACTION', 'Choose status or addBook.', false);
    }
    const book = request.action === 'addBook' ? validateBook_(request.book) : null;
    const response = withLock_(function () {
      const sheet = openBookSheet_();
      if (book === null) return snapshot_(sheet);
      return addBook_(sheet, requestId, book);
    });
    response.requestId = requestId;
    return jsonOutput_(response);
  } catch (error) {
    const response = publicError_(error);
    if (requestId) response.requestId = requestId;
    return jsonOutput_(response);
  }
}

function parseRequest_(event) {
  const body = event && event.postData;
  if (!body || typeof body.contents !== 'string' ||
      body.contents.length > BOOK_MAP.maxRequestLength ||
      Number(body.length || 0) > BOOK_MAP.maxRequestLength) {
    fail_('INVALID_REQUEST', 'Send a JSON request smaller than 16 KB.', false);
  }
  const type = String(body.type || '').split(';')[0].trim().toLowerCase();
  if (type !== 'text/plain' && type !== 'application/json') {
    fail_('INVALID_REQUEST', 'Send JSON using text/plain or application/json.', false);
  }
  let request;
  try { request = JSON.parse(body.contents); }
  catch (_) { fail_('INVALID_REQUEST', 'The request is not valid JSON.', false); }
  if (!isRecord_(request)) fail_('INVALID_REQUEST', 'The request must be an object.', false);
  if (Object.keys(request).some(function (key) {
    return ['action', 'key', 'requestId', 'book'].indexOf(key) === -1;
  })) fail_('INVALID_REQUEST', 'The request contains unsupported fields.', false);
  return request;
}

function authenticate_(key) {
  const expected = PropertiesService.getScriptProperties().getProperty(BOOK_MAP.keyProperty);
  if (!expected || !/^[a-f0-9]{64}$/.test(expected)) {
    fail_('NOT_CONFIGURED', 'The sheet owner needs to connect Book Map first.', false);
  }
  if (typeof key !== 'string' || !/^[A-Za-z0-9_-]{43}$/.test(key) ||
      !equalHash_(sha256_(key), expected)) {
    fail_('UNAUTHORIZED', 'The connection code is incorrect. Check the app connection settings.', false);
  }
}

function validRequestId_(value) {
  if (typeof value !== 'string' ||
      !/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(value)) {
    fail_('INVALID_REQUEST_ID', 'A UUID requestId is required.', false);
  }
  return value.toLowerCase();
}

function validateBook_(value) {
  if (!isRecord_(value)) fail_('INVALID_BOOK', 'Enter the book details.', false);
  if (Object.keys(value).some(function (key) { return BOOK_MAP.headers.indexOf(key) === -1; })) {
    fail_('INVALID_BOOK', 'Book details contain unsupported fields.', false);
  }
  const book = {};
  BOOK_MAP.headers.forEach(function (field, index) {
    let text = value[field];
    if (text === undefined && (field === 'Genre' || field === 'Gender')) text = '';
    if (typeof text !== 'string' || text.length > BOOK_MAP.limits[index] ||
        /[\u0000-\u001f\u007f-\u009f\u202a-\u202e\u2066-\u2069]/.test(text)) {
      fail_('INVALID_BOOK', field + ' must be plain text up to ' + BOOK_MAP.limits[index] + ' characters.', false);
    }
    text = text.trim().normalize('NFC');
    if ((field === 'Title' || field === 'Author' || field === 'Country') && !text) {
      fail_('INVALID_BOOK', field + ' is required.', false);
    }
    book[field] = text;
  });
  return book;
}

function withLock_(work) {
  // Script locks also work for web apps, unlike a container document lock.
  const lock = LockService.getScriptLock();
  if (!lock.tryLock(BOOK_MAP.lockWaitMs)) {
    fail_('BUSY', 'A book is being saved. Please retry in a moment.', true);
  }
  try { return work(); }
  finally { lock.releaseLock(); }
}

function openBookSheet_() {
  // getActiveSpreadsheet() is unavailable in a web-app execution.
  const spreadsheet = SpreadsheetApp.openById(BOOK_MAP.sheetId);
  if (!spreadsheet || spreadsheet.getId() !== BOOK_MAP.sheetId) {
    fail_('WRONG_SHEET', 'This connection is not attached to the Book Map sheet.', false);
  }
  const sheet = spreadsheet.getSheetById(BOOK_MAP.tabId);
  if (!sheet || sheet.getSheetId() !== BOOK_MAP.tabId) {
    fail_('WRONG_TAB', 'The original reading tab (gid 0) could not be found.', false);
  }
  const headers = sheet.getRange(1, 1, 1, 5).getDisplayValues()[0];
  if (BOOK_MAP.headers.some(function (name, index) { return headers[index].trim() !== name; })) {
    fail_('HEADERS_CHANGED', 'Columns A–E must be Title, Author, Genre, Gender, Country.', false);
  }
  return sheet;
}

function readRows_(sheet) {
  const last = sheet.getLastRow();
  if (last < 2) return [];
  return sheet.getRange(2, 1, last - 1, 5).getDisplayValues()
    .filter(function (row) { return row.some(function (cell) { return cell !== ''; }); })
    .map(bookFromCells_);
}

function bookFromCells_(row) {
  const book = {};
  BOOK_MAP.headers.forEach(function (name, index) { book[name] = String(row[index] || ''); });
  return book;
}

function bookCells_(book) {
  return BOOK_MAP.headers.map(function (name) { return book[name]; });
}

function fingerprint_(book) { return sha256_(JSON.stringify(bookCells_(book))); }

function sameBook_(left, right) {
  return BOOK_MAP.headers.every(function (name) { return left[name] === right[name]; });
}

function sameReading_(left, right) {
  return ['Title', 'Author', 'Country'].every(function (name) {
    return left[name].trim().normalize('NFC') === right[name].trim().normalize('NFC');
  });
}

function snapshot_(sheet) {
  return {ok: true, sheet: BOOK_MAP.sheetId, rows: readRows_(sheet), fetchedAt: Date.now()};
}

function requestMetadata_(sheet, requestId) {
  const found = sheet.createDeveloperMetadataFinder()
    .withKey(BOOK_MAP.metadataPrefix + requestId)
    .withVisibility(SpreadsheetApp.DeveloperMetadataVisibility.PROJECT).find();
  if (found.length > 1) fail_('REQUEST_CONFLICT', 'This saved request needs review in the sheet.', false);
  return found.length ? found[0] : null;
}

function metadataRow_(metadata) {
  const range = metadata.getLocation().getRow();
  if (!range || range.getRow() < 2) fail_('REQUEST_CONFLICT', 'The saved row could not be verified.', false);
  return range.getRow();
}

function addRequestMetadata_(sheet, row, requestId, value) {
  // Whole-row metadata follows a row when the owner inserts or sorts rows.
  sheet.getRange(row + ':' + row).addDeveloperMetadata(
    BOOK_MAP.metadataPrefix + requestId, value, SpreadsheetApp.DeveloperMetadataVisibility.PROJECT);
  SpreadsheetApp.flush();
  const metadata = requestMetadata_(sheet, requestId);
  if (!metadata) throw new Error('Request marker unavailable');
  return metadata;
}

function rowBook_(sheet, row) {
  return bookFromCells_(sheet.getRange(row, 1, 1, 5).getDisplayValues()[0]);
}

/**
 * A write-ahead journal plus a row marker closes the interruption window between
 * adding a reading and acknowledging it. It never uses visible book columns.
 * A retry either finishes the same row or reports a conflict; it cannot append
 * another copy of an uncertain write.
 */
function recoverPending_(sheet) {
  const properties = PropertiesService.getScriptProperties();
  const raw = properties.getProperty(BOOK_MAP.pendingProperty);
  if (!raw) return;
  let pending;
  try {
    pending = JSON.parse(raw);
    if (!isRecord_(pending) || pending.version !== 1) throw new Error('Invalid journal');
    pending.requestId = validRequestId_(pending.requestId);
    pending.book = validateBook_(pending.book);
    if (pending.fingerprint !== fingerprint_(pending.book) ||
        !Number.isInteger(pending.row) || pending.row < 2) throw new Error('Invalid journal');
  } catch (_) {
    fail_('PENDING_CONFLICT', 'An earlier save needs review by the sheet owner before another book can be added.', false);
  }
  let metadata = requestMetadata_(sheet, pending.requestId);
  if (!metadata) {
    // No values are written until the pending marker has been flushed.
    if (pending.row > sheet.getMaxRows()) sheet.insertRowsAfter(sheet.getMaxRows(), pending.row - sheet.getMaxRows());
    const existing = rowBook_(sheet, pending.row);
    const existingFormulas = sheet.getRange(pending.row, 1, 1, 5).getFormulas()[0];
    if (bookCells_(existing).some(function (cell) { return cell !== ''; }) ||
        existingFormulas.some(function (formula) { return formula !== ''; })) {
      fail_('PENDING_CONFLICT', 'An earlier save overlaps a row edited in the sheet. Please ask the owner to review it.', false);
    }
    metadata = addRequestMetadata_(sheet, pending.row, pending.requestId, 'pending:' + pending.fingerprint);
  }
  const marker = metadata.getValue();
  if (marker !== 'pending:' + pending.fingerprint && marker !== 'saved:' + pending.fingerprint) {
    fail_('PENDING_CONFLICT', 'An earlier save marker needs review by the sheet owner.', false);
  }
  const row = metadataRow_(metadata);
  let existing = rowBook_(sheet, row);
  const beforeFormulas = sheet.getRange(row, 1, 1, 5).getFormulas()[0];
  if (marker.indexOf('pending:') === 0 &&
      bookCells_(existing).every(function (cell) { return cell === ''; }) &&
      beforeFormulas.every(function (formula) { return formula === ''; })) {
    const text = bookCells_(pending.book).map(function (value) {
      return SpreadsheetApp.newRichTextValue().setText(value).build();
    });
    // Rich-text values write literal text, including leading '=' and apostrophes.
    // Do not substitute setValues/appendRow, which can interpret '=' as a formula.
    sheet.getRange(row, 1, 1, 5).setRichTextValues([text]);
    SpreadsheetApp.flush();
    existing = rowBook_(sheet, row);
  }
  const formulas = sheet.getRange(row, 1, 1, 5).getFormulas()[0];
  if (!sameBook_(existing, pending.book) || formulas.some(function (formula) { return formula !== ''; })) {
    fail_('PENDING_CONFLICT', 'An earlier save could not be verified. No extra row was added; the owner should review that row.', false);
  }
  metadata.setValue('saved:' + pending.fingerprint);
  SpreadsheetApp.flush();
  properties.deleteProperty(BOOK_MAP.pendingProperty);
}

function addBook_(sheet, requestId, book) {
  recoverPending_(sheet);
  const fingerprint = fingerprint_(book);
  const previous = requestMetadata_(sheet, requestId);
  if (previous) {
    const state = previous.getValue().split(':');
    if (state.length !== 2 || state[1] !== fingerprint ||
        (state[0] !== 'saved' && state[0] !== 'duplicate')) {
      fail_('REQUEST_CONFLICT', 'This requestId was already used for different details. Do not reuse it.', false);
    }
    const saved = rowBook_(sheet, metadataRow_(previous));
    if (!sameReading_(saved, book)) {
      fail_('REQUEST_CONFLICT', 'The previously saved reading has since changed. Review it in the sheet.', false);
    }
    return savedResponse_(sheet, saved, state[0] === 'duplicate', true);
  }
  const last = sheet.getLastRow();
  const rows = last < 2 ? [] : sheet.getRange(2, 1, last - 1, 5).getDisplayValues();
  for (let index = 0; index < rows.length; index++) {
    const existing = bookFromCells_(rows[index]);
    if (sameReading_(existing, book)) {
      addRequestMetadata_(sheet, index + 2, requestId, 'duplicate:' + fingerprint);
      return savedResponse_(sheet, existing, true, false);
    }
  }
  PropertiesService.getScriptProperties().setProperty(BOOK_MAP.pendingProperty, JSON.stringify({
    version: 1, requestId: requestId, fingerprint: fingerprint, book: book, row: last + 1
  }));
  recoverPending_(sheet);
  const saved = requestMetadata_(sheet, requestId);
  if (!saved || saved.getValue() !== 'saved:' + fingerprint) throw new Error('Save not confirmed');
  return savedResponse_(sheet, rowBook_(sheet, metadataRow_(saved)), false, false);
}

function savedResponse_(sheet, book, duplicate, replayed) {
  const response = snapshot_(sheet);
  response.savedBook = book;
  response.duplicate = duplicate;
  response.replayed = replayed;
  return response;
}

function onOpen() {
  SpreadsheetApp.getUi().createMenu('Book Map')
    .addItem('Connect app / change connection code', 'setupBookMap').addToUi();
}

/** Run from the bound sheet's script editor, or its Book Map menu, as the owner or authorized setup editor. */
function setupBookMap() {
  assertSetupAdmin_();
  openBookSheet_();
  const html = '<!doctype html><html><head><base target="_top"><meta charset="utf-8">' +
    '<style>body{font:15px system-ui,sans-serif;padding:14px;color:#193f2e}textarea{box-sizing:border-box;width:100%;height:80px;margin:12px 0;font:15px monospace}button{padding:9px 12px}p{line-height:1.5}#message{min-height:2.5em}</style></head><body>' +
    '<h2>Connect Book Map</h2><p>Create a private connection code, then copy it into the app with your deployed web-app URL. Creating a new code disconnects devices using the previous code.</p>' +
    '<button id="create">Create connection code</button><textarea id="code" readonly aria-label="Private connection code"></textarea>' +
    '<p id="message" role="status">Keep the code private. It allows books to be added to your sheet.</p><script>' +
    'document.getElementById("create").onclick=function(){var b=this,m=document.getElementById("message"),c=document.getElementById("code");b.disabled=true;c.value="";' +
    'if(!window.crypto||!window.crypto.getRandomValues){m.textContent="Secure code generation is unavailable. Please reopen this sheet in a current browser.";b.disabled=false;return;}' +
    'var bytes=new Uint8Array(32);window.crypto.getRandomValues(bytes);var raw="";bytes.forEach(function(v){raw+=String.fromCharCode(v)});' +
    'var key=btoa(raw).split("+").join("-").split("/").join("_").replace(/=+$/,"");' +
    'google.script.run.withSuccessHandler(function(){c.value=key;c.focus();c.select();m.textContent="Code saved. Copy it now; only its hash is kept by the script.";b.disabled=false;})' +
    '.withFailureHandler(function(){m.textContent="The code was not confirmed. Check that you are using the authorized setup account and try again.";b.disabled=false;}).saveBookMapConnectionKey(key);};' +
    '</script></body></html>';
  SpreadsheetApp.getUi().showModalDialog(HtmlService.createHtmlOutput(html).setWidth(520).setHeight(370), 'Book Map connection');
}

/** Callable only by the authorized setup account's private sheet dialog; never routed from doPost. */
function saveBookMapConnectionKey(key) {
  assertSetupAdmin_();
  if (typeof key !== 'string' || !/^[A-Za-z0-9_-]{43}$/.test(key)) {
    fail_('INVALID_KEY', 'Generate a new code using the connection dialog.', false);
  }
  return withLock_(function () {
    PropertiesService.getScriptProperties().setProperty(BOOK_MAP.keyProperty, sha256_(key));
    return {ok: true};
  });
}

function assertSetupAdmin_() {
  const spreadsheet = SpreadsheetApp.getActiveSpreadsheet();
  if (!spreadsheet || spreadsheet.getId() !== BOOK_MAP.sheetId) {
    fail_('WRONG_SHEET', 'Run setup from the Book Map sheet’s bound script.', false);
  }
  const owner = spreadsheet.getOwner();
  const user = Session.getActiveUser().getEmail().toLowerCase();
  const isOwner = !!owner && owner.getEmail().toLowerCase() === user;
  const isSetupEditor = user === 'threeescooops@gmail.com' &&
    spreadsheet.getEditors().some(function (editor) {
      return editor.getEmail().toLowerCase() === user;
    });
  if (!user || (!isOwner && !isSetupEditor)) {
    fail_('OWNER_ONLY', 'Only the owner or the authorized Book Map setup editor can change its connection code.', false);
  }
}

function sha256_(text) {
  return Utilities.computeDigest(Utilities.DigestAlgorithm.SHA_256, text, Utilities.Charset.UTF_8)
    .map(function (byte) { return ('0' + ((byte + 256) % 256).toString(16)).slice(-2); }).join('');
}

function equalHash_(left, right) {
  let difference = left.length ^ right.length;
  for (let index = 0; index < 64; index++) difference |= left.charCodeAt(index) ^ right.charCodeAt(index);
  return difference === 0;
}

function isRecord_(value) { return value !== null && typeof value === 'object' && !Array.isArray(value); }

function fail_(code, message, retryable) {
  const error = new Error(message);
  error.bookMapCode = code;
  error.bookMapRetryable = retryable;
  throw error;
}

function failure_(code, message, retryable) {
  return {ok: false, error: {code: code, message: message, retryable: retryable}};
}

function publicError_(error) {
  if (error && error.bookMapCode) return failure_(error.bookMapCode, error.message, !!error.bookMapRetryable);
  // Never echo exceptions or request bodies: these could contain a secret.
  return failure_('SERVER_ERROR', 'The request could not be confirmed. Retry using the same requestId.', true);
}

function jsonOutput_(value, callback) {
  const json = JSON.stringify(value).replace(/</g, '\\u003c').replace(/\u2028/g, '\\u2028').replace(/\u2029/g, '\\u2029');
  return ContentService.createTextOutput(callback ? callback + '(' + json + ');' : json)
    .setMimeType(callback ? ContentService.MimeType.JAVASCRIPT : ContentService.MimeType.JSON);
}
