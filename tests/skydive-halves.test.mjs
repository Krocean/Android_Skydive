import {test} from 'node:test';
import assert from 'node:assert/strict';
import {openSkydive} from '../kernel/runtime/skydive/android.mjs';

// A phone with a split screen. Each call stays open until the test ends it.
async function phone({panes = [[0, 0, 960, 1030], [0, 1050, 960, 2080]], hold = () => false, answer = () => true, takes = true} = {}) {
  const calls = [], open = [], told = [];
  let stamp = 0, batch = 0, serial = 0;
  const stream = await openSkydive('phone', async (_, {method, params}) => {
    if (method === 'skydive_open') return {app:'phone', stream_id:'s', foreground:true, cursor:true, live_voice:true, ink:true, checks:true};
    if (method === 'skydive_frame') return {frame_id:stamp, input_video_capture_ntp_ms:stamp, input_window:1,
      width:960, height:2080, mimeType:'video/avc', data:true, ...(panes && {panes})};
    calls.push({method, ...params});
    if (hold(method, params)) await new Promise(resolve => open.push({...params, end:resolve}));
    return answer(method, params);
  }, undefined, {sessionId:'t'}, error => { throw error; }, false, undefined, undefined, text => { told.push(text); return takes; });
  const look = async () => { stamp += 33; await stream.next({video:true}); return stamp; };
  const results = [];
  const at = (picture, ...commands) => stream.receive({type:'computer.commands', batch_seq:batch++, updates:commands.map(command =>
    ({op:'ready', command_id:`c${++serial}`, input_video_capture_ntp_ms:picture, command}))}, r => results.push(r.command_id + ' ' + r.status));
  const send = Object.assign((...commands) => at(stamp, ...commands), {at});
  const settle = async () => { for (let i = 0; i < 20; i++) await new Promise(resolve => setImmediate(resolve)); };
  await look();
  return {stream, calls, open, results, look, send, settle, told, stamp:() => stamp, split:next => { panes = next; }, presses:() => calls.filter(c => c.method === 'click').map(c => [c.x, c.y])};
}
const move = (x, y) => ({type:'computer.move', x:{absolute:x}, y:{absolute:y}});
const nudge = (x, y) => ({type:'computer.move', x:{relative:x}, y:{relative:y}});
const click = {type:'computer.click', button:'left'};
const text = value => ({type:'computer.text', text:value});
const press = key => ({type:'computer.press', key});
const above = 100, below = 1500;
const both = [[0, 0, 960, 1030], [0, 1050, 960, 2080]];

test('one half does not wait for the other', async () => {
  const {send, open, presses, results, settle} = await phone({hold:(method, p) => method === 'click' && p.y === above});
  const done = send(move(10, above), click, move(20, below), click, move(30, below), click, move(40, above), click);
  await settle();
  // The upper app has not answered yet. The lower one is already through.
  assert.deepEqual(presses(), [[10, above], [20, below], [30, below]]);
  // What is known is told in the order it was asked.
  assert.deepEqual(results, ['c1 succeeded']);
  open.shift().end();
  await settle();
  open.shift().end();
  await done;
  assert.deepEqual(presses()[3], [40, above]);
  assert.deepEqual(results, [1, 2, 3, 4, 5, 6, 7, 8].map(n => `c${n} succeeded`));
});

test('without a split screen every step waits for the one before', async () => {
  const {send, open, presses, settle} = await phone({panes:null, hold:method => method === 'click'});
  const done = send(move(10, above), click, move(20, below), click);
  await settle();
  assert.deepEqual(presses(), [[10, above]]);
  open.shift().end(); await settle(); open.shift().end();
  await done;
  assert.deepEqual(presses(), [[10, above], [20, below]]);
});

test('a refusal in one half stops only that half', async () => {
  const {send, presses, results} = await phone({answer:(method, p) => !(method === 'click' && p.x === 10)});
  await send(move(10, above), click, move(20, below), click, move(11, above), click, move(21, below), click);
  assert.deepEqual(presses(), [[10, above], [20, below], [21, below]]);
  assert.deepEqual(results, ['c1 succeeded', 'c2 skipped', 'c3 succeeded', 'c4 succeeded', 'c5 skipped', 'c6 skipped', 'c7 succeeded', 'c8 succeeded']);
  // The next message starts afresh.
  await send(move(12, above), click);
  assert.deepEqual(presses().at(-1), [12, above]);
});

test('text waits for both halves and goes where the last press was', async () => {
  const {send, open, calls, settle} = await phone({hold:(method, p) => method === 'click' && p.x === 10});
  const done = send(move(10, above), click, move(20, below), click, move(30, above), text('hello'), press('Return'));
  await settle();
  assert.deepEqual(calls.filter(c => c.method === 'type_text'), []);
  open.shift().end();
  await done;
  const keys = calls.filter(c => ['type_text', 'press_key'].includes(c.method));
  assert.deepEqual(keys.map(c => [c.method, c.px, c.py]), [['type_text', 20, below], ['press_key', 20, below]]);
  // The pointer has moved on. The keys have not.
  await send(press('Tab'));
  assert.deepEqual([calls.at(-1).px, calls.at(-1).py], [20, below]);
});

