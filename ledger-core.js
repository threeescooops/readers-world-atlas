(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.AtlasLedger = api;
})(typeof globalThis === 'object' ? globalThis : this, function () {
  'use strict';
  const fields = ['Title', 'Author', 'Genre', 'Gender', 'Country'];
  function cleanRows(rows) {
    if (!Array.isArray(rows) || rows.length > 100000) throw new Error('Invalid reading ledger.');
    return rows.map(row => {
      if (!row || typeof row !== 'object' || Array.isArray(row)) throw new Error('Invalid book row.');
      return Object.fromEntries(fields.map(key => [key, String(row[key] ?? '').trim()]));
    }).filter(row => row.Title && row.Country);
  }
  function normalize(value, aliases = {}) {
    const key = String(value || '').normalize('NFD').replace(/[\u0300-\u036f]/g, '')
      .toLowerCase().replace(/&/g, ' and ').replace(/[^a-z0-9]+/g, ' ').trim();
    return Object.prototype.hasOwnProperty.call(aliases, key) && typeof aliases[key] === 'string'
      ? aliases[key] || key : key;
  }
  function count(rows, aliases) {
    const valid = cleanRows(rows);
    return {books: valid.length, countries: new Set(valid.map(row => normalize(row.Country, aliases)).filter(Boolean)).size};
  }
  function parseSheet(payload) {
    if (!payload || payload.status !== 'ok' || !payload.table || !Array.isArray(payload.table.rows)) {
      throw new Error('The spreadsheet returned an invalid response.');
    }
    return cleanRows(payload.table.rows.map(row => Object.fromEntries(fields.map((key, i) => [key, row.c?.[i]?.f ?? row.c?.[i]?.v ?? '']))));
  }
  function validateConfig(config, sheet) {
    if (!config || config.version !== 1 || config.sheet !== sheet) throw new Error('The sheet connection does not match this atlas.');
    const endpoint = String(config.endpoint || '');
    if (endpoint && !/^https:\/\/script\.google\.com\/macros\/s\/[A-Za-z0-9_-]+\/exec$/.test(endpoint)) {
      throw new Error('The sheet connection is not a Google Apps Script web app.');
    }
    return {version: 1, sheet, endpoint};
  }
  function createStore({sheet, storage, snapshot = []}) {
    const cacheKey = 'reader-atlas-ledger-v1:' + sheet;
    let value = {version: 1, sheet, fetchedAt: 0, rows: cleanRows(snapshot), live: false};
    let sequence = 0;
    try {
      const saved = JSON.parse(storage?.getItem(cacheKey) || 'null');
      if (saved && saved.version === 1 && saved.sheet === sheet && Number.isSafeInteger(saved.fetchedAt)
          && saved.fetchedAt > 0 && saved.fetchedAt <= Date.now() + 60000) {
        value = {...value, fetchedAt: saved.fetchedAt, rows: cleanRows(saved.rows)};
        sequence = saved.fetchedAt;
      }
    } catch (_) { /* A damaged or unavailable cache must not prevent a live refresh. */ }
    function state() { return {...value, rows: value.rows.map(row => ({...row}))}; }
    function begin() { sequence = Math.max(Date.now(), sequence + 1); return sequence; }
    function accept(rows, fetchedAt, live = true) {
      if (!Number.isSafeInteger(fetchedAt) || fetchedAt < value.fetchedAt || fetchedAt < sequence) return false;
      value = {version: 1, sheet, rows: cleanRows(rows), fetchedAt, live: Boolean(live)};
      sequence = fetchedAt;
      if (live) try { storage?.setItem(cacheKey, JSON.stringify(value)); } catch (_) {}
      return true;
    }
    return {state, begin, accept};
  }
  return {fields, cleanRows, normalize, count, parseSheet, validateConfig, createStore};
});
