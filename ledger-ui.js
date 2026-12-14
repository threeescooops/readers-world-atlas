(() => {
  'use strict';
  const atlas = window.ReaderAtlas;
  if (!atlas) return;
  const sheet = atlas.getState().sheet;
  const keyName = 'reader-atlas-write-key-v1:' + sheet;
  const draftName = 'reader-atlas-book-draft-v1:' + sheet;
  let storage;
  try { storage = window.localStorage; } catch (_) {}
  let accessKey = '';
  let pendingRequest = null;
  let saving = false;
  try { accessKey = storage?.getItem(keyName) || ''; } catch (_) {}

  const dialog = document.createElement('dialog');
  dialog.className = 'book-dialog';
  dialog.id = 'bookDialog';
  dialog.setAttribute('aria-labelledby', 'bookDialogTitle');
  dialog.innerHTML = `
    <header><div><h2 id="bookDialogTitle">Add a book</h2><p>Another chapter in your reading world.</p></div><button class="dialog-close" type="button" aria-label="Close add book">×</button></header>
    <form id="bookForm">
      <fieldset id="bookFields">
        <div class="form-field"><label for="bookTitle">Title</label><input id="bookTitle" name="Title" required maxlength="300" autocomplete="off"></div>
        <div class="form-field"><label for="bookAuthor">Author</label><input id="bookAuthor" name="Author" required maxlength="240" autocomplete="off" list="knownAuthors"></div>
        <div class="form-field"><label for="bookCountry">Author’s country</label><input id="bookCountry" name="Country" required maxlength="120" autocomplete="off" list="knownCountries" placeholder="Choose or type a country"></div>
        <div class="form-row">
          <div class="form-field"><label for="bookGenre">Genre <span>(optional)</span></label><input id="bookGenre" name="Genre" maxlength="120" list="knownGenres" autocomplete="off"></div>
          <div class="form-field"><label for="bookGender">Author’s gender <span>(optional)</span></label><select id="bookGender" name="Gender"><option value="">Not recorded</option><option value="Female">Female</option><option value="Male">Male</option><option value="Non-binary">Non-binary</option><option value="Other">Other</option></select></div>
        </div>
        <datalist id="knownAuthors"></datalist><datalist id="knownCountries"></datalist><datalist id="knownGenres"></datalist>
      </fieldset>
      <p class="form-status" id="bookStatus" role="status" aria-live="polite"></p>
      <div class="form-actions"><button class="ledger-button" id="bookDone" type="button">Close</button><button class="ledger-button primary" id="bookSave" type="submit">Save book</button></div>
    </form>
    <details id="bookConnection"><summary>Sheet connection</summary>
      <p class="connection-note" id="connectionNote">Connect once with your private access code to add books from this device.</p>
      <div class="form-field" id="endpointField" hidden><label for="bookEndpoint">Sheet connection address</label><input id="bookEndpoint" type="url" autocomplete="off" spellcheck="false" placeholder="Google Apps Script web app address"></div>
      <div class="form-field"><label for="bookAccessCode">Private access code</label><input id="bookAccessCode" type="password" autocomplete="off" autocapitalize="none" spellcheck="false" maxlength="128"></div>
      <label class="remember-label"><input id="bookRemember" type="checkbox" checked>Remember on this device</label>
      <div class="form-actions"><button class="ledger-button" id="bookDisconnect" type="button">Forget code</button><button class="ledger-button primary" id="bookConnect" type="button">Connect</button></div>
    </details>`;
  document.body.appendChild(dialog);
  const $ = selector => dialog.querySelector(selector);
  const form = $('#bookForm');
  const status = $('#bookStatus');
  function message(text, state = '') {
    status.textContent = text;
    status.dataset.state = state;
  }
  function list(selector, values) {
    const target = $(selector);
    target.replaceChildren(...[...new Set(values.filter(Boolean))].sort((a, b) => a.localeCompare(b)).map(value => {
      const option = document.createElement('option');
      option.value = value;
      return option;
    }));
  }
  function suggestions() {
    const rows = atlas.getState().rows;
    list('#knownAuthors', rows.map(book => book.Author));
    list('#knownGenres', ['Fiction', 'Non-Fiction', 'Manga', 'Graphic Novel', 'Poetry', ...rows.map(book => book.Genre)]);
    const countries = [...document.querySelectorAll('.country')].map(country => country.dataset.name);
    list('#knownCountries', [...countries, ...rows.map(book => book.Country)]);
  }
  function readBook() {
    return Object.fromEntries(AtlasLedger.fields.map(field => [field, String(form.elements.namedItem(field).value || '').trim().normalize('NFC')]));
  }
  function putBook(book) {
    for (const field of AtlasLedger.fields) form.elements.namedItem(field).value = String(book?.[field] || '');
  }
  function rememberDraft(book, request) {
    try { storage?.setItem(draftName, JSON.stringify({book, request})); } catch (_) {}
  }
  function clearDraft() {
    pendingRequest = null;
    try { storage?.removeItem(draftName); } catch (_) {}
  }
  function restoreRequest(request) {
    if (!request || typeof request.requestId !== 'string' ||
        !/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(request.requestId) ||
        typeof request.signature !== 'string') return null;
    try {
      const original = JSON.parse(request.signature);
      if (!original || AtlasLedger.fields.some(field => typeof original[field] !== 'string')) return null;
      const book = Object.fromEntries(AtlasLedger.fields.map(field => [field, original[field].trim().normalize('NFC')]));
      return {requestId: request.requestId.toLowerCase(), signature: JSON.stringify(book), book, uncertain: request.uncertain !== false};
    } catch (_) { return null; }
  }
  function pendingControls() {
    $('#bookFields').disabled = saving || Boolean(pendingRequest?.uncertain);
    $('#bookSave').disabled = saving;
    $('#bookSave').textContent = saving ? 'Saving…' : pendingRequest?.uncertain ? 'Check saved book' : 'Save book';
  }
  function uuid() {
    if (crypto.randomUUID) return crypto.randomUUID();
    const bytes = crypto.getRandomValues(new Uint8Array(16));
    bytes[6] = (bytes[6] & 15) | 64;
    bytes[8] = (bytes[8] & 63) | 128;
    const h = [...bytes].map(value => value.toString(16).padStart(2, '0')).join('');
    return [h.slice(0, 8), h.slice(8, 12), h.slice(12, 16), h.slice(16, 20), h.slice(20)].join('-');
  }
  async function post(config, payload) {
    const controller = new AbortController();
    const timeout = setTimeout(() => controller.abort(), 25000);
    try {
      const response = await fetch(config.endpoint, {
        method: 'POST', mode: 'cors', credentials: 'omit', cache: 'no-store', redirect: 'follow',
        headers: {'Content-Type': 'text/plain;charset=UTF-8'},
        body: JSON.stringify(payload), signal: controller.signal
      });
      if (!response.ok || response.type === 'opaque') throw new Error('The sheet did not confirm the request.');
      const result = await response.json();
      if (!result?.ok) {
        const error = new Error(result?.error?.message || 'The book could not be saved.');
        error.code = result?.error?.code;
        error.retryable = result?.error?.retryable === true;
        error.confirmed = true;
        throw error;
      }
      if (result.sheet !== sheet || result.requestId !== payload.requestId || !Array.isArray(result.rows) ||
          !Number.isSafeInteger(result.fetchedAt) || result.fetchedAt <= 0) {
        throw new Error('The sheet returned an unexpected confirmation.');
      }
      result.rows = AtlasLedger.cleanRows(result.rows);
      return result;
    } finally { clearTimeout(timeout); }
  }
  async function connectionState() {
    const config = await atlas.getConfig();
    $('#endpointField').hidden = Boolean(config.endpoint);
    $('#bookEndpoint').value = config.endpoint;
    $('#bookAccessCode').value = accessKey;
    $('#bookDisconnect').hidden = !accessKey;
    $('#connectionNote').textContent = config.endpoint
      ? accessKey ? 'This device is connected to your reading ledger.' : 'Connect once with your private access code to add books from this device.'
      : 'Book entry needs its one-time Google Sheet connection. Your reading map will continue to update as usual.';
    $('#bookConnection').open = !accessKey || !config.endpoint;
    return config;
  }
  function close() {
    if (!saving) dialog.close();
  }
  $('.dialog-close').addEventListener('click', close);
  $('#bookDone').addEventListener('click', close);
  dialog.addEventListener('cancel', event => { if (saving) event.preventDefault(); });
  dialog.addEventListener('close', () => document.getElementById('addBook').focus());
  form.addEventListener('input', () => rememberDraft(readBook(), pendingRequest));
  document.getElementById('addBook').addEventListener('click', async () => {
    suggestions();
    message('');
    try {
      const draft = JSON.parse(storage?.getItem(draftName) || 'null');
      if (draft?.book) {
        pendingRequest = restoreRequest(draft.request);
        putBook(pendingRequest?.uncertain ? pendingRequest.book : draft.book);
      }
    } catch (_) {}
    dialog.showModal();
    await connectionState();
    pendingControls();
    if (pendingRequest?.uncertain) {
      message('Your previous save has not been confirmed. Its original details are kept; tap Check saved book to confirm it before adding another.', 'error');
      $('#bookSave').focus();
    } else $('#bookTitle').focus();
  });
  $('#bookAuthor').addEventListener('change', () => {
    const name = $('#bookAuthor').value.trim().toLocaleLowerCase();
    const books = atlas.getState().rows.filter(book => book.Author.toLocaleLowerCase() === name);
    const countries = [...new Set(books.map(book => book.Country))];
    if (!$('#bookCountry').value && countries.length === 1) $('#bookCountry').value = countries[0];
    const genders = [...new Set(books.map(book => book.Gender).filter(Boolean))];
    if (!$('#bookGender').value && genders.length === 1) $('#bookGender').value = genders[0];
    rememberDraft(readBook(), pendingRequest);
  });
  $('#bookConnect').addEventListener('click', async () => {
    if (saving) return;
    saving = true;
    $('#bookConnect').disabled = true;
    let config;
    try {
      const current = await atlas.getConfig();
      config = AtlasLedger.validateConfig({...current, endpoint: $('#bookEndpoint').value.trim() || current.endpoint}, sheet);
      if (!config.endpoint) throw new Error('The Google Sheet connection needs to be set up first.');
      const key = $('#bookAccessCode').value.trim();
      if (!/^[A-Za-z0-9_-]{43}$/.test(key)) throw new Error('Enter the private access code shown during setup.');
      message('Connecting to your reading ledger…');
      const startedAt = Date.now();
      const result = await post(config, {action: 'status', key, requestId: uuid()});
      atlas.setConfig(config);
      atlas.acceptRows(result.rows, startedAt, true);
      accessKey = key;
      try {
        if ($('#bookRemember').checked) storage?.setItem(keyName, key);
        else storage?.removeItem(keyName);
      } catch (_) {}
      await connectionState();
      message(pendingRequest?.uncertain ? 'Connected. Check the previous save before adding another book.'
        : 'Connected. You can now save books directly to your sheet.', 'success');
      (pendingRequest?.uncertain ? $('#bookSave') : $('#bookTitle')).focus();
    } catch (error) {
      message(error.message === 'Failed to fetch' ? 'Could not confirm the connection. Check the address and your internet connection.' : error.message, 'error');
    } finally {
      saving = false;
      $('#bookConnect').disabled = false;
      pendingControls();
    }
  });
  $('#bookDisconnect').addEventListener('click', () => {
    if (saving) return;
    accessKey = '';
    try { storage?.removeItem(keyName); } catch (_) {}
    connectionState();
    message('The private access code has been removed from this device.');
  });
  form.addEventListener('submit', async event => {
    event.preventDefault();
    if (saving || !form.reportValidity()) return;
    saving = true;
    pendingControls();
    let started = false;
    let priorUncertainty = false;
    try {
      const config = await atlas.getConfig();
      if (!config.endpoint || !accessKey) {
        await connectionState();
        message('Connect this device to your sheet before saving your first book.', 'error');
        $('#bookAccessCode').focus();
        return;
      }
      const book = readBook();
      if (!book.Title || !book.Author || !AtlasLedger.normalize(book.Country)) throw new Error('Enter a title, author and author’s country.');
      const limits = {Title: 300, Author: 240, Genre: 120, Gender: 80, Country: 120};
      for (const field of AtlasLedger.fields) {
        if (book[field].length > limits[field] || /[\u0000-\u001f\u007f-\u009f\u202a-\u202e\u2066-\u2069]/.test(book[field])) {
          throw new Error(`${field} must be plain text up to ${limits[field]} characters.`);
        }
      }
      const signature = JSON.stringify(book);
      if (pendingRequest?.uncertain && pendingRequest.signature !== signature) {
        putBook(pendingRequest.book);
        rememberDraft(pendingRequest.book, pendingRequest);
        throw new Error('The original unconfirmed book has been restored. Check that save before changing the details.');
      }
      if (!pendingRequest || pendingRequest.signature !== signature) pendingRequest = {requestId: uuid(), signature, book, uncertain: false};
      priorUncertainty = Boolean(pendingRequest.uncertain);
      pendingRequest.uncertain = true;
      rememberDraft(book, pendingRequest);
      started = true;
      message('Saving to your Google Sheet…');
      atlas.beginWrite();
      const result = await post(config, {action: 'addBook', key: accessKey, requestId: pendingRequest.requestId, book});
      atlas.finishWrite(result.rows);
      clearDraft();
      form.reset();
      suggestions();
      message(result.duplicate ? 'This book is already in your ledger. No extra row was added.'
        : `Added “${book.Title}”. Your reading totals are updated.`, 'success');
      $('#bookDone').textContent = 'Done';
    } catch (error) {
      if (started) atlas.cancelWrite();
      const noWrite = ['UNAUTHORIZED', 'NOT_CONFIGURED', 'INVALID_REQUEST', 'INVALID_REQUEST_ID',
        'INVALID_ACTION', 'INVALID_BOOK', 'HEADERS_CHANGED', 'WRONG_SHEET', 'WRONG_TAB', 'BUSY'];
      if (started && !priorUncertainty && error.confirmed && noWrite.includes(error.code)) {
        pendingRequest = null;
        rememberDraft(readBook(), null);
      }
      if (error.code === 'UNAUTHORIZED' || error.code === 'AUTH_REQUIRED') {
        $('#bookConnection').open = true;
        message('The private access code was not accepted. Reconnect below; your book details are kept.', 'error');
      } else {
        const retry = started && pendingRequest?.uncertain
          ? error.confirmed && !error.retryable
            ? ' Your original details are kept. Resolve the reported issue before checking this save again.'
            : ' Your original details are kept. Tap Check saved book to confirm the same save.'
          : '';
        const detail = error.name === 'AbortError' || error.message === 'Failed to fetch'
          ? 'The save was not confirmed. Check your connection.' : error.message;
        message(detail + retry, 'error');
      }
    } finally {
      saving = false;
      pendingControls();
    }
  });
  const refresh = document.getElementById('refreshLedger');
  refresh.addEventListener('click', async () => {
    refresh.disabled = true;
    refresh.textContent = 'Refreshing…';
    try { await atlas.refresh(); } finally { refresh.disabled = false; refresh.textContent = 'Refresh totals'; }
  });
})();