test('text is not typed after a refusal in either half', async () => {
  for (const x of [10, 20]) {
    const {send, calls, results} = await phone({answer:(method, p) => !(method === 'click' && p.x === x)});
    await send(move(10, above), click, move(20, below), click, text('hello'));
    assert.equal(calls.filter(c => c.method === 'type_text').length, 0);
    assert.equal(results.at(-1), 'c5 skipped');
  }
});

test('the pointer is followed in the order of the steps', async () => {
  const {send, open, presses, calls, settle} = await phone({hold:(method, p) => method === 'click' && p.x === 10});
  const done = send(move(10, above), click, move(20, below), click, nudge(5, 5), click);
  await settle();
  assert.deepEqual(presses(), [[10, above], [20, below], [25, below + 5]]);
  // A second message comes while the first is still at work.
  const more = send(nudge(5, 0), click, {type:'computer.scroll', dx:0, dy:-300});
  await settle();
  assert.deepEqual(presses().at(-1), [30, below + 5]);
  open.shift().end();
  await Promise.all([done, more]);
  assert.deepEqual([calls.at(-1).method, calls.at(-1).x, calls.at(-1).y], ['skydive_scroll', 30, below + 5]);
  await send(click);
  assert.deepEqual(presses().at(-1), [30, below + 5]);
});

test('a drag has the whole screen to itself', async () => {
  const {send, open, calls, settle} = await phone({hold:(method, p) => method === 'click' && p.x === 10});
  const done = send(move(10, above), click, move(20, below), {type:'computer.drag'}, move(20, above), {type:'computer.release'}, move(40, below), click);
  await settle();
  assert.equal(calls.filter(c => c.method === 'drag').length, 0);
  open.shift().end();
  await done;
  assert.deepEqual(calls.filter(c => ['drag', 'click'].includes(c.method)).map(c => c.phase ?? c.method), ['click', 'down', 'move', 'up', 'click']);
});

test('a stop ends both halves at once', async () => {
  const {send, open, presses, results, settle} = await phone({hold:method => method === 'click'});
  const done = send(move(10, above), click, move(20, below), click, move(30, above), click, move(40, below), click);
  await settle();
  assert.equal(presses().length, 2);
  const stopped = send({type:'computer.stop'});
  await settle();
  for (const call of open.splice(0)) call.end();
  await Promise.all([done, stopped]);
  assert.equal(presses().length, 2);
  assert.ok(['c6', 'c8'].every(id => results.some(r => r.startsWith(id) && !r.endsWith('succeeded'))));
});

test('a wait in one half does not hold up the other', async () => {
  const {send, presses, settle} = await phone();
  const done = send(move(10, above), {type:'computer.wait', ms:150}, click, move(20, below), click);
  await settle();
  assert.deepEqual(presses(), [[20, below]]);
  await done;
  assert.deepEqual(presses(), [[20, below], [10, above]]);
});

const label = value => ({type:'computer.label', text:value});

test('words go along with the half they are about', async () => {
  const {send, open, calls, settle} = await phone({hold:(method, p) => method === 'click' && p.x === 10});
  const said = () => calls.filter(c => c.method === 'skydive_label').map(c => [c.text, c.py]);
  const done = send(move(10, above), click, label('Maps is open'), move(20, below), click, label('Writing it down'));
  await settle();
  assert.deepEqual(said(), [['Writing it down', below]]);
  open.shift().end();
  await done;
  assert.deepEqual(said(), [['Writing it down', below], ['Maps is open', above]]);
});

test('a question comes after everything before it', async () => {
  const {send, open, calls, settle} = await phone({hold:(method, p) => method === 'click' && p.x === 10});
  const done = send(move(10, above), click, move(20, below), click, label('Which of the two?'));
  await settle();
  assert.equal(calls.filter(c => c.method === 'skydive_label').length, 0);
  open.shift().end();
  await done;
  assert.equal(calls.at(-1).question, true);
});

test('a wish for another cursor is carried out and not shown', async () => {
  const {send, calls, results} = await phone({panes:null, answer:(method, p) => p.text === 'hippo' ? 'failed' : true});
  await send(label('[cursor] heart #ff5a5a'), {type:'computer.ink', tool:'text1', text:'[Cursor] star', points:[[1, 2]]}, label('[cursor] hippo'), move(10, above), click);
  assert.deepEqual(calls.filter(c => c.method === 'skydive_restyle').map(c => c.text), ['heart #ff5a5a', 'star', 'hippo']);
  assert.ok(!calls.some(c => ['skydive_label', 'skydive_ink'].includes(c.method)));
  // An unknown wish does not stop the work.
  assert.deepEqual(results, ['c1 succeeded', 'c2 succeeded', 'c3 failed', 'c4 succeeded', 'c5 succeeded']);
});

