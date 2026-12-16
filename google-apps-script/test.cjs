// Offline regression checks. No Google account, network, or live sheet writes.
const test = require('node:test');
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const source = fs.readFileSync(path.join(__dirname, 'Code.gs'), 'utf8');
const SHEET = '1vA4ALaNS7Zzmreb69lO7c04d4bb8k2chWaQFKOx5eUU';
const KEY = Buffer.alloc(32, 31).toString('base64url');
const HEADERS = ['Title', 'Author', 'Genre', 'Gender', 'Country'];
const BOOK = {Title: 'The New Reading', Author: 'A Writer', Genre: 'Fiction', Gender: '', Country: 'Japan'};
const id = (number = 1) => `00000000-0000-4000-8000-${String(number).padStart(12, '0')}`;
const copy = value => JSON.parse(JSON.stringify(value));
const sha = value => crypto.createHash('sha256').update(value).digest('hex');

function fixture(initial = [], options = {}) {
  const state = {
    grid: [HEADERS.slice(), ...initial.map(book => HEADERS.map(name => book[name] || ''))],
    metadata: [], properties: new Map(), formulas: new Map(), maxRows: 100,
    opens: 0, locks: 0, releases: 0, writes: 0, calls: [], locked: false,
    failAfter: null, owner: 'owner@example.test', active: 'owner@example.test', html: '',
    ...options
  };
  if (options.configured !== false) state.properties.set('BOOK_MAP_WRITE_KEY_HASH', sha(KEY));
  function done(operation) {
    state.calls.push(operation);
    if (state.failAfter === operation) {
      state.failAfter = null;
      throw new Error('Simulated interruption');
    }
  }
  function rowAt(row) { return state.grid[row - 1] || ['', '', '', '', '']; }
  function metadata(row, key, value, visibility) {
    return {
      row, key, value, visibility,
      getValue() { return this.value; },
      setValue(value) { this.value = value; done('markSaved'); return this; },
      getLocation() { return {getRow: () => ({getRow: () => this.row})}; }
    };
  }
  function range(row, column = 1, count = 1, width = 5) {
    if (typeof row === 'string') row = Number(row.split(':')[0]);
    return {
      getDisplayValues() {
        return Array.from({length: count}, (_, i) => rowAt(row + i).slice(column - 1, column - 1 + width));
      },
      getFormulas() {
        return Array.from({length: count}, (_, i) => state.formulas.get(row + i) || Array(width).fill(''));
      },
      setRichTextValues(values) {
        assert.equal(state.locked, true, 'A save must hold the script lock');
        assert.equal(column, 1);
        assert.equal(width, 5);
        assert.equal(count, 1);
        assert.equal(row >= 2, true, 'The header row must never be written');
        assert.equal(state.properties.has('BOOK_MAP_PENDING_WRITE'), true, 'Journal precedes values');
        assert.equal(state.metadata.some(item => item.row === row && item.value.startsWith('pending:')), true, 'Row marker precedes values');
        const text = Array.from(values[0], cell => {
          assert.equal(cell.richText, true, 'Use literal rich text, never formula-parsed setValues');
          return cell.text;
        });
        state.grid[row - 1] = text;
        state.writes++;
        done('writeText');
      },
      addDeveloperMetadata(key, value, visibility) {
        assert.equal(state.locked, true);
        state.metadata.push(metadata(row, key, value, visibility));
        done('addMarker');
        return this;
      }
    };
  }
  const sheet = {
    getSheetId() { return options.tabId ?? 0; },
    getLastRow() {
      for (let i = state.grid.length - 1; i >= 0; i--) {
        if (state.grid[i] && state.grid[i].some(cell => cell !== '')) return i + 1;
      }
      return 0;
    },
    getMaxRows() { return state.maxRows; },
    insertRowsAfter(at, count) { assert.equal(at, state.maxRows); state.maxRows += count; },
    getRange: range,
    createDeveloperMetadataFinder() {
      let key, visibility;
      return {
        withKey(value) { key = value; return this; },
        withVisibility(value) { visibility = value; return this; },
        find() { return state.metadata.filter(item => item.key === key && item.visibility === visibility); }
      };
    }
  };
  const spreadsheet = {
    getId() { return options.sheetId || SHEET; },
    getSheetById(value) { assert.equal(value, 0); return options.missingTab ? null : sheet; },
    getOwner() { return {getEmail: () => state.owner}; },
    getEditors() { return (options.editors || []).map(email => ({getEmail: () => email})); }
  };
  const context = vm.createContext({
    Date, Error, JSON, Object, Number, String, Array,
    ContentService: {
      MimeType: {JSON: 'application/json', JAVASCRIPT: 'application/javascript'},
      createTextOutput(text) { return {text, setMimeType(type) { this.type = type; return this; }}; }
    },
    PropertiesService: {getScriptProperties() { return {
      getProperty(key) { return state.properties.get(key) ?? null; },
      setProperty(key, value) { state.properties.set(key, value); done(key === 'BOOK_MAP_PENDING_WRITE' ? 'writeJournal' : 'writeHash'); },
      deleteProperty(key) { state.properties.delete(key); done('clearJournal'); }
    }; }},
    LockService: {getScriptLock() { return {
      tryLock() { state.locks++; if (options.busy) return false; state.locked = true; return true; },
      releaseLock() { assert.equal(state.locked, true); state.locked = false; state.releases++; }
    }; }},
    SpreadsheetApp: {
      DeveloperMetadataVisibility: {PROJECT: 'PROJECT'},
      openById(value) { assert.equal(value, SHEET); state.opens++; done('openSheet'); return spreadsheet; },
      getActiveSpreadsheet() { return options.noActive ? null : spreadsheet; },
      newRichTextValue() { return {setText(text) { return {build: () => ({richText: true, text})}; }}; },
      flush() { done('flush'); },
      getUi() { return {showModalDialog(html) { state.html = html.content; }}; }
    },
    Session: {getActiveUser() { return {getEmail: () => state.active}; }},
    HtmlService: {createHtmlOutput(content) { return {content, setWidth() { return this; }, setHeight() { return this; }}; }},
    Utilities: {
      DigestAlgorithm: {SHA_256: 'sha256'}, Charset: {UTF_8: 'utf8'},
      computeDigest(algorithm, text, encoding) { return [...crypto.createHash(algorithm).update(text, encoding).digest()]; }
    }
  });
  vm.runInContext(source, context, {filename: 'Code.gs'});
  function rawPost(request) {
    const contents = JSON.stringify(request);
    return context.doPost({postData: {contents, type: 'text/plain; charset=utf-8', length: Buffer.byteLength(contents)}});
  }
  return {
    state, context,
    post(request = {}) { return JSON.parse(rawPost({action: 'addBook', key: KEY, requestId: id(), book: copy(BOOK), ...request}).text); },
    rawPost,
    get(parameter = {}) { return context.doGet({parameter}); }
  };
}

