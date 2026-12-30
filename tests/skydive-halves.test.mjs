import {test} from 'node:test';
import assert from 'node:assert/strict';
import {openSkydive} from '../kernel/runtime/skydive/android.mjs';

// Time goes by until the model has heard of an answer, and writes something new.
let ahead = 0;
const clock = Date.now;
Date.now = () => clock() + ahead;
globalThis.phoneClock = () => Date.now();
const heard = (ms = 600) => { ahead += ms; };

// A phone with a split screen. Each call stays open until the test ends it.
async function phone({panes = [[0, 0, 960, 1030], [0, 1050, 960, 2080]], hold = () => false, answer = () => true, takes = true} = {}) {
  const calls = [], open = [], told = [], keeps = [];
  let stamp = 0, batch = 0, serial = 0, looks = 0;
  const stream = await openSkydive('phone', async (_, {method, params}) => {
    if (method === 'skydive_open') return {app:'phone', stream_id:'s', foreground:true, cursor:true, live_voice:true, ink:true, checks:true};
    if (method === 'skydive_frame') return {frame_id:stamp, input_video_capture_ntp_ms:stamp, input_window:1,
      width:960, height:2080, mimeType:'video/avc', data:true, ...(panes && {panes})};
    if (method === 'skydive_look') { looks++; return true; }
    if (method === 'skydive_keep') { keeps.push(params.pictures); return true; }
    calls.push({method, ...params});
    if (hold(method, params)) await new Promise(resolve => open.push({...params, end:resolve}));
    return answer(method, params);
  }, undefined, {sessionId:'t'}, error => { throw error; }, false, undefined, undefined, text => { told.push(text); return takes; });
  const look = async () => { stamp += 33; await stream.next({video:true}); return stamp; };
  const results = [];
  // A command, or a whole update with its own id.
  const at = (picture, ...commands) => stream.receive({type:'computer.commands', batch_seq:batch++, updates:commands.map(command =>
    command.op ? command : {op:'ready', command_id:`c${++serial}`, input_video_capture_ntp_ms:picture, command})}, r => results.push(r.command_id + ' ' + r.status));
  const send = Object.assign((...commands) => at(stamp, ...commands), {at});
  const settle = async () => { for (let i = 0; i < 20; i++) await new Promise(resolve => setImmediate(resolve)); };
  await look();
  return {stream, calls, open, results, keeps, look, send, settle, told, stamp:() => stamp, looks:() => looks, lose:() => { batch++; }, split:next => { panes = next; }, presses:() => calls.filter(c => c.method === 'click').map(c => [c.x, c.y]),
    typed:() => calls.filter(c => c.method === 'type_text')};
}
const move = (x, y) => ({type:'computer.move', x:{absolute:x}, y:{absolute:y}});
const nudge = (x, y) => ({type:'computer.move', x:{relative:x}, y:{relative:y}});
const click = {type:'computer.click', button:'left'};
const text = value => ({type:'computer.text', text:value});
const press = key => ({type:'computer.press', key});
const stop = {type:'computer.stop'};
const above = 100, below = 1500;
const label = value => ({type:'computer.label', text:value});
const refuse = x => (method, p) => !(method === 'click' && p.x === x);
const named = (x, y) => ({...click, x:{absolute:x}, y:{absolute:y}});
const both = [[0, 0, 960, 1030], [0, 1050, 960, 2080]];
// Each half answers when it is done. Only the steps of one half are answered in the order they were sent.
const sorted = results => results.toSorted((a, b) => a.match(/\d+/) - b.match(/\d+/));

test('one half does not wait for the other', async () => {
  const {send, open, presses, results, settle} = await phone({hold:(method, p) => method === 'click' && p.y === above});
  const done = send(move(10, above), click, move(20, below), click, move(30, below), click, move(40, above), click);
  await settle();
  // The upper app has not answered yet. The lower one is already through.
  assert.deepEqual(presses(), [[10, above], [20, below], [30, below]]);
  // What is known is told, in the order it was asked of that half.
  assert.deepEqual(results, [1, 3, 4, 5, 6].map(n => `c${n} succeeded`));
  open.shift().end();
  await settle();
  open.shift().end();
  await done;
  assert.deepEqual(presses()[3], [40, above]);
  assert.deepEqual(results.slice(5), [2, 7, 8].map(n => `c${n} succeeded`));
});

test('one half does not keep back the answers of the other', async () => {
  const {send, open, calls, results, settle} = await phone({hold:(method, p) => method === 'click' && p.y === above});
  const done = [send(move(10, above), click, move(11, above))];
  await settle();
  done.push(send(move(20, below), click), send(move(30, below), press('cmd+c'), move(31, below)));
  await settle();
  // The upper app may take its time. That is no news about the lower one, and whoever works there need not wait for it.
  assert.deepEqual(results, ['c1', 'c4', 'c5', 'c6'].map(id => id + ' succeeded'));
  open.shift().end();
  await Promise.all(done);
  // A copy needs both, and so its answer has a place in both.
  assert.deepEqual(results.slice(4), ['c2', 'c3', 'c7', 'c8'].map(id => id + ' succeeded'));
  assert.equal(calls.filter(c => c.method === 'press_key').length, 1);
});

test('a half that was refused goes on as soon as the model knows, whatever the other one is at', async () => {
  const {send, look, open, presses, results, settle} = await phone({hold:(method, p) => method === 'click' && p.y === above, answer:refuse(20)});
  const done = [send(move(10, above), click), send(move(20, below), click, text('hello'))];
  await settle();
  assert.deepEqual(results, ['c1 succeeded', 'c3 succeeded', 'c4 skipped', 'c5 skipped']);
  heard(); await look();
  done.push(send(move(30, below), click));
  await settle();
  assert.deepEqual([presses().at(-1), results.at(-1)], [[30, below], 'c7 succeeded']);
  open.shift().end();
  await Promise.all(done);
});

test('once the service has turned down an answer that came before an earlier one, they leave in the order of the steps', async () => {
  const {stream, send, open, results, settle} = await phone({hold:(method, p) => method === 'click' && p.y === above});
  // Nothing has overtaken anything yet. So that is not what it minds.
  assert.equal(stream.minds(), false);
  const done = [send(move(10, above), click, move(20, below), click)];
  await settle();
  assert.deepEqual(results, ['c1', 'c3', 'c4'].map(id => id + ' succeeded'));
  assert.deepEqual([stream.minds(), stream.minds()], [true, false]);
  done.push(send(move(21, below), click), send(move(11, above), click, move(22, below)));
  await settle();
  assert.equal(results.length, 3);
  open.shift().end(); await settle();
  assert.deepEqual(results.slice(3), ['c2', 'c5', 'c6', 'c7'].map(id => id + ' succeeded'));
  open.shift().end();
  await Promise.all(done);
  assert.deepEqual(results.slice(7), ['c8', 'c9'].map(id => id + ' succeeded'));
});

test('an error long after such an answer is about something else', async () => {
  const {stream, send, open, settle} = await phone({hold:(method, p) => method === 'click' && p.y === above});
  const done = send(move(10, above), click, move(20, below), click);
  await settle();
  heard(5_000);
  assert.equal(stream.minds(), false);
  open.shift().end();
  await done;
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
  assert.deepEqual(sorted(results), ['c1 succeeded', 'c2 skipped', 'c3 succeeded', 'c4 succeeded', 'c5 skipped', 'c6 skipped', 'c7 succeeded', 'c8 succeeded']);
  // Once the model has heard of it, it starts afresh.
  heard();
  await send(move(12, above), click);
  assert.deepEqual(presses().at(-1), [12, above]);
});

test('text goes where the last press was, whatever the other half is at', async () => {
  const {send, open, calls, settle} = await phone({hold:(method, p) => method === 'click' && p.x === 10});
  const done = send(move(10, above), click, move(20, below), click, move(30, above), text('hello'), press('Return'));
  await settle();
  const keys = calls.filter(c => ['type_text', 'press_key'].includes(c.method));
  assert.deepEqual(keys.map(c => [c.method, c.px, c.py]), [['type_text', 20, below], ['press_key', 20, below]]);
  open.shift().end();
  await done;
  // The pointer has moved on. The keys have not.
  await send(press('Tab'));
  assert.deepEqual([calls.at(-1).px, calls.at(-1).py], [20, below]);
});

test('text is not typed after a refusal in its half', async () => {
  for (const [x, typed] of [[10, 1], [20, 0]]) {
    const {send, calls, results} = await phone({answer:(method, p) => !(method === 'click' && p.x === x)});
    await send(move(10, above), click, move(20, below), click, text('hello'));
    assert.equal(calls.filter(c => c.method === 'type_text').length, typed);
    assert.equal(results.at(-1), typed ? 'c5 succeeded' : 'c5 skipped');
  }
});

