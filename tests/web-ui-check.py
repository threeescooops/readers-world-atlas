"""Offline browser regression check: every request is intercepted; never writes a real sheet."""
import json
import os
import time
from pathlib import Path
from urllib.parse import urlparse, parse_qs
from playwright.sync_api import sync_playwright

ROOT = Path(__file__).resolve().parents[1]
SHEET = '1vA4ALaNS7Zzmreb69lO7c04d4bb8k2chWaQFKOx5eUU'
ORIGIN = 'https://threeescooops.github.io/readers-world-atlas/'
ENDPOINT = 'https://script.google.com/macros/s/ATLAS_TEST/exec'
rows = [dict(Title='First book', Author='First author', Genre='Fiction', Gender='Female', Country='United Kingdom'),
        dict(Title='Second book', Author='Second author', Genre='Manga', Gender='Male', Country='USA')]
requests = {}
ambiguous_once = False
real_writes = 0

def serve(route):
    global ambiguous_once, real_writes
    req = route.request
    url = urlparse(req.url)
    headers = {'Access-Control-Allow-Origin': '*'}
    if req.url.startswith(ENDPOINT):
        if req.method == 'POST':
            data = json.loads(req.post_data)
            if data['key'] != 'A' * 43:
                result = {'ok':False,'error':{'code':'UNAUTHORIZED','message':'Code not accepted.'}}
            elif data['action'] == 'status':
                result = dict(ok=True,sheet=SHEET,rows=rows,requestId=data['requestId'],fetchedAt=int(time.time()*1000))
            else:
                request_id = data['requestId']
                duplicate = request_id in requests
                if not duplicate:
                    rows.append(data['book'])
                    requests[request_id] = data['book']
                    real_writes += 1
                result = dict(ok=True,sheet=SHEET,rows=rows,requestId=request_id,duplicate=duplicate,savedBook=data['book'],fetchedAt=int(time.time()*1000))
                if ambiguous_once:
                    ambiguous_once = False
                    route.abort('failed')
                    return
            route.fulfill(status=200,content_type='application/json',headers=headers,body=json.dumps(result))
        else:
            callback = parse_qs(url.query)['callback'][0]
            route.fulfill(status=200,content_type='application/javascript',body=callback+'('+json.dumps(dict(ok=True,sheet=SHEET,rows=rows))+');')
        return
    if url.path.endswith('/sheet-config.json'):
        route.fulfill(status=200,content_type='application/json',headers=headers,body=json.dumps(dict(version=1,sheet=SHEET,endpoint=ENDPOINT)))
        return
    if req.url.startswith(ORIGIN):
        filename = url.path.split('/')[-1]
        path = ROOT / filename
        if path.is_file() and filename in ['ledger-core.js','ledger-ui.js','ledger-ui.css']:
            route.fulfill(path=path,content_type='text/css' if filename.endswith('css') else 'application/javascript',headers=headers)
            return
    route.abort('blockedbyclient')

