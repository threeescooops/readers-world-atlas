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
QUEUE='https://book-map-entries.nick-russell220044.chatgpt.site/api/queue'
requests = {}
ambiguous_once = False
real_writes = 0

def serve(route):
    global ambiguous_once, real_writes
    req = route.request
    url = urlparse(req.url)
    headers = {'Access-Control-Allow-Origin': '*'}
    if req.url.startswith(QUEUE):
        headers.update({'Access-Control-Allow-Headers':'Authorization, Content-Type','Access-Control-Allow-Methods':'GET, POST, OPTIONS'})
        if req.method == 'OPTIONS':
            route.fulfill(status=204,headers=headers,body=''); return
        data=json.loads(req.post_data) if req.method=='POST' else {}
        if data.get('action')=='login':
            result=dict(ok=True,token='b'*64) if data.get('pin')=='542731' else dict(ok=False,error='That PIN was not accepted.')
            route.fulfill(status=200 if result['ok'] else 401,content_type='application/json',headers=headers,body=json.dumps(result)); return
        if req.headers.get('authorization')!='Bearer '+'b'*64:
            route.fulfill(status=401,content_type='application/json',headers=headers,body=json.dumps(dict(ok=False,error='Enter your PIN.'))); return
        if data.get('action')=='submit':
            request_id=data['id']; duplicate=request_id in requests
            if not duplicate:
                requests[request_id]=dict(id=request_id,book=data['book'],status='pending',confirmed=None,duplicate=False)
                real_writes+=1
            result=dict(ok=True,entry=requests[request_id],duplicate=duplicate)
            if ambiguous_once:
                ambiguous_once=False;route.abort('failed');return
        else:
            result=dict(ok=True,sheet=SHEET,entries=list(requests.values()),lastSync=int(time.time()*1000),lastError=None)
        route.fulfill(status=200,content_type='application/json',headers=headers,body=json.dumps(result));return
    if req.url.startswith(ENDPOINT):
        callback=parse_qs(url.query)['callback'][0]
        route.fulfill(status=200,content_type='application/javascript',body=callback+'('+json.dumps(dict(ok=True,sheet=SHEET,rows=rows))+');');return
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
        page.fill('#bookPin','000000')
        page.click('#bookUnlock')
        page.wait_for_function("document.querySelector('#bookStatus').dataset.state === 'error'")
        page.fill('#bookPin','542731')
        page.click('#bookUnlock')
        page.wait_for_function("document.querySelector('#bookStatus').textContent.startsWith('Book entry is unlocked.')")
        page.fill('#bookTitle','A new book')
        page.fill('#bookAuthor','New author')
        page.fill('#bookCountry','Japan')
        page.fill('#bookGenre','Fiction')
        print('Gender options:', page.locator('#bookGender').inner_html(), flush=True)
        page.select_option('#bookGender', label='Female')
        page.click('#bookSave')
        page.wait_for_function("document.querySelector('#bookStatus').textContent.startsWith('Saved.')")
        assert page.locator('#summary').inner_text() == '2 books across 2 countries'
        assert page.evaluate('window.nativeUpdates.at(-1).rows.length') == 2
        assert list(requests.values())[-1]['book'] == dict(Title='A new book',Author='New author',Country='Japan',Genre='Fiction',Gender='Female')
        page.fill('#bookTitle','Retry without a duplicate')
        page.fill('#bookAuthor','Another author')
        page.fill('#bookCountry','Jamaica')
        ambiguous_once = True
        page.click('#bookSave')
        page.wait_for_function("document.querySelector('#bookStatus').dataset.state === 'error'")
        assert page.locator('#bookTitle').input_value() == 'Retry without a duplicate'
        assert page.locator('#bookTitle').is_disabled()
        assert page.evaluate("document.querySelector('#bookFields').disabled")
        draft_key = 'book-map-draft-v2:' + SHEET
        pending = page.evaluate('key=>JSON.parse(localStorage.getItem(key))', draft_key)['pending']
        # Reopening after an ambiguous response retains both the UUID and payload.
        page.set_content(html,wait_until='load')
        page.wait_for_function("document.querySelector('#status').dataset.state === 'live'")
        page.click('#addBook')
        page.wait_for_function("document.querySelector('#bookSave').textContent === 'Check saved book'")
        assert page.locator('#bookTitle').input_value() == 'Retry without a duplicate'
        assert page.locator('#bookTitle').is_disabled()
        assert page.evaluate("document.querySelector('#bookFields').disabled")
        restored = page.evaluate('key=>JSON.parse(localStorage.getItem(key))', draft_key)['pending']
        assert restored['id'] == pending['id'] and restored['book'] == pending['book']
        page.click('#bookSave')
        page.wait_for_function("document.querySelector('#bookStatus').dataset.state === 'success'")
        assert len(rows) == 2 and len(requests) == 2 and real_writes == 2
        assert page.evaluate('window.nativeUpdates.at(-1).rows.length') == 2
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
        # Only a verified simulated Sheet sync changes map and widget totals.
        for entry in requests.values():
            rows.append(entry['book']); entry['status']='confirmed';entry['confirmed']=int(time.time()*1000)
        page.click('#refreshLedger')
        page.wait_for_function("document.querySelector('#summary').textContent === '4 books across 4 countries'")
        assert page.evaluate('window.nativeUpdates.at(-1).rows.length') == 4
        page.click('#addBook')
        page.click('#queueRefresh')
        page.wait_for_function("document.querySelector('#queueState').textContent === 'All saved submissions are confirmed.'")
        assert not errors, errors
        print('PASS: PIN rejection and remembered unlock; five fields; durable queued status without optimistic totals; same-ID retry after interrupted save; mobile scrolling; map and widget update only after Sheet confirmation.')
        browser.close()

if __name__ == '__main__':
    main()