test('a question that was left out keeps back what waits for its answer', async () => {
  const {send, calls, presses} = await phone({answer:refuse(10)});
  await send(move(10, above), click, move(20, below), {type:'computer.confirm', text:'Send it?'}, click);
  assert.equal(calls.filter(c => c.method === 'skydive_confirm').length, 0);
  assert.deepEqual(presses(), [[10, above]]);
});

test('nothing is sent when the text before it was left out', async () => {
  const {send, presses, typed} = await phone({answer:refuse(10)});
  await send(move(10, above), click, move(20, below), click, text('Hello'), move(900, below), click);
  assert.equal(presses().filter(([x]) => x === 900).length, typed().length);
  // A picture that nobody knows leaves the text out for certain.
  const {send:again, presses:pressed, typed:written} = await phone();
  await again(move(20, below), click, {op:'ready', command_id:'text', input_video_capture_ntp_ms:1, command:text('Hello')}, move(900, below), click);
  assert.deepEqual([pressed(), written()], [[[20, below]], []]);
});

test('a half stays closed until the model can know of the refusal', async () => {
  const {send, open, settle, presses, results} = await phone({hold:(method, p) => method === 'click' && p.x === 10, answer:refuse(20)});
  const done = send(move(10, above), click, move(20, below), click);
  await settle();
  // It has been told, but this was on its way already.
  assert.deepEqual(results, ['c1 succeeded', 'c3 succeeded', 'c4 skipped']);
  const more = send(move(900, below), click);
  await settle();
  open.shift().end();
  await Promise.all([done, more]);
  assert.deepEqual(presses(), [[10, above], [20, below]]);
  // Now it does know.
  heard();
  await send(move(900, below), click);
  assert.deepEqual(presses().at(-1), [900, below]);
});

test('a late no from before a stop keeps nothing back that came after it', async () => {
  const {send, open, settle, results, presses} = await phone({hold:(method, p) => method === 'click' && p.x === 10, answer:refuse(10)});
  const done = send(move(10, above), click);
  await settle();
  const end = send(stop), more = send(move(20, above), click);
  await settle();
  open.shift().end();
  await Promise.all([done, end, more]);
  assert.deepEqual(presses().at(-1), [20, above], results.join(', '));
});

// What reached the phone, with the half it was for.
const work = calls => calls.filter(c => c.method !== 'skydive_cursor').map(c => (c.phase ?? c.text ?? c.key ?? {click:'click', skydive_scroll:'scroll'}[c.method]) + ' ' + ((c.y ?? c.py) < 1030 ? 'above' : 'below'));

test('text does not wait for a pause in the other half', async () => {
  const {send, calls, results, settle} = await phone();
  const done = send(move(20, below), click, {type:'computer.wait', ms:200}, move(30, below), click, move(10, above), click, text('hello'), press('Return'));
  await settle();
  assert.deepEqual(work(calls), ['click below', 'click above', 'hello above', 'enter above']);
  await done;
  assert.equal(work(calls).at(-1), 'click below');
  assert.deepEqual(sorted(results), [1, 2, 3, 4, 5, 6, 7, 8, 9].map(n => `c${n} succeeded`));
});

// Steps after which something follows at once.
const close = calls => calls.filter(c => c.more).map(c => work([c])[0]);

test('one half goes on while the other one types', async () => {
  const {send, open, calls, settle} = await phone({hold:(method, p) => (p.y ?? p.py) === above && ['click', 'type_text', 'press_key'].includes(method)});
  const done = send(move(10, above), click, text('hello'), press('Return'), move(20, below), click, move(30, below), click, move(11, above), click);
  await settle();
  assert.deepEqual(work(calls), ['click above', 'click below', 'click below']);
  for (const next of ['hello above', 'enter above', 'click above']) {
    open.shift().end();
    await settle();
    assert.equal(work(calls).at(-1), next);
  }
  open.shift().end();
  await done;
  // Only the phone knows when a touch in the other half would take the keys away. It is told what belongs together.
  assert.deepEqual(close(calls), ['click above', 'hello above']);
});

test('going back or a page down in one half leaves the other one at work', async () => {
  for (const [key, name] of [['Escape', 'back'], ['Page_Down', 'page_down'], ['cmd+[', 'back']]) {
    const {send, open, calls, results, settle} = await phone({hold:method => method === 'press_key'});
    const done = send(move(10, above), click, press(key), move(20, below), click, move(30, below), click, move(11, above), click);
    await settle();
    const half = where => work(calls).filter(one => one.endsWith(where));
    assert.deepEqual([half('above'), half('below')], [['click above', name + ' above'], ['click below', 'click below']]);
    // It goes to the half that was pressed, and whatever else is to happen there waits for it.
    assert.deepEqual(calls.filter(c => c.method === 'press_key').map(c => [c.px, c.py]), [[10, above]]);
    open.shift().end();
    await done;
    assert.equal(work(calls).at(-1), 'click above');
    assert.equal(results.length, 9);
    // It goes into no field. So nobody has to keep the keyboard there after the press.
    assert.deepEqual(close(calls), []);
  }
});

test('going back in both halves needs no order', async () => {
  const {send, open, calls, settle} = await phone({hold:method => method === 'press_key'});
  const done = send(move(10, above), click, press('Escape'), move(20, below), click, press('Escape'));
  await settle();
  assert.deepEqual(calls.filter(c => c.method === 'press_key').map(c => [c.key, c.px, c.py]), [['back', 10, above], ['back', 20, below]]);
  for (const one of open) one.end();
  await done;
});

test('home still waits for both halves', async () => {
  const {send, open, calls, settle} = await phone({hold:(method, p) => method === 'click' && p.y === below});
  const done = send(move(20, below), click, move(10, above), click, press('cmd+h'), move(30, above), click);
  await settle();
  // So does the press before it: nobody may touch anything between the two.
  assert.deepEqual(work(calls), ['click below']);
  open.shift().end();
  await done;
  assert.deepEqual(calls.filter(c => c.method !== 'skydive_cursor').map(c => c.key ?? c.x), [20, 10, 'launcher', 30]);
});

test('the phone hears of the text that follows also when it comes in the next message', async () => {
  const {send, open, calls, settle} = await phone({hold:(method, p) => method === 'click' && p.x === 10});
  const done = [send(move(10, above), click, move(11, above), click)];
  await settle();
  done.push(send(text('hello')));
  await settle();
  open.shift().end();
  await Promise.all(done);
  assert.deepEqual(work(calls), ['click above', 'click above', 'hello above']);
  assert.deepEqual(calls.filter(c => c.more).map(c => c.x), [11]);
});

test('text does not wait for a finger that is still down in the other half', async () => {
  const {send, open, calls, settle} = await phone({hold:(method, p) => p.phase === 'move' || method === 'skydive_scroll'});
  const done = send(move(20, below), drag, move(20, below - 200), release, {type:'computer.scroll', dx:0, dy:300}, move(10, above), click, text('hello'));
  await settle();
  assert.deepEqual(work(calls).filter(w => w.endsWith('below')), ['down below', 'move below']);
  assert.deepEqual(work(calls).filter(w => w.endsWith('above')), ['click above', 'hello above']);
  for (let i = 0; i < 2; i++) { open.shift().end(); await settle(); }
  await done;
  assert.deepEqual(work(calls).filter(w => w.endsWith('below')), ['down below', 'move below', 'up below', 'scroll below']);
});

test('nothing has to come at once when something is scrolled between a press and its text', async () => {
  const {send, calls} = await phone();
  await send(move(10, above), click, {type:'computer.scroll', dx:0, dy:300}, text('hello'), move(20, below), click);
  assert.deepEqual(work(calls).filter(w => w.endsWith('above')), ['click above', 'scroll above', 'hello above']);
  assert.deepEqual(close(calls), []);
});

test('text for a field that was not pressed waits for both halves', async () => {
  let n = 0;
  const {send, settle, calls, open} = await phone({answer:method => !(method === 'click' && ++n === 1), hold:method => method === 'type_text'});
  await send(move(10, below), click);
  heard();
  const sent = send(text('hello'), click, move(110, above));
  await settle();
  // Nobody knows which half it is for.
  assert.equal(calls.at(-1).method, 'type_text');
  open.shift().end();
  await sent;
  assert.deepEqual(calls.slice(-2).map(c => c.method).sort(), ['click', 'skydive_cursor']);
});

test('text that is sent again goes to the half that was pressed last', async () => {
  let ready = false;
  const {send, typed} = await phone({answer:method => method !== 'type_text' || ready});
  await send(move(20, below), click);
  await send(move(10, above), click, text('hello'));
  ready = true;
  heard();
  await send(text('hello'));
  assert.deepEqual(typed().map(c => [c.px, c.py]), [[10, above], [10, above]]);
});