def main():
    global ambiguous_once
    with sync_playwright() as playwright:
        executable = os.environ.get('ATLAS_CHROMIUM')
        browser = playwright.chromium.launch(**({'executable_path':executable} if executable else {}),headless=True)
        page = browser.new_page(viewport={'width':1280,'height':850})
        page.route('**/*',serve)
        errors=[]
        page.on('pageerror', lambda error: errors.append(str(error)))
        # set_content runs on about:blank, where real localStorage is unavailable.
        # Model its persistent semantics explicitly for the interrupted-save reload.
        page.evaluate("""() => { const saved = new Map(); Object.defineProperty(window, 'localStorage', {
            configurable:true, value:{getItem:key=>saved.get(key)||null, setItem:(key,value)=>saved.set(key,value),
            removeItem:key=>saved.delete(key)}}); }""")
        html = (ROOT/'atlas.html').read_text().replace('<head>','<head><base href="'+ORIGIN+'"><script>window.nativeUpdates=[];window.AtlasNative={publishLedger:s=>window.nativeUpdates.push(JSON.parse(s))};</script>',1)
        page.set_content(html,wait_until='load')
        page.wait_for_function("document.querySelector('#status').dataset.state === 'live'")
        assert page.locator('#summary').inner_text() == '2 books across 2 countries'
        page.click('#addBook')
        page.fill('#bookAccessCode','A'*43)
        page.click('#bookConnect')
        page.wait_for_function("document.querySelector('#bookStatus').textContent.startsWith('Connected.')")
        page.fill('#bookTitle','A new book')
        page.fill('#bookAuthor','New author')
        page.fill('#bookCountry','Japan')
        page.fill('#bookGenre','Fiction')
        print('Gender options:', page.locator('#bookGender').inner_html(), flush=True)
        page.select_option('#bookGender', label='Female')
        page.click('#bookSave')
        page.wait_for_function("document.querySelector('#bookStatus').textContent.startsWith('Added')")
        assert page.locator('#summary').inner_text() == '3 books across 3 countries'
        assert page.evaluate('window.nativeUpdates.at(-1).rows.length') == 3
        assert rows[-1] == dict(Title='A new book',Author='New author',Country='Japan',Genre='Fiction',Gender='Female')
        page.fill('#bookTitle','Retry without a duplicate')
        page.fill('#bookAuthor','Another author')
        page.fill('#bookCountry','Jamaica')
        ambiguous_once = True
        page.click('#bookSave')
        page.wait_for_function("document.querySelector('#bookStatus').dataset.state === 'error'")
        assert page.locator('#bookTitle').input_value() == 'Retry without a duplicate'
        assert page.locator('#bookTitle').is_disabled()
        assert page.evaluate("document.querySelector('#bookFields').disabled")
        draft_key = 'reader-atlas-book-draft-v1:' + SHEET
        pending = page.evaluate('key=>JSON.parse(localStorage.getItem(key))', draft_key)['request']
        # Reopening after an ambiguous response retains both the UUID and payload.
        page.set_content(html,wait_until='load')
        page.wait_for_function("document.querySelector('#status').dataset.state === 'live'")
        page.click('#addBook')
        page.wait_for_function("document.querySelector('#bookSave').textContent === 'Check saved book'")
        assert page.locator('#bookTitle').input_value() == 'Retry without a duplicate'
        assert page.locator('#bookTitle').is_disabled()
        assert page.evaluate("document.querySelector('#bookFields').disabled")
        restored = page.evaluate('key=>JSON.parse(localStorage.getItem(key))', draft_key)['request']
        assert restored['requestId'] == pending['requestId'] and restored['signature'] == pending['signature']
        page.click('#bookSave')
        page.wait_for_function("document.querySelector('#bookStatus').dataset.state === 'success'")
        assert len(rows) == 4 and real_writes == 2
        assert page.evaluate('window.nativeUpdates.at(-1).rows.length') == 4
        page.set_viewport_size({'width':390,'height':844})
        page.fill('#bookTitle','Mobile entry')
        page.locator('#bookSave').scroll_into_view_if_needed()
        assert page.evaluate('document.documentElement.scrollWidth <= innerWidth')
        assert page.locator('#bookSave').is_visible()
        output = Path(os.environ.get('ATLAS_QA_OUTPUT', '/tmp/atlas-web-qa'))
        output.mkdir(parents=True, exist_ok=True)
        page.screenshot(path=output/'add-book-mobile.png')
        page.click('#bookDone')
        assert not page.locator('#bookDialog').is_visible()
        assert not errors, errors
        print('PASS: live totals; owner connection; all five fields; confirmed append; immediate widget bridge; ambiguous retry survives reload with the same request ID and payload; mobile form fits and scrolls; close restores map.')
        browser.close()

if __name__ == '__main__':
    main()
