import {test} from 'node:test';
import assert from 'node:assert/strict';
import {openSkydive} from '../kernel/runtime/skydive/android.mjs';

// A phone with a split screen. Each call stays open until the test ends it.
async function phone({panes = [[0, 0, 960, 1030], [0, 1050, 960, 2080]], hold = () => false, answer = () => true} = {}) {
  const calls = [], open = [];
  let stamp = 0, batch = 0, serial = 0;
  const stream = await openSkydive('phone', async (_, {method, params}) => {
    if (method === 'skydive_open') return {app:'phone', stream_id:'s', foreground:true, cursor:true, live_voice:true, ink:true, checks:true};
    if (method === 'skydive_frame') return {frame_id:stamp, input_video_capture_ntp_ms:stamp, input_window:1,
      width:960, height:2080, mimeType:'video/avc', data:true, ...(panes && {panes})};
    calls.push({method, ...params});
    if (hold(method, params)) await new Promise(resolve => open.push({...params, end:resolve}));
    return answer(method, params);
  }, undefined, {sessionId:'t'}, error => { throw error; });
  const look = async () => { stamp += 33; await stream.next({video:true}); return stamp; };
  const results = [];
  const send = (...commands) => stream.receive({type:'computer.commands', batch_seq:batch++, updates:commands.map(command =>
    ({op:'ready', command_id:`c${++serial}`, input_video_capture_ntp_ms:stamp, command}))}, r => results.push(r.command_id + ' ' + r.status));
  const settle = async () => { for (let i = 0; i < 20; i++) await new Promise(resolve => setImmediate(resolve)); };
  await look();
  return {stream, calls, open, results, look, send, settle, presses:() => calls.filter(c => c.method === 'click').map(c => [c.x, c.y])};
}
const move = (x, y) => ({type:'computer.move', x:{absolute:x}, y:{absolute:y}});
const nudge = (x, y) => ({type:'computer.move', x:{relative:x}, y:{relative:y}});
const click = {type:'computer.click', button:'left'};
const text = value => ({type:'computer.text', text:value});
const press = key => ({type:'computer.press', key});
const above = 100, below = 1500;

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