test('the phone gets the text for both halves at once', async () => {
  const {send, open, calls, results, settle} = await phone({hold:method => method === 'type_text'});
  const done = send(move(10, above), click, text('one'), move(20, below), click, text('two'), press('Return'));
  await settle();
  assert.deepEqual(work(calls).sort(), ['click above', 'click below', 'one above', 'two below']);
  for (const call of open.splice(0)) call.end();
  await done;
  assert.equal(work(calls).at(-1), 'enter below');
  assert.ok(results.every(r => r.endsWith('succeeded')));
});

test('steps that come one by one let one half type while the other pauses', async () => {
  const {send, open, calls, settle} = await phone({hold:method => method === 'type_text'});
  const done = [move(20, below), click, {type:'computer.wait', ms:200}, move(30, below), click, move(10, above), click, text('hello')].map(step => send(step));
  await settle();
  assert.deepEqual(work(calls), ['click below', 'click above', 'hello above']);
  // This belongs to the same field. The other half has paused for long enough, and goes on.
  done.push(send(press('Return')));
  await new Promise(resolve => setTimeout(resolve, 220));
  assert.deepEqual(work(calls).slice(3), ['click below']);
  open.shift().end();
  await Promise.all(done);
  assert.deepEqual(work(calls).slice(4), ['enter above']);
});

test('Back leaves the page in the half of the pointer, and the other half goes on', async () => {
  const {send, open, settle, calls} = await phone({hold:(method, p) => method === 'click' && p.y === below || p.key === 'back'});
  // A line is written below. Above a page is read, and nothing was pressed there.
  const done = [send(move(20, below), click, text('hello'), move(10, above), {type:'computer.scroll', dx:0, dy:-300}, press('cmd+['), move(11, above), click)];
  await settle();
  assert.deepEqual(work(calls), ['click below', 'scroll above', 'back above']);
  // Neither waits for the other.
  open.shift().end(); await settle();
  done.push(send(move(21, below), {type:'computer.scroll', dx:0, dy:-300}));
  await settle();
  assert.deepEqual(work(calls).slice(3), ['hello below', 'scroll below']);
  open.shift().end(); await settle();
  assert.equal(work(calls).at(-1), 'click above');
  // The keys stay where the last press was.
  await Promise.all(done);
  const last = send(move(20, below), text('again'), press('Escape'));
  await settle();
  assert.deepEqual(work(calls).slice(-2).sort(), ['again above', 'back below']);
  open.shift().end();
  await last;
});

test('Back goes to the half of the pointer after something was copied in the other', async () => {
  const {send, calls} = await phone();
  await send(move(20, below), click, press('cmd+c'), move(10, above), press('Escape'));
  await send(move(20, below), press('cmd+c'));
  await send(move(10, above), press('Escape'));
  assert.deepEqual(work(calls).filter(call => call.startsWith('back')), ['back above', 'back above']);
});

test('Back does not go to the other half when the pointer has not got to its own', async () => {
  const {send, open, settle, calls} = await phone({hold:(method, p) => method === 'click', answer:refuse(10)});
  const done = [send(move(10, above), click, move(20, below), click), send(move(30, above))];
  await settle();
  // The press above is refused, and with it the move after it. The model does not know that when it wants to go back there.
  open.find(call => call.x === 10).end(); await settle();
  done.push(send(press('Escape')));
  open.find(call => call.x === 20).end();
  await Promise.all(done);
  assert.deepEqual(work(calls), ['click above', 'click below']);
});

test('an address is typed in one half while the other goes on', async () => {
  const {send, open, settle, calls} = await phone({hold:(method, p) => method === 'click' && p.y === below});
  const done = send(move(20, below), click, move(10, above), click, press('cmd+l'), text('example.com'), press('Return'));
  await settle();
  assert.deepEqual(work(calls), ['click below', 'click above', 'address above', 'example.com above', 'enter above']);
  open.shift().end();
  await done;
});

test('Back after the search for an app comes before anything else is touched', async () => {
  for (const words of [[], [text('Maps')]]) {
    const {send, open, settle, calls} = await phone({hold:(method, p) => p.key === 'back'});
    await send(move(10, above), click);
    await send({type:'computer.hotkey', name:'spotlight'}, ...words);
    const done = send(press('Escape'), move(20, below), click);
    await settle();
    assert.equal(work(calls).at(-1).split(' ')[0], 'back');
    open.shift().end();
    await done;
    assert.equal(work(calls).at(-1), 'click below');
  }
});

test('text for the search is not held up or cut short by the other half', async () => {
  const {send, open, calls, settle} = await phone({hold:method => method === 'type_text'});
  const done = [move(10, above), click, {type:'computer.hotkey', name:'spotlight'}, text('Maps'), press('Return'), move(20, below), click].map(step => send(step));
  await settle();
  assert.deepEqual(work(calls).map(w => w.split(' ')[0]), ['click', 'spotlight', 'Maps']);
  open.shift().end();
  await Promise.all(done);
  assert.deepEqual(work(calls).map(w => w.split(' ')[0]), ['click', 'spotlight', 'Maps', 'enter', 'click']);
});

test('what is copied in one half can be pasted in the other', async () => {
  const {send, open, calls, settle} = await phone({hold:(method, p) => method === 'click' && p.x === 10});
  const done = send(move(10, above), click, press('cmd+a'), press('cmd+c'), move(20, below), click, press('cmd+v'));
  await settle();
  assert.deepEqual(work(calls), ['click above']);
  open.shift().end();
  await done;
  assert.deepEqual(work(calls), ['click above', 'ctrl+a above', 'ctrl+c above', 'click below', 'ctrl+v below']);
});

test('a search for an app begins when both halves are through', async () => {
  const {send, open, calls, settle} = await phone({hold:(method, p) => method === 'click' && p.x === 20});
  const done = send(move(20, below), click, move(10, above), click, {type:'computer.hotkey', name:'spotlight'}, text('Maps'), press('Return'));
  await settle();
  assert.deepEqual(work(calls), ['click below']);
  open.shift().end();
  await done;
  assert.deepEqual(work(calls).map(w => w.split(' ')[0]), ['click', 'click', 'spotlight', 'Maps', 'enter']);
});

test('text that is not taken stops only its half', async () => {
  const {send, calls, results} = await phone({answer:method => method === 'type_text' ? 'failed' : true});
  await send(move(10, above), click, text('hello'), press('Return'), move(20, below), click, click);
  assert.deepEqual(work(calls).sort(), ['click above', 'click below', 'click below', 'hello above']);
  assert.deepEqual(sorted(results), ['c1 succeeded', 'c2 succeeded', 'c3 failed', 'c4 skipped', 'c5 succeeded', 'c6 succeeded', 'c7 succeeded']);
});

