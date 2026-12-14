const test = require('node:test');
const assert = require('node:assert/strict');
const ledger = require('../ledger-core.js');
const aliases = {usa:'united states of america','united states':'united states of america',uk:'united kingdom','ivory coast':'cote d ivoire'};
const sheet = 'test-sheet';
function memory() {const data = new Map();return {getItem:key=>data.get(key),setItem:(key,value)=>data.set(key,value)};}
function book(Title,Country) {return {Title,Author:'An author',Genre:'Fiction',Gender:'',Country};}

test('valid reading rows and country aliases use the same counts', () => {
  const rows=[book('First','USA'),book('Second','United States'),book('Third',' Côte d’Ivoire '),book('Fourth','Ivory Coast'),book(' ','UK'),book('Missing country',''),book('UK book','UK')];
  assert.deepEqual(ledger.count(rows,aliases),{books:5,countries:3});
  assert.deepEqual(ledger.count([],aliases),{books:0,countries:0});
});
test('GViz reads all five fields without counting missing or empty rows', () => {
  const data={status:'ok',table:{rows:[{c:[{v:'Book'},{v:'Author'},{v:'Fiction'},{v:'Female'},{v:'UK',f:'United Kingdom'}]},{c:[]} ]}};
  assert.deepEqual(ledger.parseSheet(data),[{Title:'Book',Author:'Author',Genre:'Fiction',Gender:'Female',Country:'United Kingdom'}]);
  assert.throws(()=>ledger.parseSheet({status:'error'}));
  assert.throws(()=>ledger.parseSheet({status:'ok',table:{}}));
});
test('a slow earlier refresh cannot overwrite a later refresh or confirmed save', () => {
  const store=ledger.createStore({sheet,storage:memory()});
  const old=store.begin(),recent=store.begin();
  assert.equal(store.accept([book('New','UK')],recent),true);
  assert.equal(store.accept([book('Old','USA')],old),false);
  assert.equal(store.state().rows[0].Title,'New');
  const pending=store.begin();
  const saving=store.begin();
  const saved=store.begin();
  assert.equal(store.accept([book('New','UK'),book('Saved','USA')],saved),true);
  assert.equal(store.accept([],pending),false);
  assert.equal(store.accept([],saving),false);
  assert.equal(store.state().rows.length,2);
});
test('offline reopening retains the last successful list and marks it cached', () => {
  const storage=memory();
  const first=ledger.createStore({sheet,storage,snapshot:[book('Bundled','UK')]});
  const now=first.begin();first.accept([book('Live','USA'),book('New','UK')],now);
  const reopened=ledger.createStore({sheet,storage,snapshot:[book('Bundled','UK')]});
  assert.equal(reopened.state().rows.length,2);
  assert.equal(reopened.state().live,false);
  assert.equal(reopened.state().fetchedAt,now);
});
test('invalid cache and a failed persistence layer do not block live data', () => {
  const store=ledger.createStore({sheet,storage:{getItem(){return '{broken'},setItem(){throw Error('quota')}}});
  assert.equal(store.accept([book('Good','UK')],store.begin()),true);
  assert.equal(store.state().rows[0].Title,'Good');
  assert.throws(()=>store.accept('not rows',store.begin()));
});
test('connection points only to the same sheet and an official deployment', () => {
  assert.deepEqual(ledger.validateConfig({version:1,sheet,endpoint:''},sheet),{version:1,sheet,endpoint:''});
  assert.equal(ledger.validateConfig({version:1,sheet,endpoint:'https://script.google.com/macros/s/abc_123-X/exec'},sheet).endpoint.endsWith('/exec'),true);
  for(const endpoint of ['http://script.google.com/macros/s/abc/exec','https://evil.example/exec','https://script.google.com.evil.example/macros/s/abc/exec','https://script.google.com/macros/s/abc/exec?token=secret']) {
    assert.throws(()=>ledger.validateConfig({version:1,sheet,endpoint},sheet));
  }
  assert.throws(()=>ledger.validateConfig({version:1,sheet:'wrong',endpoint:''},sheet));
});