test('unauthorized or unconfigured POST never opens a sheet or acquires a lock', () => {
  const f = fixture();
  assert.equal(f.post({key: 'wrong'}).error.code, 'UNAUTHORIZED');
  assert.equal(f.post({key: 'A'.repeat(43)}).error.code, 'UNAUTHORIZED');
  assert.equal(f.state.opens, 0);
  assert.equal(f.state.locks, 0);
  const empty = fixture([], {configured: false});
  assert.equal(empty.post().error.code, 'NOT_CONFIGURED');
  assert.equal(empty.state.opens, 0);
});

test('request size, type, action, UUID and five string fields are validated', () => {
  const f = fixture();
  for (const update of [
    {requestId: 'not-a-uuid'}, {action: 'clearSheet'},
    {book: {...BOOK, Title: ''}}, {book: {...BOOK, Author: null}},
    {book: {...BOOK, Country: ' '}}, {book: {...BOOK, Title: 'a'.repeat(301)}},
    {book: {...BOOK, Genre: 'one\ntwo'}}, {book: {...BOOK, Gender: '\u0000'}},
    {book: {...BOOK, Author: '\u202eHidden'}}, {book: {...BOOK, Extra: 'not a column'}}
  ]) assert.equal(f.post(update).ok, false);
  const badJSON = f.context.doPost({postData: {contents: '{', type: 'text/plain'}});
  assert.equal(JSON.parse(badJSON.text).error.code, 'INVALID_REQUEST');
  const oversized = f.context.doPost({postData: {contents: 'x'.repeat(16385), type: 'text/plain'}});
  assert.equal(JSON.parse(oversized.text).error.code, 'INVALID_REQUEST');
  assert.equal(f.state.opens, 0);
  assert.equal(f.state.writes, 0);
});

