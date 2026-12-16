# Connect Book Map to its Google Sheet

This small Google Apps Script provides a fresh reading list for the website and Android widget, and saves books entered in the app to the existing sheet. The server is implemented and has offline regression tests. Deployment and an actual Google Sheet round-trip require the authorized setup account’s Google session.

## One-time connection

1. Open the existing [Book Map sheet](https://docs.google.com/spreadsheets/d/1vA4ALaNS7Zzmreb69lO7c04d4bb8k2chWaQFKOx5eUU/edit#gid=0) as its owner or the authorized editor `threeescooops@gmail.com`. Choose **Extensions → Apps Script**. Keep this script bound to that sheet.
2. Put the contents of `Code.gs` in the script editor. In **Project Settings**, enable **Show “appsscript.json” manifest file**, then replace that manifest with the included `appsscript.json`.
3. Run **`setupBookMap`** once from the editor. Google will ask you to authorize this script. Return to the sheet: its private **Book Map connection** dialog has a **Create connection code** button.
4. Click that button and copy the generated code privately. The browser generates 32 random bytes; the script retains only a SHA-256 hash. The code allows books to be added, so keep it out of the public repository, website configuration and APK. Running setup again can replace the code and disconnect devices using the old one.
5. Choose **Deploy → New deployment → Web app**. Set **Execute as: Me** and **Who has access: Anyone**. The reading feed is public, matching the already-public sheet; writes still require the private code. Copy the URL ending in **`/exec`**, not the editor's `/dev` URL.
6. Enter that deployment URL and the private code in the app's sheet connection settings. The app uses authenticated **`status`** to check the connection before saving anything.
7. Set the public `endpoint` in the site's `sheet-config.json` to the same `/exec` URL, retaining the existing `sheet` value. The URL is public; **never add the connection code to this JSON**. This connects the website and widgets to the same fresh feed. A site maintainer can do this final configuration change from the non-secret deployment URL.

When changing this server later, use **Deploy → Manage deployments → Edit → New version** to preserve its URL. Changes made only in the script editor do not update an existing deployment.

### Why Google asks for spreadsheet access

The server opens the one hard-coded Book Map sheet and checks its ID, tab ID (`0`) and five column headers before proceeding. It cannot accept another sheet ID from an app request. Google's web-app execution does not provide `getActiveSpreadsheet()`, even for a bound script, so the deployed code must use `openById` and the `spreadsheets` scope. The additional `script.container.ui` and `userinfo.email` scopes support the private setup dialog and its setup-account check. These scopes belong to the setup account’s Apps Script deployment, not to the Android app.

Official references: [bound-script limitations](https://developers.google.com/apps-script/guides/bound), [openById scope](https://developers.google.com/apps-script/reference/spreadsheet/spreadsheet-app#openById(String)), and [web-app deployment](https://developers.google.com/apps-script/guides/web).

## Data and request contract

The reading tab must retain these headers in **A1:E1**:

| A | B | C | D | E |
| --- | --- | --- | --- | --- |
| Title | Author | Genre | Gender | Country |

Title, Author and Country are required. Genre and Gender may be blank. All values are strings; length limits are 300, 240, 120, 80 and 120 characters respectively. Leading/trailing whitespace is removed; Unicode is preserved and normalized. Controls and bidirectional override characters are rejected. Country values remain compatible with the existing sheet's spelling variants and the app's country aliases.

### Read: GET

`GET /exec` returns a fresh snapshot:

```json
{
  "ok": true,
  "sheet": "1vA4ALaNS7Zzmreb69lO7c04d4bb8k2chWaQFKOx5eUU",
  "rows": [
    {"Title": "A title", "Author": "An author", "Genre": "Fiction", "Gender": "", "Country": "Japan"}
  ],
  "fetchedAt": 1797200000000
}
```

For a browser script-tag read, `?callback=__bookMap_<unique_suffix>` returns JSONP. The callback must match `^__bookMap_[A-Za-z0-9_]+$` and be no longer than 128 characters. Use a unique query value to avoid intermediary/browser caching. GET never adds a book, rotates a key or completes a pending write, regardless of query parameters.

### Connect or add: POST

Send **`Content-Type: text/plain; charset=utf-8`** with a JSON body. Use a fresh UUID for each intended operation, and retain the same UUID and book values when retrying an uncertain save. Do not include the private key in a URL.

```json
{
  "action": "addBook",
  "key": "<private 43-character connection code>",
  "requestId": "e0af20e2-a2a0-4c4d-b58d-2a849a8c3d3d",
  "book": {
    "Title": "A title",
    "Author": "An author",
    "Genre": "Fiction",
    "Gender": "",
    "Country": "Japan"
  }
}
```

For connection checking, use `action: "status"`, with the key and UUID, and omit `book`. Status authenticates and returns the current snapshot without changing the sheet. A successful add returns the same snapshot plus `requestId`, `savedBook`, `duplicate` and `replayed`.

- `duplicate: true` means that exact Title, Author and Country already existed after trimming and Unicode normalization. The existing row is returned; optional Genre/Gender differences do not create another row.
- `replayed: true` means the same request ID was already completed. The row is not appended again.
- An error has `ok: false` and `error: {code, message, retryable}`. Apps Script ContentService returns these application errors in a JSON body, so callers must check `ok` rather than rely on HTTP status alone.
- After a network timeout or retryable error, retry the **same request ID and details**. Do not immediately create a new operation. A `PENDING_CONFLICT` or `REQUEST_CONFLICT` needs a sheet review and must not be retried with changed details automatically.

The POST response is generated only after flushing and reading back the saved row. It contains the full current reading list so the app can update the map and widget together immediately. Do not substitute a `no-cors`/opaque browser response and assume a write succeeded.

## Write safety and recovery

Writes hold a script lock. An authenticated request creates a small write-ahead journal in Script Properties, then adds a project-visible developer-metadata marker to its destination row, writes the five fields as literal rich text, flushes, and verifies the readback and absence of formulas. A title beginning with `=` is therefore text. [Rich-text writes are supported by the Sheets service](https://developers.google.com/apps-script/reference/spreadsheet/range#setRichTextValues(RichTextValue)).

The journal contains the pending book and request ID, **never the connection code**. On a retry or a later authenticated add, the server finishes the same marked row. It does not create an extra reading if the prior response was lost. Completed request markers are stored as row developer metadata, which follows the row when it moves; the visible five-column layout is unchanged. No extra sheet, book row or visible column is used for request tracking. See [developer metadata](https://developers.google.com/apps-script/reference/spreadsheet/developer-metadata).

Manual changes made during an interrupted save can create a conflict. In that case the server preserves both the sheet and the pending journal, reports `PENDING_CONFLICT`, and stops appending. The owner can inspect the `BOOK_MAP_PENDING_WRITE` Script Property and the indicated sheet row before deciding what to keep. Do not delete the journal merely to retry: first determine whether the book was already written. Ordinary failures before a write or lost responses are handled by retrying; manual intervention is only for an actual conflicting edit or damaged marker.

Keys are never returned by an API endpoint or written to logs. The sheet owner or `threeescooops@gmail.com` while it remains a named editor can create/rotate the code in the bound-sheet dialog. Other accounts are rejected, including other editors. Other sheet editors inherently have access to a bound script and can modify it; give edit access only to people trusted with the sheet.

## Verification

Run the focused offline suite from the repository root:

```sh
node google-apps-script/test.cjs
```

It exercises authentication before sheet access, input limits, header/ID guards, a literal formula-looking title, duplicate detection, request reuse, script locking, interrupted writes at each durable boundary, retries after a row move, read-only GET/status, JSONP validation, and private key setup. The mock suite cannot verify Google's authorization prompts, deployment settings, network/CORS behavior, or actual cell storage. Those need one owner-authorized deployment check. The implementation has not inserted test books into the live sheet.