const upper = [move(10, above), click], lower = [move(20, below), click];
const later = ms => new Promise(resolve => setTimeout(resolve, ms));

test('the model hears of its second pointer once, after the step that split the screen', async () => {
  const {send, open, look, split, told, settle} = await phone({panes:null, hold:method => method === 'press_key'});
  const done = send(press('Return'));
  await settle();
  split(both);
  await look();
  // The step is still under way. A word now could call it off.
  assert.deepEqual(told, []);
  open.shift().end();
  await done;
  assert.equal(told.length, 1);
  assert.match(told[0], /^\[phone\] .*upper half is y 0 to 1030, the lower half is y 1050 to 2080.*move to \(480, 515\), click, move to \(480, 1565\), click/);
  await look();
  await send(...upper, ...lower);
  // A dialog over both halves does not make them new.
  split(null); await look(); split(both); await look();
  await send(...lower);
  assert.equal(told.length, 1);
});

test('a split screen that nobody works on is no news', async () => {
  const {look, send, told} = await phone();
  await look();
  assert.deepEqual(told, []);
  await send(...upper);
  assert.equal(told.length, 1);
});

test('halves side by side are called left and right', async () => {
  const {send, told} = await phone({panes:[[0, 0, 470, 2080], [490, 0, 960, 2080]]});
  await send(...upper);
  assert.match(told[0], /left half is x 0 to 470, the right half is x 490 to 960/);
});

test('a model that goes through the halves in turn hears so once', async () => {
  const {send, told} = await phone();
  for (const steps of [upper, lower]) { await send(...steps); await later(520); }
  assert.equal(told.length, 1);
  for (const steps of [upper, lower, upper]) { await send(...steps); await later(520); }
  assert.equal(told.length, 2);
  assert.match(told[1], /^\[phone\] .*one half after the other/);
});

test('steps for both halves that come one by one are no turns', async () => {
  const {send, told} = await phone();
  for (let i = 0; i < 4; i++) { await send(...upper); await send(...lower); await later(520); }
  assert.equal(told.length, 1);
});

test('work in one half alone is no fault', async () => {
  const {send, told} = await phone();
  for (let i = 0; i < 4; i++) { await send(...upper); await later(520); }
  assert.equal(told.length, 1);
});

test('a service that is not ready for a word gets it later', async () => {
  const {send, told} = await phone({takes:false});
  await send(...upper);
  await send(...lower);
  assert.equal(told.length, 2);
});

test('a word from the phone is not taken for the answer to a question', async () => {
  const {send, look, split, told} = await phone({panes:null, answer:method => method !== 'skydive_confirm'});
  const quiet = async (...steps) => { await send(...steps); await look(); assert.deepEqual(told, []); };
  await quiet(...upper, {type:'computer.label', text:'Shall I send it?'});
  split(both);
  await look();
  // Neither time, nor more words, nor a no from the user is a go-ahead.
  await quiet({type:'computer.wait', duration_ms:5});
  await quiet({type:'computer.label', text:'Take your time.'});
  await quiet({type:'computer.confirm', text:'Pay 5 euros?'});
  await send(...upper);
  assert.equal(told.length, 1);
  assert.match(told[0], /answers no question.*waiting for the user, keep waiting/);
});

test('the phone does not break in while the model writes a command', async () => {
  const {stream, look, send, split, told} = await phone({panes:null});
  await send(...upper);
  split(both);
  await stream.receive({type:'computer.commands', batch_seq:50, updates:[{op:'begin', command_id:'w', command_type:'computer.text'}]}, () => {});
  await look();
  assert.deepEqual(told, []);
  await send(...upper);
});

test('nothing is said to the model when the user has taken the phone', async () => {
  const {send, stream, look, split, told, stamp} = await phone({panes:null});
  await send(...upper);
  const before = stamp();
  stream.redirect({forgetPictures:true});
  split(both);
  await look();
  assert.deepEqual(told, []);
  // This was on its way already.
  await send.at(before, ...upper);
  await look();
  assert.deepEqual(told, []);
  await send(...upper);
  assert.equal(told.length, 1);
});

test('a word from the phone does not follow a no from the user', async () => {
  const {send, look, split, told} = await phone({panes:null, answer:method => method !== 'skydive_confirm'});
  await send(...upper, {type:'computer.confirm', text:'Pay 5 euros?'});
  split(both);
  await look();
  assert.deepEqual(told, []);
  await send(...upper);
  assert.equal(told.length, 1);
});

test('a model that explains its steps still learns of its two halves', async () => {
  const {send, look, split, told} = await phone({panes:null});
  await send(...upper, {type:'computer.label', text:'Opening it.'});
  split(both);
  await look();
  // It could be waiting for the user.
  assert.deepEqual(told, []);
  await send(...upper, {type:'computer.label', text:'Now the next one.'});
  assert.equal(told.length, 1);
});