test('what was selected in one half is still asked for when the other one has gone on', async () => {
  const {send, open, calls, settle} = await phone({hold:(method, p) => p.key === 'ctrl+a'});
  const done = send(move(10, above), click, press('cmd+a'), text('new'), move(20, below), label('Looking'), move(30, below));
  await settle();
  open.shift().end();
  await done;
  const sure = words => calls.find(c => c.text === words).require_selection;
  assert.equal(sure('new'), true);
  // It was for that field only.
  await send(move(20, below), click, text('more'));
  assert.equal(sure('more'), undefined);
  // The lower half presses between two steps of the upper one.
  const rest = [move(20, below), {type:'computer.wait', ms:30}, click, move(10, above), click, press('cmd+a')].map(step => send(step));
  await settle();
  open.shift().end();
  await Promise.all(rest);
  assert.deepEqual(work(calls).slice(-3), ['click above', 'ctrl+a above', 'click below']);
  await send(text('last'));
  assert.deepEqual([sure('last'), calls.at(-1).py], [true, above]);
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

test('a click does not go where the pointer never got', async () => {
  const {send, open, settle, presses, results} = await phone({hold:method => method === 'type_text', answer:(method, p) => !(method === 'skydive_cursor' && p.x === 10)});
  // The text is for the lower half, and is still being typed when the model hears that the pointer is not in the upper one.
  const done = send(move(20, below), click, move(10, above), text('hello'));
  await settle();
  assert.deepEqual(sorted(results), ['c1 succeeded', 'c2 succeeded', 'c3 skipped']);
  heard();
  const more = send(click);
  await settle();
  open.shift().end();
  await Promise.all([done, more]);
  assert.deepEqual(presses(), [[20, below], [20, below]]);
});

test('a distance into the other half is not taken from a place that was never reached', async () => {
  const {send, open, settle, calls, presses, results} = await phone({hold:(method, p) => method === 'skydive_cursor' && p.x === 25, answer:(method, p) => p.x !== 25});
  const done = send(move(20, below), nudge(5, 0), nudge(5, above - below), click);
  await settle();
  assert.equal(calls.length, 2);
  open.shift().end();
  await done;
  assert.deepEqual(results, ['c1 succeeded', 'c2 skipped', 'c3 skipped', 'c4 skipped']);
  heard();
  await send(nudge(6, above - below), click);
  assert.deepEqual(presses(), [[26, above]]);
});

test('what comes after a stop starts from where the pointer has got to', async () => {
  for (const there of [true, false]) {
    const {send, open, settle, presses} = await phone({hold:(method, p) => method === 'skydive_cursor' && p.x === 20, answer:(method, p) => there || p.x !== 20});
    await send(move(10, above), click);
    const done = send(move(20, below));
    await settle();
    const end = send(stop), more = send(click, move(30, above), nudge(5, 0), click);
    await settle();
    assert.equal(presses().length, 1);
    open.shift().end();
    await Promise.all([done, end, more]);
    assert.deepEqual(presses().slice(1), [there ? [20, below] : [10, above], [35, above]]);
  }
});

test('a scroll without a pointer does not bring one to the middle', async () => {
  const {send, calls, results} = await phone({panes:null});
  await send({type:'computer.scroll', dx:0, dy:300}, click);
  assert.deepEqual(calls.map(c => [c.method, c.x, c.y]), [['skydive_scroll', 480, 1040]]);
  assert.deepEqual(results, ['c1 succeeded', 'c2 failed']);
});

test('a scroll without a pointer does not pull at the bar between the halves', async () => {
  const {send, calls, results} = await phone();
  await send({type:'computer.scroll', dx:0, dy:300});
  assert.deepEqual([calls, results], [[], ['c1 failed']]);
});

test('the pointer stays where the last move brought it when a later step makes no sense', async () => {
  const {send, presses} = await phone();
  await send(move(10, above), click);
  await send(move(20, below), {type:'computer.nonsense'});
  heard();
  await send(click);
  assert.deepEqual(presses().at(-1), [20, below]);
});

test('a place from before the user took the phone is forgotten while a click is still under way', async () => {
  const {stream, send, open, look, settle, presses, typed} = await phone({hold:method => method === 'click'});
  const done = send(move(10, above), click);
  await settle();
  stream.redirect({forgetPictures:true});
  await look();
  const more = send(click, text('secret'));
  await settle();
  open.shift().end();
  await Promise.all([done, more]);
  assert.deepEqual([presses().length, typed().length], [1, 0]);
});

test('clicks that name their places are each made there', async () => {
  for (const panes of [both, null]) {
    const {send, presses} = await phone({panes});
    await send(named(10, above), named(200, above));
    assert.deepEqual(presses(), [[10, above], [200, above]]);
    await send(move(10, above), {...named(20, below), type:'computer.double_click'});
    assert.deepEqual(presses().at(-1), [20, below]);
  }
  for (const places of [[[10, below], [60, below]], [[10, below], [10, below]]]) {
    const {send, presses, typed} = await phone();
    await send(...places.map(([x, y]) => named(x, y)), text('hello'));
    assert.deepEqual(presses(), places);
    assert.deepEqual(typed().map(c => [c.px, c.py]), [places[1]]);
  }
});

test('a click without a picture is refused and the call goes on', async () => {
  for (const panes of [both, null]) {
    const {send, results} = await phone({panes});
    await send({op:'ready', command_id:'click', command:click});
    heard();
    await send(move(10, above), click);
    assert.deepEqual(results.map(r => r.endsWith('succeeded')), [false, true, true]);
  }
});

test('nothing is built on a click that was called off while it was being written', async () => {
  for (const panes of [both, null]) {
    const {send, open, settle, typed, stamp} = await phone({panes, hold:method => method === 'click', answer:refuse(10)});
    const done = send(move(10, above), click);
    await settle();
    const update = op => ({op, command_id:'late', input_video_capture_ntp_ms:stamp(), ...(op === 'begin' ? {command_type:click.type} : {command:click})});
    await send(update('begin'));
    open.shift().end();
    await done;
    const more = send(update('ready'), text('hello'));
    await settle();
    open.shift()?.end();
    await more;
    assert.equal(typed().length, 0);
  }
});

test('a command that comes twice is answered in its turn', async () => {
  const {send, open, settle, results, stamp} = await phone({hold:(method, p) => method === 'click' && p.x === 10});
  const one = (command_id, command) => ({op:'ready', command_id, input_video_capture_ntp_ms:stamp(), command});
  await send(one('a', move(20, below)));
  const done = send(one('b', move(10, above)), one('c', click), one('a', move(20, below)));
  await settle();
  open.shift().end();
  await done;
  assert.deepEqual(results, ['a succeeded', 'b succeeded', 'c succeeded', 'a succeeded']);
});

test('steps and a stop in one message leave the call alive', async () => {
  const {send, open, settle, presses, results} = await phone({hold:method => method === 'click'});
  const done = send(move(10, above), click, stop);
  await settle();
  const more = send(text('x'), move(20, below), click);
  await settle();
  open.shift().end();
  await Promise.all([done, more]);
  // The stop has called off what came before it was carried out.
  assert.deepEqual(results.map(r => r.split(' ')[1]), [...Array(3).fill('succeeded'), ...Array(3).fill('skipped')]);
  const last = send(move(20, below), click);
  await settle();
  open.shift().end();
  await last;
  assert.deepEqual(presses(), [[10, above], [20, below]]);
});

test('a call may have any number of steps', async () => {
  const {send, look, presses, results} = await phone();
  for (let n = 0; n < 65; n++) { await send(...Array.from({length:1024}, (_, i) => move(10 + i % 9, i % 2 ? above : below))); await look(); }
  await send(move(10, above), click, move(20, below), click);
  assert.deepEqual([presses(), results.every(r => r.endsWith('succeeded'))], [[[10, above], [20, below]], true]);
  // One that comes again is still known.
  await send({op:'ready', command_id:'c66562', input_video_capture_ntp_ms:99, command:click});
  assert.deepEqual([presses().length, results.at(-1)], [2, 'c66562 succeeded']);
});

test('a long plan for both halves is carried out to its end', async () => {
  const {send, open, settle, presses, results} = await phone({hold:(method, p) => method === 'click' && p.x === 10});
  const done = send(move(10, above), click);
  await settle();
  const more = send(...Array.from({length:200}, (_, i) => [move(20 + i, i % 2 ? below : above), click]).flat());
  await settle();
  assert.equal(presses().length, 101);
  open.shift().end();
  await Promise.all([done, more]);
  assert.equal(presses().length, 201);
  assert.ok(results.length === 402 && results.every(r => r.endsWith('succeeded')));
});

test('a plan that nobody can have thought through is called off, and the call goes on', async () => {
  const {send, open, settle, presses, results} = await phone({hold:(method, p) => method === 'click' && p.x === 10});
  const done = send(move(10, above), click, move(11, above), click);
  await settle();
  const more = send(...Array(1024).fill(move(20, below)));
  await settle();
  open.shift().end();
  await Promise.all([done, more]);
  assert.deepEqual(presses(), [[10, above]]);
  assert.deepEqual([results.length, results.filter(r => r.endsWith('skipped')).length], [1028, 1026]);
  heard();
  await send(move(30, below), click);
  assert.deepEqual(presses().at(-1), [30, below]);
});

const drag = {type:'computer.drag'}, release = {type:'computer.release'};
const fingers = calls => calls.filter(c => ['drag', 'click', 'skydive_scroll'].includes(c.method)).map(c => c.phase ?? c.method);

test('a drag from one half to the other has the whole screen to itself', async () => {
  const {send, open, calls, settle} = await phone({hold:(method, p) => method === 'click' && p.x === 10});
  const done = send(move(10, above), click, move(20, below), drag, move(20, above), release, move(40, below), click);
  await settle();
  assert.equal(calls.filter(c => c.method === 'drag').length, 0);
  open.shift().end();
  await done;
  assert.deepEqual(fingers(calls), ['click', 'down', 'move', 'up', 'click']);
  assert.ok(!calls.some(c => c.half));
});

test('a drag that stays in one half leaves the other one free', async () => {
  const {send, open, calls, results, settle} = await phone({hold:(method, p) => p.phase === 'move'});
  const done = send(move(20, below), drag, move(20, below - 200), release, move(10, above), click, {type:'computer.scroll', dx:0, dy:300});
  await settle();
  assert.deepEqual(fingers(calls), ['down', 'click', 'move', 'skydive_scroll']);
  assert.equal(calls.find(c => c.phase === 'down').half, true);
  open.shift().end();
  await done;
  assert.deepEqual(sorted(results), [1, 2, 3, 4, 5, 6, 7].map(n => `c${n} succeeded`));
});

test('two drags go on at the same time', async () => {
  const {send, open, calls, results, settle} = await phone({hold:(method, p) => p.phase === 'move'});
  const done = send(move(10, above), drag, move(10, above + 300), release, move(20, below), drag, move(20, below - 200), {type:'computer.wait', ms:20}, release);
  await settle();
  const moves = calls.filter(c => c.phase === 'move'), downs = calls.filter(c => c.phase === 'down');
  assert.deepEqual(moves.map(c => [c.x, c.y]), [[10, above + 300], [20, below - 200]]);
  assert.deepEqual(moves.map(c => c.gesture_id), downs.map(c => c.gesture_id));
  assert.notEqual(downs[0].gesture_id, downs[1].gesture_id);
  for (const call of open.splice(0)) call.end();
  await done;
  // Each finger is lifted by its own number.
  assert.deepEqual(calls.filter(c => c.phase === 'up').map(c => c.gesture_id), downs.map(c => c.gesture_id));
  assert.equal(calls.filter(c => c.phase === 'cancel').length, 0);
  assert.deepEqual(sorted(results), [1, 2, 3, 4, 5, 6, 7, 8, 9].map(n => `c${n} succeeded`));
});

test('a drag whose steps come one by one goes on beside the other half', async () => {
  const {send, open, calls, settle} = await phone({hold:(method, p) => p.phase === 'move' || method === 'click'});
  const done = [move(20, below), drag, nudge(0, -200), release, move(10, above), click].map(step => send(step));
  await settle();
  assert.deepEqual(fingers(calls), ['down', 'click', 'move']);
  assert.equal(calls.find(c => c.phase === 'move').y, below - 200);
  for (const call of open.splice(0)) call.end();
  await Promise.all(done);
  assert.equal(calls.at(-1).phase, 'up');
});

test('a drag that may still leave its half starts when the other one has done what came before', async () => {
  const {send, open, calls, settle} = await phone({hold:(method, p) => method === 'click' || p.y === below - 100});
  const first = send(move(10, above), click, move(20, below), drag, move(20, below - 100));
  await settle();
  assert.deepEqual(fingers(calls), ['click']);
  open.shift().end();
  await settle();
  assert.deepEqual(fingers(calls), ['click', 'down', 'move']);
  // It comes back into its half, and still nobody touches before it is lifted.
  const second = send(move(20, above), move(20, below), release, move(10, above), click);
  await settle();
  assert.equal(calls.filter(c => c.method === 'click').length, 1);
  open.shift().end();
  await settle();
  assert.deepEqual(fingers(calls), ['click', 'down', 'move', 'move', 'move', 'up', 'click']);
  open.shift().end();
  await Promise.all([first, second]);
});

test('a question in the middle of a drag leaves the finger where it is', async () => {
  for (const together of [true, false]) {
    const {send, calls, results} = await phone();
    const steps = [move(10, above), {type:'computer.wait', ms:20}, click, text('hello'), move(20, below), drag, label('Is this right?'), move(20, below - 100), release];
    if (together) await send(...steps);
    else await Promise.all(steps.map(step => send(step)));
    assert.deepEqual(calls.filter(c => c.method === 'drag').map(c => c.phase), ['down', 'move', 'up']);
    assert.deepEqual(sorted(results).map(r => r.split(' ')[1]), [...Array(6).fill('succeeded'), 'failed', 'succeeded', 'succeeded']);
  }
});

test('a step that changes nothing leaves a finger where it is', async () => {
  for (const step of [{type:'computer.annotations.clear'}, {type:'computer.inspect'}, label('This one?')]) {
    const {send, calls} = await phone();
    await send(move(10, above), drag, step, move(30, above), release);
    assert.deepEqual(fingers(calls), ['down', 'move', 'up'], step.type);
  }
});

test('a click that the model takes back leaves the finger in the other half alone', async () => {
  for (const [type, stays] of [['computer.click', true], ['computer.release', false], [undefined, false]]) {
    const {send, calls, stamp} = await phone();
    await send(move(20, below), drag, move(20, below - 200));
    await send({op:'begin', command_id:'back', command_type:type, input_video_capture_ntp_ms:stamp()});
    await send({op:'cancelled', command_id:'back'});
    await send(release);
    assert.deepEqual(fingers(calls), ['down', 'move', stays ? 'up' : 'cancel']);
  }
});

test('no second finger goes down while one has the whole screen', async () => {
  const {stream, send, calls, presses} = await phone();
  await send(move(10, above), drag);
  await send(move(20, below), drag, move(30, below), release);
  const [first, second] = calls.filter(c => c.phase === 'down').map(c => c.gesture_id);
  const place = test => calls.findIndex(test);
  assert.ok(second === undefined || place(c => c.gesture_id === first && ['up', 'cancel'].includes(c.phase)) < place(c => c.gesture_id === second));
  heard();
  await send(move(40, below), click);
  assert.deepEqual(presses().at(-1), [40, below]);
  await stream.stop();
});

test('a drag that lost its finger is not called done', async () => {
  const {stream, send, calls, results, stamp} = await phone();
  await send({op:'begin', command_id:'old', command_type:click.type, input_video_capture_ntp_ms:stamp()});
  stream.redirect();
  await send(move(10, above), drag);
  await send(move(20, above), {op:'ready', command_id:'old', input_video_capture_ntp_ms:stamp(), command:click}, move(30, above), release);
  assert.deepEqual(fingers(calls), ['down', 'move', 'cancel']);
  assert.deepEqual(results.slice(-3), ['old skipped', 'c4 skipped', 'c5 skipped']);
});

test('nonsense in the middle of a drag does not hold up both halves until the finger is lost', async t => {
  t.mock.timers.enable({apis:['setTimeout']});
  const nowhere = {op:'ready', command_id:'up', command:release};
  for (const [first, ...rest] of [[[10, below], move(20, above), drag, click, move(60, 300), release, press('Escape')], [[10, above], move(20, below), drag, nowhere]]) {
    const {send, settle, calls, typed} = await phone();
    let over = false;
    send(move(...first), {type:'computer.sleep', ms:100}, click, text('hello'), ...rest).then(() => { over = true; });
    await settle();
    for (let n = 0; n < 5; n++) { t.mock.timers.tick(100); await settle(); }
    assert.ok(over);
    assert.equal(calls.filter(c => c.phase === 'down').length, calls.filter(c => ['up', 'cancel'].includes(c.phase)).length);
    assert.equal(typed().length, 1);
  }
});

test('a refusal takes only the finger of its half away', async () => {
  const {send, open, calls, results, settle} = await phone({hold:(method, p) => p.phase === 'move' && p.y > 1030, answer:(method, p) => !(p.phase === 'move' && p.y < 1030)});
  const done = send(move(20, below), drag, move(20, below - 200), release, move(10, above), drag, move(10, above + 200), release, move(11, above), click);
  await settle();
  const [lower, upper] = calls.filter(c => c.phase === 'down').map(c => c.gesture_id);
  assert.deepEqual(calls.filter(c => c.phase === 'cancel').map(c => c.gesture_id), [upper]);
  open.shift().end();
  await done;
  assert.deepEqual(calls.filter(c => c.phase === 'up').map(c => c.gesture_id), [lower]);
  assert.deepEqual(sorted(results).map(r => r.split(' ')[1]), ['succeeded', 'succeeded', 'succeeded', 'succeeded', 'succeeded', 'succeeded', 'skipped', 'skipped', 'skipped', 'skipped']);
});

test('no finger stays down when the rest of its way is called off', async () => {
  const {send, open, calls, results, settle} = await phone({hold:method => method === 'click', answer:method => method !== 'click'});
  const first = send(move(10, above), click, move(20, below), drag);
  await settle();
  const second = send(move(20, above), release);
  await settle();
  open.shift().end();
  await Promise.all([first, second]);
  assert.deepEqual(fingers(calls), ['click', 'down', 'cancel']);
  assert.deepEqual(results.slice(-2), ['c5 skipped', 'c6 skipped']);
});

test('a finger that is held for too long goes, and the other half goes on', async t => {
  t.mock.timers.enable({apis:['setTimeout']});
  const {send, open, calls, results, settle} = await phone({hold:method => method === 'click'});
  const done = send(move(20, below), drag, {type:'computer.wait', ms:9_000}, {type:'computer.wait', ms:9_000}, release, move(10, above), click, move(11, above), click);
  await settle();
  t.mock.timers.tick(9_000);
  await settle();
  assert.equal(calls.filter(c => c.phase === 'cancel').length, 0);
  t.mock.timers.tick(1_000);
  await settle();
  assert.equal(calls.filter(c => c.phase === 'cancel').length, 1);
  open.shift().end();
  await settle();
  open.shift().end();
  await done;
  assert.equal(calls.filter(c => c.phase === 'up').length, 0);
  assert.deepEqual(sorted(results).map(r => r.split(' ')[1]), ['succeeded', 'succeeded', 'succeeded', 'skipped', 'skipped', 'succeeded', 'succeeded', 'succeeded', 'succeeded']);
});

test('a stop takes both fingers away', async () => {
  const {send, open, calls, settle} = await phone({hold:(method, p) => p.phase === 'move'});
  const done = send(move(10, above), drag, move(10, above + 300), release, move(20, below), drag, move(20, below - 200), release);
  await settle();
  const stopped = send({type:'computer.stop'});
  await settle();
  assert.deepEqual(calls.filter(c => c.phase === 'cancel').map(c => c.gesture_id), calls.filter(c => c.phase === 'down').map(c => c.gesture_id));
  for (const call of open.splice(0)) call.end();
  await Promise.all([done, stopped]);
  assert.equal(calls.filter(c => c.phase === 'up').length, 0);
});

test('text after a drag goes to the half where that began', async () => {
  const {send, open, calls, settle} = await phone({hold:(method, p) => method === 'click' && p.x === 10});
  const done = send(move(10, above), click, move(20, below), drag, move(200, below), release, text('hello'));
  await settle();
  assert.deepEqual(calls.slice(-2).map(c => c.phase ?? c.method), ['up', 'type_text']);
  assert.deepEqual([calls.at(-1).px, calls.at(-1).py], [20, below]);
  open.shift().end();
  await done;
});

test('text that came in the next message is not typed after a refusal', async () => {
  const {send, open, calls, results, settle} = await phone({hold:method => method === 'click', answer:method => method !== 'click'});
  const first = send(move(10, above), click);
  await settle();
  const second = send(text('hello'));
  await settle();
  open.shift().end();
  await Promise.all([first, second]);
  assert.deepEqual(calls.filter(c => c.method === 'type_text'), []);
  assert.deepEqual(results, ['c1 succeeded', 'c2 skipped', 'c3 skipped']);
});

test('two clicks on one spot stay together while the other half goes on', async () => {
  for (const after of [[], [text('hello')]]) {
    const {send, calls, results} = await phone();
    await send(move(20, below), {type:'computer.wait', ms:20}, click, move(10, above), click, click, ...after);
    assert.ok(results.every(r => r.endsWith('succeeded')));
    assert.equal(results.length, 6 + after.length);
    const [first, second] = calls.filter(c => c.method === 'click' && c.x === 10);
    assert.deepEqual([first.again, second.again], [undefined, true]);
  }
});

test('a move from where a drag began goes on from there in the next message too', async () => {
  const {send, calls} = await phone();
  await send(move(5, above), click);
  await send(move(20, below), drag);
  await send(nudge(0, -300), release, nudge(10, 0), click);
  assert.deepEqual(calls.filter(c => ['down', 'move'].includes(c.phase) || c.method === 'click').map(c => [c.x, c.y]), [[5, above], [20, below], [20, below - 300], [30, below - 300]]);
});

test('an inspect holds up nobody', async () => {
  const {send, open, settle, presses, results} = await phone({hold:(method, p) => method === 'click' && p.y === above});
  const done = send(move(10, above), click, move(20, below), {type:'computer.inspect'}, click);
  await settle();
  assert.deepEqual(presses(), [[10, above], [20, below]]);
  open.shift().end();
  await done;
  assert.deepEqual([...results].sort(), ['c1 succeeded', 'c2 succeeded', 'c3 succeeded', 'c4 failed', 'c5 succeeded']);
});

test('a message that is too long is not carried out, and every step in it is answered', async () => {
  const {send, presses, results} = await phone();
  await send(...Array.from({length:1025}, (_, i) => i % 2 ? click : move(10, i % 4 ? above : below)));
  assert.deepEqual([presses(), results.length, results.filter(r => r.endsWith('skipped')).length], [[], 1025, 1025]);
});

test('a clock that is set back does not keep the model from hanging up', async t => {
  // The phone's own clock goes on.
  const {phoneClock} = globalThis, set = Date.now, begun = performance.now();
  t.after(() => { globalThis.phoneClock = phoneClock; Date.now = set; });
  let later = 0;
  globalThis.phoneClock = () => performance.now() - begun + later;
  const {send, results} = await phone();
  await send(label('[ask] Which one?'));
  await send({type:'computer.hangup'});
  Date.now = () => set() - 600_000;
  later = 5_000;
  await send({type:'computer.hangup'});
  assert.deepEqual(results, ['c1 succeeded', 'c2 failed', 'c3 succeeded']);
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

test('a drawing goes along with the half it is in', async () => {
  const {send, open, calls, settle} = await phone({hold:(method, p) => method === 'click' && p.x === 10});
  const pen = (...points) => ({type:'computer.ink', tool:'pen', points}), drawn = () => calls.filter(c => c.method === 'skydive_ink').map(c => c.xy?.[1] ?? 'clear');
  // The pointer is in the upper half all the time.
  const done = send(move(10, above), click, pen('5,1500', '9,1510'), pen('5,200'), pen('5,1600'), click, pen('5,300', '5,1700'), {type:'computer.annotations.clear'}, pen('5,1800'));
  await settle();
  assert.deepEqual(drawn(), [1500, 1600]);
  open.shift().end();
  await settle();
  assert.deepEqual(drawn(), [1500, 1600, 200]);
  open.shift().end();
  await done;
  // One across both halves waits for both, and nothing is wiped away before its time.
  assert.deepEqual(drawn(), [1500, 1600, 200, 300, 'clear', 1800]);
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
  heard();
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
  heard();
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

const scroll = {type:'computer.scroll', dx:0, dy:300};
// Each scroll that reached the phone in a half, and whether it was said that another one follows there.
const scrolls = (calls, low) => calls.filter(c => c.method === 'skydive_scroll' && c.y > 1030 === low).map(c => c.more === true);

test('a scroll says that its half scrolls again right after it', async () => {
  const {send, calls} = await phone();
  await send(move(10, above), scroll, move(20, below), scroll, label('Further down.'), move(30, above), scroll, move(20, below), scroll, scroll);
  assert.deepEqual(scrolls(calls, false), [true, false]);
  assert.deepEqual(scrolls(calls, true), [true, true, false]);
});

test('a scroll says nothing of one that does not follow at once', async () => {
  const {send, calls} = await phone();
  await send(move(10, above), scroll, click, scroll, {type:'computer.sleep', ms:1}, scroll, press('ctrl+a'), scroll);
  // Nor of one in the other half.
  await send(scroll, move(20, below), scroll);
  assert.deepEqual(scrolls(calls, false), [false, false, false, false, false]);
  assert.deepEqual(scrolls(calls, true), [false]);
});

test('a scroll knows of one that comes in a later message', async () => {
  const {send, open, settle, calls} = await phone({hold:method => method === 'skydive_scroll'});
  const first = send(move(10, above), scroll, scroll);
  await settle();
  const second = send(move(30, above), scroll);
  await settle();
  for (let i = 0; i < 3; i++) { open.shift().end(); await settle(); }
  await Promise.all([first, second]);
  assert.deepEqual(scrolls(calls, false), [true, true, false]);
});

test('the phone learns while it scrolls that another one follows', async () => {
  const {send, open, settle, calls} = await phone({hold:method => method === 'skydive_scroll'});
  const news = () => calls.filter(c => c.method === 'skydive_more').map(c => c.half);
  const sent = [send(move(10, above), scroll)];
  await settle();
  // One in the other half is none of its business, and neither is a click.
  sent.push(send(move(20, below), scroll), send(move(20, below), click));
  await settle();
  assert.deepEqual(news(), []);
  sent.push(send(move(30, above), scroll), send(scroll));
  await settle();
  // It is said once.
  assert.deepEqual(news(), [0]);
  while (open.length) { open.shift().end(); await settle(); }
  await Promise.all(sent);
  assert.deepEqual(scrolls(calls, false), [false, true, false]);
  // One that is over has nothing to do with the next one.
  const last = send(scroll);
  await settle();
  open.shift().end();
  await last;
  assert.deepEqual(news(), [0]);
});

test('a scroll says nothing of the next one when the screen is whole', async () => {
  const {send, calls} = await phone({panes:null});
  await send(move(10, above), scroll, scroll);
  assert.deepEqual(scrolls(calls, false), [false, false]);
  assert(!calls.some(c => c.method === 'skydive_more'));
});

// What one half has refused, and what the model wrote before it could hear of that.
test('what is being written when a press is refused is not carried out, on a split screen as on a whole one', async () => {
  for (const panes of [both, null]) {
    const {send, open, settle, stamp, typed, calls} = await phone({panes, hold:(method, p) => method === 'click' && p.y === 300, answer:(method, p) => !(method === 'click' && p.y === 300)});
    await send(move(10, above), click, text('Ann'));
    const done = send(move(10, 300), click);
    await settle();
    const update = (op, more) => ({op, command_id:'late', input_video_capture_ntp_ms:stamp(), ...more});
    await send(update('begin', {command_type:'computer.text'}));
    open.shift().end();
    await done;
    // However long it takes to write.
    heard();
    await send(update('ready', {command:text('Smith')}), press('Return'));
    assert.deepEqual(typed().map(c => c.text), ['Ann']);
    assert.equal(calls.filter(c => c.method === 'press_key').length, 0);
  }
});

test('what comes right after the answer was sent before it was read', async () => {
  for (const panes of [both, null]) {
    const {send, presses, results, looks} = await phone({panes, answer:refuse(10)});
    await send(move(10, above), click);
    await send(move(12, above), click);
    assert.deepEqual(results, ['c1 succeeded', 'c2 skipped', 'c3 skipped', 'c4 skipped']);
    // There is a new picture for whoever tries again. One is enough.
    assert.equal(looks(), 1);
    heard();
    await send(move(13, above), click);
    assert.deepEqual(presses(), [[10, above], [13, above]]);
  }
});

test('a long plan does not go on after a refusal, as its picture gives it away', async () => {
  const {send, look, stamp, presses} = await phone({answer:refuse(10)});
  const first = stamp();
  await send(move(10, above), click);
  await look();
  heard();
  await send.at(first, move(11, above), click);
  await send.at(first, move(20, below), click);
  assert.deepEqual(presses(), [[10, above], [20, below]]);
  heard();
  await send(move(12, above), click);
  assert.deepEqual(presses().at(-1), [12, above]);
  // Unless no newer picture gets through at all.
  await send(move(10, above), click);
  const last = stamp();
  await look();
  heard(31_000);
  await send.at(last, move(13, above), click);
  assert.deepEqual(presses().at(-1), [13, above]);
});

test('a half stays closed for a model that writes on without looking up', async () => {
  const {send, presses, typed} = await phone({answer:refuse(10)});
  await send(move(10, above), click);
  for (let i = 0; i < 3; i++) {
    // It has heard of the refusal by then, but not of what has been left out since.
    heard(300);
    await send(move(11, above), click, text('a'));
  }
  // The other half has nothing to do with it.
  await send(move(20, below), click);
  assert.deepEqual([presses(), typed()], [[[10, above], [20, below]], []]);
  heard();
  await send(move(12, above), click, text('b'));
  assert.deepEqual([presses().at(-1), typed().map(c => c.text)], [[12, above], ['b']]);
});

test('a press does not go to the other half when the move before it was left out and nobody has said so yet', async () => {
  let n = 0;
  const {send, open, settle, presses, typed, results} = await phone({hold:method => method === 'click' && ++n < 3, answer:refuse(10)});
  const done = [move(10, above), click, move(20, below), click, move(30, above)].map(step => send(step));
  await settle();
  open.find(call => call.x === 10).end(); await settle();
  assert.deepEqual(results, ['c1 succeeded', 'c3 succeeded', 'c2 skipped', 'c5 skipped']);
  for (const step of [click, text('John')]) done.push(send(step));
  await settle();
  open.find(call => call.x === 20).end();
  await Promise.all(done);
  assert.deepEqual(presses(), [[10, above], [20, below]]);
  assert.deepEqual(typed(), []);
});

test('after a move that was left out, the pointer is where the one before it takes it, even when that is still to come', async () => {
  for (const knows of [false, true]) {
    const {send, open, settle, look, presses} = await phone({hold:(method, p) => method === 'click' && (p.x === 10 || p.x === 20), answer:refuse(20)});
    const done = [send(move(10, below), click, move(20, above), click, move(11, below), click, move(21, above))];
    await settle();
    // The press above is refused, and with it the move that follows. The lower app still takes its time.
    open.find(call => call.x === 20).end(); await settle();
    if (knows) { heard(); await look(); }
    done.push(send(click, move(30, below), click));
    await settle();
    assert.deepEqual(presses(), [[10, below], [20, above]]);
    open.find(call => call.x === 10).end();
    await Promise.all(done);
    // Whoever knows has meant the place below. Whoever does not has meant the one above, and nothing may build on that.
    assert.deepEqual(presses().slice(2), knows ? [[11, below], [11, below], [30, below]] : [[11, below]]);
  }
});

test('nothing goes on after a question that was left out, however late', async () => {
  const {send, open, settle, look, presses, calls} = await phone({hold:(method, p) => method === 'click' && p.x === 10, answer:refuse(10)});
  const done = send(move(10, above), click, move(20, below), {type:'computer.wait', ms:200}, {type:'computer.confirm', text:'Send it?'});
  await settle();
  open.shift().end(); await settle();
  await Promise.all([done, send(move(900, below), click)]);
  assert.equal(calls.filter(c => c.method === 'skydive_confirm').length, 0);
  assert.deepEqual(presses(), [[10, above]]);
  await look();
  heard();
  await send(move(900, below), click);
  assert.deepEqual(presses().at(-1), [900, below]);
});

test('text does not bring the pointer to a place that it never reached', async () => {
  const {send, presses} = await phone({answer:refuse(10)});
  await send(move(10, above), click, move(20, below), click, move(30, above), text('one'));
  heard();
  await send(click);
  assert.deepEqual(presses(), [[10, above], [20, below], [20, below]]);
});

test('a question that is taken back before its turn is not asked', async () => {
  for (const panes of [both, null]) for (const together of [true, false]) {
    const {send, open, settle, presses, calls, results} = await phone({panes, hold:method => method === 'click'});
    const question = [move(20, below), {type:'computer.confirm', text:'Send it?'}, click], back = {type:'computer.confirm.cancel'};
    const done = [send(move(10, above), click)];
    await settle();
    done.push(...together ? [send(...question, back)] : [send(...question), send(back)]);
    await settle();
    while (open.length) { open.shift().end(); await settle(); }
    await Promise.all(done);
    assert.equal(calls.filter(c => c.method === 'skydive_confirm').length, 0);
    assert.deepEqual(presses(), [[10, above]]);
    assert.equal(results.at(-1), 'c6 succeeded');
  }
});

test('a stop is answered in its turn, and not only when both halves have nothing left to do', async () => {
  // Something is under way in one half, or in both.
  for (const first of [click, press('cmd+c')]) {
    const {send, open, settle, results} = await phone({hold:method => ['click', 'press_key'].includes(method)});
    const done = [send(move(10, above), first)];
    await settle();
    done.push(send(stop), send(move(20, below), click));
    await settle();
    open.shift().end(); await settle();
    assert.ok(results.includes('c3 succeeded'), results.join(', ')); // The press below is still under way.
    open.shift().end();
    await Promise.all(done);
  }
});

test('words that name no picture belong to the half of the pointer', async () => {
  const {send, open, settle, presses} = await phone({hold:(method, p) => method === 'click' && p.x === 20});
  const done = send(move(20, below), click, move(10, above), {op:'ready', command_id:'words', command:label('Here')}, click);
  await settle();
  assert.deepEqual(presses(), [[20, below], [10, above]]);
  open.shift().end();
  await done;
});

test('a drag that still waits for its turn is called off when its move is taken back', async () => {
  for (const panes of [both, null]) {
    const {send, open, settle, stamp, calls} = await phone({panes, hold:method => method === 'click'});
    const done = [send(move(10, above), click), send(move(300, above), drag)];
    await settle();
    const update = (op, more) => ({op, command_id:'away', input_video_capture_ntp_ms:stamp(), ...more});
    await send(update('begin', {command_type:'computer.move'}));
    await send(update('cancelled'));
    done.push(send(release));
    await settle();
    open.shift().end();
    await Promise.all(done);
    assert.equal(calls.filter(c => c.method === 'drag').length, 0); // Down and up at one place would be a long press.
  }
});

test('commands that the service never finishes do not use up the call', async () => {
  const {send, stamp, stream, presses, results} = await phone();
  for (let i = 0; i < 300; i++) {
    await send({op:'begin', command_id:'b' + i, command_type:'computer.click', input_video_capture_ntp_ms:stamp()});
    stream.redirect();
  }
  await send(move(10, above), click);
  assert.deepEqual(presses(), [[10, above]]);
  // Late, and still not carried out.
  await send({op:'ready', command_id:'b0', input_video_capture_ntp_ms:stamp(), command:click});
  assert.deepEqual([presses().length, results.at(-1)], [1, 'b0 skipped']);
});

test('a new instruction starts afresh at once', async () => {
  const {send, stream, presses} = await phone({answer:refuse(10)});
  await send(move(10, above), click);
  stream.redirect();
  await send(move(12, above), click);
  assert.deepEqual(presses(), [[10, above], [12, above]]);
});

test('nothing builds on what a safety check has called off', async () => {
  for (const panes of [both, null]) {
    const {send, open, settle, stream, presses, typed} = await phone({panes, hold:(method, p) => method === 'click' && p.x === 10});
    await send(move(30, above), click);
    const done = [send(move(10, above), click), send(move(12, above), click)];
    await settle();
    await stream.receive({type:'computer.safety.started', check_id:'a'});
    await send(move(13, above), click);
    await stream.receive({type:'computer.safety.finished', check_id:'a', outcome:'allowed'});
    // The model does not know of the check.
    done.push(send(text('hello')));
    await settle();
    open.shift().end();
    await Promise.all(done);
    assert.deepEqual([presses(), typed()], [[[30, above], [10, above]], []]);
    heard();
    await send(move(14, above), click, text('hello'));
    assert.deepEqual([presses().at(-1), typed().length], [[14, above], 1]);
  }
});

test('what comes while a step is still under way does not build on it when it is refused after all', async () => {
  const check = stream => { for (const event of [{type:'computer.safety.started', check_id:'k'}, {type:'computer.safety.finished', check_id:'k', outcome:'allowed'}]) void stream.receive(event, () => {}); };
  for (const panes of [both, null]) for (const calledOff of ['check', 'lost']) {
    const {stream, send, look, lose, open, settle, typed, presses} = await phone({panes, hold:(method, p) => method === 'click' && p.x === 20, answer:refuse(20)});
    // A field has the keys. The next one is pressed, and the phone still looks whether it is there.
    await send(move(10, above), click);
    const done = [send(move(20, above), click)];
    await settle();
    if (calledOff === 'check') check(stream); else { lose(); done.push(send(label('Here'))); }
    heard(); await look();
    done.push(send(text('for the second field'), press('Return')));
    await settle();
    open.shift().end();
    await Promise.all(done);
    assert.deepEqual([presses(), typed()], [[[10, above], [20, above]], []], calledOff);
    // Now the model knows.
    heard(); await look();
    await send(move(30, above), click, text('hello'));
    assert.equal(typed().length, 1);
  }
});

test('a drag that a safety check has ended is not carried on as a move', async () => {
  const {stream, send, open, settle, calls, results} = await phone({hold:(method, p) => p.phase === 'down'});
  const done = [send(move(10, above), drag)];
  await settle();
  void stream.receive({type:'computer.safety.started', check_id:'k'}, () => {});
  void stream.receive({type:'computer.safety.finished', check_id:'k', outcome:'allowed'}, () => {});
  done.push(send(move(300, above), release));
  await settle();
  open.shift().end();
  await Promise.all(done);
  assert.deepEqual(results, ['c1 succeeded', 'c2 skipped', 'c3 skipped', 'c4 skipped']);
  assert.equal(calls.filter(c => c.method === 'skydive_cursor').length, 1);
});

test('a drag that is called off leaves the pointer and the keys where they are', async () => {
  // Below a list was scrolled since, and so the focus is there.
  const {stream, send, look, calls, typed} = await phone();
  await send(move(10, above), {type:'computer.drag'}, move(20, below), {type:'computer.scroll', dx:0, dy:-300});
  await stream.receive({type:'computer.safety.started', check_id:'a'});
  await stream.receive({type:'computer.safety.finished', check_id:'a', outcome:'allowed'});
  heard(); await look();
  await send(text('hello'));
  assert.deepEqual(typed().map(c => [c.px, c.py]), [[10, above]]);
  await send({type:'computer.scroll', dx:0, dy:-300});
  assert.deepEqual([calls.at(-1).x, calls.at(-1).y], [20, below]);
  // One that is refused has not even come down.
  const whole = await phone({panes:null, answer:(method, p) => p.phase !== 'down'});
  await whole.send(move(30, above), {type:'computer.drag'}, {type:'computer.release'});
  heard(); await whole.look();
  await whole.send({type:'computer.scroll', dx:0, dy:-300});
  assert.deepEqual([whole.calls.at(-1).method, whole.calls.at(-1).x, whole.calls.at(-1).y], ['skydive_scroll', 30, above]);
});

test('nothing builds on a message that never came', async () => {
  for (const panes of [both, null]) {
    const {send, lose, presses, typed, calls} = await phone({panes});
    await send(move(10, above), click);
    lose();
    await send(text('hello'), press('Return'));
    assert.deepEqual([typed(), calls.filter(c => c.method === 'press_key')], [[], []]);
    heard();
    await send(move(20, below), click, text('hello'));
    assert.deepEqual([presses().at(-1), typed().map(c => c.text)], [[20, below], ['hello']]);
  }
});

test('what is said again does not hold up a half', async () => {
  const {send, open, settle, stamp, results, presses} = await phone({hold:(method, p) => method === 'click' && p.x === 10});
  await send(move(20, below), click);
  const done = send(move(10, above), click);
  await settle();
  done.also = send({op:'ready', command_id:'c1', input_video_capture_ntp_ms:stamp(), command:move(20, below)}, move(21, below), click);
  await settle();
  assert.deepEqual(presses(), [[20, below], [10, above], [21, below]]);
  open.shift().end();
  await Promise.all([done, done.also]);
  assert.deepEqual(results.slice(2), ['c3 succeeded', 'c4 succeeded', 'c1 succeeded', 'c5 succeeded', 'c6 succeeded']);
});

test('a key that is held is let go when something is refused', async () => {
  for (const panes of [both, null]) {
    let refused = 0;
    const {send, calls} = await phone({panes, answer:method => method !== 'press_key' || refused++ > 0});
    await send(move(10, above), click, {type:'computer.hold', key:'shift'}, press('Right'), {type:'computer.release', key:'shift'});
    heard();
    await send(press('Down'));
    assert.deepEqual(calls.filter(c => c.method === 'press_key').map(c => c.key), ['shift+right', 'down']);
  }
});

test('a picture stays as long as steps wait with it, however many come after it', async () => {
  for (const panes of [both, null]) {
    const {send, open, look, stamp, settle, results, keeps} = await phone({panes, hold:method => ['click', 'skydive_confirm'].includes(method)});
    const first = stamp(), done = [send(move(10, above), click)];
    await settle();
    await look();
    done.push(send(move(20, above), {type:'computer.confirm', text:'Send it?'}, click));
    for (let i = 0; i < 500; i++) await look();
    for (let i = 0; i < 3; i++) { open.shift().end(); for (let n = 0; n < 200; n++) await look(); }
    await Promise.all(done);
    assert.deepEqual(results, [1, 2, 3, 4, 5].map(n => `c${n} succeeded`));
    assert.deepEqual(keeps, [[first], [first, first + 33]]);
    // It is given up with the next one that is named.
    await send(move(30, above));
    assert.deepEqual(keeps.at(-1), [stamp()]);
    await look();
    await send.at(first, move(40, above));
    assert.equal(results.at(-1), 'c7 skipped');
  }
});

test('a film in one half does not make the phone forget the picture that the model still thinks about', async () => {
  const {send, look, stamp, presses, results} = await phone();
  const seen = stamp();
  // Thirty pictures a second, for 29 seconds.
  for (let i = 0; i < 29 * 30; i++) await look();
  await send.at(seen, move(20, below), click, move(10, above), click);
  assert.deepEqual([presses(), results.every(r => r.endsWith('succeeded'))], [[[20, below], [10, above]], true]);
});

test('what comes after a drag waits for that and not for the other half', async () => {
  const {send, open, settle, calls} = await phone({hold:(method, p) => p.phase === 'down' || method === 'click' && p.x === 10 || method === 'type_text'});
  const done = [send(move(20, below), drag, move(30, below), release)];
  await settle();
  done.push(send(move(10, above))); // This is over long before the drag.
  await settle();
  done.push(send(move(40, below)), send(click, text('hello')), send(named(10, above)));
  await settle();
  const made = () => calls.filter(c => c.method === 'click' || c.method === 'type_text').map(c => c.x ?? c.text);
  assert.deepEqual(made(), [10]);
  open.find(c => c.phase).end(); await settle();
  assert.deepEqual(made(), [10, 40, 'hello']);
  for (const call of open.splice(0)) call.end();
  await Promise.all(done);
});

test('the phone hears that the second of two clicks comes at once', async () => {
  const {send, calls} = await phone();
  await send(move(10, above), click, click, move(12, above), click, move(20, below), click, move(30, below), click);
  assert.deepEqual(calls.filter(c => c.method === 'click' && c.more).map(c => c.x), [10]);
});