test('confirmed append preserves headers/schema and returns the full saved snapshot', () => {
  const existing = {...BOOK, Title: 'Earlier Reading', Country: 'UK'};
  const f = fixture([existing]);
  const result = f.post();
  assert.equal(result.ok, true);
  assert.equal(result.duplicate, false);
  assert.equal(result.replayed, false);
  assert.equal(result.requestId, id());
  assert.equal(result.sheet, SHEET);
  assert.equal(Number.isFinite(result.fetchedAt), true);
  assert.deepEqual(result.rows, [existing, BOOK]);
  assert.deepEqual(result.savedBook, BOOK);
  assert.deepEqual(f.state.grid[0], HEADERS);
  assert.equal(f.state.grid.every(row => row.length === 5), true);
  assert.equal(f.state.writes, 1);
  assert.equal(f.state.properties.has('BOOK_MAP_PENDING_WRITE'), false);
  assert.equal(f.state.metadata[0].visibility, 'PROJECT');
  assert.equal(f.state.releases, 1);
});

test('leading formula characters, quotes and Unicode are saved as literal text', () => {
  const malicious = {...BOOK, Title: '=IMPORTXML("https://example.test","//x")', Author: '+1-2', Genre: "'quoted", Gender: '@value', Country: 'Côte d’Ivoire'};
  const f = fixture();
  assert.deepEqual(f.post({book: malicious}).savedBook, malicious);
  assert.deepEqual(f.state.grid[1], HEADERS.map(name => malicious[name]));
  assert.equal(f.state.formulas.size, 0);
});

test('optional blanks, trimming and composed Unicode round-trip correctly', () => {
  const f = fixture();
  const result = f.post({book: {Title: '  Cafe\u0301 ', Author: ' A Writer ', Country: ' Japan '}});
  assert.deepEqual(result.savedBook, {Title: 'Café', Author: 'A Writer', Genre: '', Gender: '', Country: 'Japan'});
});

test('same request safely replays and rejects a changed payload', () => {
  const f = fixture();
  assert.equal(f.post().ok, true);
  const replay = f.post();
  assert.equal(replay.ok, true);
  assert.equal(replay.replayed, true);
  assert.equal(replay.duplicate, false);
  assert.equal(f.post({book: {...BOOK, Title: 'Different'}}).error.code, 'REQUEST_CONFLICT');
  assert.equal(f.state.writes, 1);
});

test('exact title/author/country duplicates return the existing reading without appending', () => {
  const existing = {...BOOK, Genre: 'Existing category'};
  const f = fixture([existing]);
  const result = f.post();
  assert.equal(result.duplicate, true);
  assert.deepEqual(result.savedBook, existing);
  assert.equal(f.state.writes, 0);
  assert.equal(f.post().replayed, true);
  assert.equal(f.post({requestId: id(2)}).duplicate, true);
  assert.equal(f.state.grid.length, 2);
  assert.equal(f.state.metadata.length, 2);
});

for (const point of ['writeJournal', 'addMarker', 'writeText', 'markSaved', 'clearJournal']) {
  test(`retry after interruption at ${point} creates exactly one reading`, () => {
    const f = fixture();
    f.state.failAfter = point;
    const first = f.post();
    assert.equal(first.ok, false);
    assert.equal(first.error.retryable, true);
    assert.equal(f.state.locked, false);
    const retry = f.post();
    assert.equal(retry.ok, true);
    assert.equal(retry.replayed, true);
    assert.equal(f.state.grid.length, 2);
    assert.equal(f.state.writes, 1);
    assert.equal(f.state.properties.has('BOOK_MAP_PENDING_WRITE'), false);
  });
}

test('a subsequent add finishes an interrupted earlier save without losing either reading', () => {
  const f = fixture();
  f.state.failAfter = 'writeText';
  assert.equal(f.post().ok, false);
  const next = {...BOOK, Title: 'Another Reading'};
  const result = f.post({requestId: id(2), book: next});
  assert.equal(result.ok, true);
  assert.deepEqual(result.rows, [BOOK, next]);
  assert.equal(f.state.writes, 2);
});

test('an uncertain row changed manually is never overwritten or duplicated', () => {
  const f = fixture();
  f.state.failAfter = 'addMarker';
  assert.equal(f.post().ok, false);
  f.state.grid[1] = ['Owner’s manual entry', 'Owner', '', '', 'UK'];
  const result = f.post();
  assert.equal(result.error.code, 'PENDING_CONFLICT');
  assert.equal(result.error.retryable, false);
  assert.equal(f.state.grid[1][0], 'Owner’s manual entry');
  assert.equal(f.state.writes, 0);
});

test('row markers preserve retry identity after a manual sort', () => {
  const earlier = {...BOOK, Title: 'Earlier'};
  const f = fixture([earlier]);
  assert.equal(f.post().ok, true);
  [f.state.grid[1], f.state.grid[2]] = [f.state.grid[2], f.state.grid[1]];
  f.state.metadata[0].row = 2;
  const replay = f.post();
  assert.equal(replay.replayed, true);
  assert.deepEqual(replay.savedBook, BOOK);
  assert.equal(f.state.writes, 1);
});

test('a manually added formula with a blank display is never overwritten during recovery', () => {
  const f = fixture();
  f.state.failAfter = 'addMarker';
  assert.equal(f.post().ok, false);
  f.state.formulas.set(2, ['=""', '', '', '', '']);
  assert.equal(f.post().error.code, 'PENDING_CONFLICT');
  assert.equal(f.state.formulas.get(2)[0], '=""');
  assert.equal(f.state.writes, 0);
});

test('lock contention causes a retryable response without sheet reads/writes', () => {
  const f = fixture([], {busy: true});
  assert.equal(f.post().error.code, 'BUSY');
  assert.equal(f.state.opens, 0);
  assert.equal(f.state.releases, 0);
});

test('header, spreadsheet and gid guards prevent writing to a different structure', () => {
  const headers = fixture();
  headers.state.grid[0][0] = 'Deleted title header';
  assert.equal(headers.post().error.code, 'HEADERS_CHANGED');
  const wrong = fixture([], {sheetId: 'another-sheet'});
  assert.equal(wrong.post().error.code, 'WRONG_SHEET');
  const missing = fixture([], {missingTab: true});
  assert.equal(missing.post().error.code, 'WRONG_TAB');
  for (const f of [headers, wrong, missing]) {
    assert.equal(f.state.writes, 0);
    assert.equal(f.state.locked, false);
  }
});

test('status authenticates and public GET only reads, including during a pending write', () => {
  const f = fixture([BOOK]);
  assert.equal(f.post({action: 'status', key: 'bad'}).error.code, 'UNAUTHORIZED');
  const before = f.state.properties.size;
  const status = f.post({action: 'status'});
  assert.deepEqual(status.rows, [BOOK]);
  const get = JSON.parse(f.get({action: 'addBook', key: KEY, book: JSON.stringify(BOOK)}).text);
  assert.deepEqual(get.rows, [BOOK]);
  assert.equal(f.state.writes, 0);
  assert.equal(f.state.properties.size, before);
  f.state.failAfter = 'writeJournal';
  f.post({requestId: id(2), book: {...BOOK, Title: 'Pending'}});
  assert.equal(f.state.properties.has('BOOK_MAP_PENDING_WRITE'), true);
  f.get();
  f.post({action: 'status'});
  assert.equal(f.state.properties.has('BOOK_MAP_PENDING_WRITE'), true);
  assert.equal(f.state.writes, 0);
});

test('JSONP accepts only the fixed callback prefix and escapes script-sensitive text', () => {
  const f = fixture([{...BOOK, Title: '</script>\u2028text'}]);
  for (const callback of ['alert(1)', '__bookMap_x;alert(1)', 'different_prefix', '__bookMap_', '__bookMap_x\n']) {
    const response = f.get({callback});
    assert.equal(response.type, 'application/json');
    assert.equal(JSON.parse(response.text).error.code, 'INVALID_CALLBACK');
  }
  assert.equal(f.state.opens, 0);
  const jsonp = f.get({callback: '__bookMap_123_a'});
  assert.equal(jsonp.type, 'application/javascript');
  assert.match(jsonp.text, /^__bookMap_123_a\(/);
  assert.equal(jsonp.text.includes('</script>'), false);
  assert.equal(jsonp.text.includes('\u2028'), false);
  new vm.Script(jsonp.text);
});

test('private setup uses browser cryptographic randomness and stores only a hash', () => {
  const f = fixture();
  f.context.setupBookMap();
  assert.match(f.state.html, /crypto\.getRandomValues/);
  const js = f.state.html.match(/<script>([\s\S]+)<\/script>/)[1];
  new vm.Script(js);
  const replacement = Buffer.alloc(32, 101).toString('base64url');
  f.context.saveBookMapConnectionKey(replacement);
  assert.equal(f.state.properties.get('BOOK_MAP_WRITE_KEY_HASH'), sha(replacement));
  assert.equal([...f.state.properties.values()].some(value => value.includes(replacement)), false);
  assert.equal(f.post().error.code, 'UNAUTHORIZED');
  assert.equal(f.post({key: replacement, action: 'status'}).ok, true);
  f.state.active = 'another-editor@example.test';
  assert.throws(() => f.context.saveBookMapConnectionKey(KEY), /Only the owner/);
  assert.equal(f.state.properties.get('BOOK_MAP_WRITE_KEY_HASH'), sha(replacement));
});


test('designated setup account must also be a current sheet editor', () => {
  const permitted = fixture([], {active: 'threeescooops@gmail.com', editors: ['threeescooops@gmail.com']});
  permitted.context.setupBookMap();
  permitted.context.saveBookMapConnectionKey(KEY);
  assert.equal(permitted.state.properties.get('BOOK_MAP_WRITE_KEY_HASH'), sha(KEY));
  for (const options of [
    {active: 'threeescooops@gmail.com', editors: []},
    {active: 'another-editor@example.test', editors: ['another-editor@example.test']},
    {active: '', editors: ['threeescooops@gmail.com']},
    {active: 'threeescooops@gmail.com', editors: ['threeescooops@gmail.com'], noActive: true},
    {active: 'threeescooops@gmail.com', editors: ['threeescooops@gmail.com'], sheetId: 'different'}
  ]) {
    const denied = fixture([], options);
    assert.throws(() => denied.context.saveBookMapConnectionKey(KEY));
    assert.equal(denied.state.writes, 0);
  }
});
