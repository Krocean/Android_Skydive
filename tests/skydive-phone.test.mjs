import {test} from 'node:test';
import assert from 'node:assert/strict';
import {openSkydive} from '../kernel/runtime/skydive/android.mjs';
import {phoneKey, phonePause, phoneQuestion, phoneScroll, phoneWords} from '../kernel/runtime/skydive/phone.mjs';

globalThis.phoneClock = () => Date.now();

// A phone that compares each command with its picture, as Android does.
async function phone(answer = () => true) {
  const calls = [], failures = [];
  let window = 1, stamp = 0;
  const stream = await openSkydive('phone', async (_, {method, params}) => {
    if (method === 'skydive_open') return {app:'phone', stream_id:'s', foreground:true, cursor:true, live_voice:true, ink:true, checks:true};
    if (method === 'skydive_frame') return {frame_id:stamp, input_video_capture_ntp_ms:stamp, input_window:window,
      width:960, height:2080, mimeType:'video/avc', data:true};
    if (method === 'skydive_look') return true; // It asks for a new picture.
    if (method === 'skydive_keep') return true;
    calls.push({method, ...params});
    return answer(method, params, calls);
  }, undefined, {sessionId:'t'}, error => failures.push(error));
  let batch = 0, serial = 0;
  const look = async (id = window) => { window = id; stamp += 33; await stream.next({video:true}); return stamp; };
  const send = async (at, ...commands) => {
    const results = [];
    await stream.receive({type:'computer.commands', batch_seq:batch++, updates:commands.map(command =>
      ({op:'ready', command_id:`c${++serial}`, input_video_capture_ntp_ms:at, command}))}, result => results.push(result));
    return results.map(r => r.status + (r.code ? ':' + r.code : ''));
  };
  await look();
  return {stream, calls, failures, look, send};
}
const move = (x, y) => ({type:'computer.move', x:{absolute:x}, y:{absolute:y}});
const click = {type:'computer.click', button:'left'};
const text = value => ({type:'computer.text', text:value});
const press = key => ({type:'computer.press', key});

test('one batch can open a field, fill it and submit it', async () => {
  const {send, calls} = await phone();
  assert.deepEqual(await send(33, move(100, 200), click, text('hello'), press('Return')), Array(4).fill('succeeded'));
  assert.deepEqual(calls.map(c => c.method), ['skydive_cursor', 'click', 'type_text', 'press_key']);
  // Every step names the picture it came from. Android decides whether it still holds.
  assert.deepEqual(new Set(calls.map(c => c.picture).filter(Boolean)), new Set([33]));
});

test('a refused step stops what was built on it, with the reason', async () => {
  const stale = await phone(method => method !== 'click');
  assert.deepEqual(await stale.send(33, move(1, 1), click, text('x')), ['succeeded', 'skipped:stale_context', 'skipped:stale_context']);
  assert.equal(stale.calls.filter(c => c.method === 'type_text').length, 0);
  const unable = await phone(method => method === 'type_text' ? 'failed' : true);
  assert.deepEqual(await unable.send(33, text('x'), press('Return')), ['failed:invalid_command', 'skipped:stale_context']);
  assert.equal(unable.calls.filter(c => c.method === 'press_key').length, 0);
});

test('nothing is pressed after a command this phone does not know', async () => {
  // A command that asks for leave must not be passed over on the way to what it was about.
  const strange = await phone();
  assert.deepEqual(await strange.send(33, move(5, 5), {type:'computer.something_new', text:'Send it?'}, click, press('Return')),
    ['succeeded', 'failed:invalid_command', 'skipped:stale_context', 'skipped:stale_context']);
  assert.deepEqual(strange.calls.filter(c => ['click', 'press_key'].includes(c.method)), []);
  assert.equal(strange.failures.length, 0);
  // A drawing that cannot be shown changes nothing for the press after it.
  const {send, calls} = await phone();
  assert.deepEqual(await send(33, move(5, 5), {type:'computer.ink', tool:'brush'}, click), ['succeeded', 'failed:invalid_command', 'succeeded']);
  assert.equal(calls.filter(c => c.method === 'click').length, 1);
});

test('a step that needs leave waits for the user, and a no stops what follows', async () => {
  const pay = {type:'computer.confirm', title:'Pay', message:'12,000 won\nto the shop'};
  const yes = await phone();
  assert.deepEqual(await yes.send(33, move(5, 5), pay, click), Array(3).fill('succeeded'));
  assert.deepEqual(yes.calls.map(c => c.method), ['skydive_cursor', 'skydive_confirm', 'click']);
  assert.equal(yes.calls[1].text, 'Pay. 12,000 won to the shop');
  const no = await phone(method => method !== 'skydive_confirm');
  assert.deepEqual(await no.send(33, move(5, 5), pay, click), ['succeeded', 'failed:execution_failed', 'skipped:stale_context']);
  assert.deepEqual(no.calls.map(c => c.method), ['skydive_cursor', 'skydive_confirm']);
  assert.equal(no.failures.length, 0);
});

test('a withdrawn question is a no, and does not wait behind itself', async () => {
  for (const type of ['computer.confirm.cancel', 'computer.stop']) {
    let answer;
    const {send, calls} = await phone((method, params) => method !== 'skydive_confirm' ? true
      : params.cancel ? (answer(false), true) : new Promise(resolve => { answer = resolve; }));
    const asked = send(33, move(5, 5), {type:'computer.confirm', text:'Send?'}, click);
    while (!answer) await new Promise(resolve => setImmediate(resolve));
    const withdrawn = await send(33, {type});
    // The answer to a stop waits for the step it stopped.
    if (type !== 'computer.stop') assert.deepEqual(withdrawn, ['succeeded']);
    assert.deepEqual(await asked, ['succeeded', 'failed:execution_failed', 'skipped:stale_context']);
    assert.equal(calls.filter(c => c.method === 'click').length, 0);
  }
});

test('a refused safety check ends the call', async () => {
  const {stream, send, calls} = await phone();
  await stream.receive({type:'computer.safety.started', check_id:'check'});
  assert.deepEqual(await send(33, move(5, 5), click), Array(2).fill('skipped:stale_context'));
  await assert.rejects(stream.receive({type:'computer.safety.finished', check_id:'check', outcome:'blocked'}), {code:'SKYDIVE_BLOCKED'});
  // The model may not try again on its own.
  await assert.rejects(send(33, move(5, 5), click));
  assert.deepEqual(calls.map(c => c.method).filter(method => method !== 'skydive_stop'), []);
});

test('a safety check that passes lets the next plan go on', async () => {
  const {stream, send} = await phone();
  await stream.receive({type:'computer.safety.started', check_id:'check'});
  await stream.receive({type:'computer.safety.finished', check_id:'check', outcome:'allowed'});
  assert.deepEqual(await send(33, move(5, 5), click), Array(2).fill('succeeded'));
});

test('a command sent twice is done once and answered twice', async () => {
  const {stream, calls} = await phone();
  const results = [];
  const updates = [{op:'ready', command_id:'same', input_video_capture_ntp_ms:33, command:text('a')}];
  for (const batch_seq of [0, 1]) await stream.receive({type:'computer.commands', batch_seq, updates}, r => results.push(r));
  assert.deepEqual(results, Array(2).fill({command_id:'same', status:'succeeded'}));
  assert.equal(calls.length, 1);
});

test('an update that makes no sense is answered, and nothing is built on it', async t => {
  t.mock.timers.enable({apis:['Date'], now:1_000_000});
  const {stream, send, calls, failures} = await phone();
  const results = [];
  const ready = (command_id, command) => ({op:'ready', command_id, input_video_capture_ntp_ms:33, command});
  await stream.receive({type:'computer.commands', batch_seq:0, updates:[ready('a', move(5, 5)), ready('b'), ready('c', click),
    {op:'later', command_id:'d'}, null, ready(7, click)]}, r => results.push([r.command_id, r.status]));
  assert.deepEqual(results, [['a', 'succeeded'], ['b', 'failed'], ['c', 'skipped']]);
  await stream.receive({type:'computer.commands', batch_seq:1, updates:'none'});
  t.mock.timers.tick(600); // Long enough to have heard of it.
  // Nobody knows what was in the messages before this one.
  await stream.receive({type:'computer.commands', batch_seq:9, updates:[ready('e', click)]}, r => results.push(r.status));
  t.mock.timers.tick(600);
  await stream.receive({type:'computer.commands', batch_seq:10, updates:[ready('f', move(6, 6)), ready('g', click)]}, r => results.push(r.status));
  assert.deepEqual(results.slice(3), ['skipped', 'succeeded', 'succeeded']);
  assert.deepEqual(calls.map(c => c.method), ['skydive_cursor', 'skydive_cursor', 'click']);
  assert.equal(failures.length, 0);
});

test('nobody is cut off by a hang-up right after a question', async t => {
  t.mock.timers.enable({apis:['Date'], now:1_000_000});
  const {send, calls} = await phone();
  const ask = value => ({type:'computer.ink', tool:'text1', points:['5,5'], text:value});
  assert.deepEqual(await send(33, ask('[help] Which one?'), {type:'computer.hangup'}), ['succeeded', 'failed:execution_failed']);
  assert.equal(calls[0].text, 'Which one?');
  // Nothing was to come after it, but every command gets its answer.
  assert.deepEqual(await send(33, {type:'computer.hangup'}, move(5, 5), click), ['failed:execution_failed', 'skipped:stale_context', 'skipped:stale_context']);
  assert.equal(calls.length, 1);
  t.mock.timers.tick(4_000); // Long enough to have heard an answer.
  assert.deepEqual(await send(33, {type:'computer.hangup'}), ['succeeded']);
  const done = await phone();
  assert.deepEqual(await done.send(33, ask('[done] Sent.'), {type:'computer.hangup'}), ['succeeded', 'succeeded']);
  assert.equal(done.calls[0].text, 'Sent.');
});

test('a click may name its own place', async () => {
  const {send, calls} = await phone();
  assert.deepEqual(await send(33, {type:'computer.click', button:'left', x:{absolute:40}, y:{absolute:50}}, {type:'computer.scroll', dx:0, dy:-9}),
    ['succeeded', 'succeeded']);
  assert.deepEqual(calls.map(c => [c.method, c.x, c.y]), [['click', 40, 50], ['skydive_scroll', 40, 50]]);
  assert.deepEqual(await send(33, {type:'computer.click', button:'left', x:4000, y:50}), ['failed:invalid_command']);
});

test('a double click is one command and one gesture', async () => {
  const {send, calls, failures} = await phone();
  assert.deepEqual(await send(33, move(5, 5), {type:'computer.double_click', button:'left'}), ['succeeded', 'succeeded']);
  const taps = calls.filter(c => c.method === 'click');
  assert.equal(taps.length, 1);
  assert.equal(taps[0].twice, true);
  assert.equal(failures.length, 0);
});

test('two clicks on one spot stay a double tap even when the first changes the window', async () => {
  let phoneState;
  phoneState = await phone(async method => { if (method === 'click') await phoneState?.look(2); return true; });
  assert.deepEqual(await phoneState.send(33, move(5, 5), click, click), Array(3).fill('succeeded'));
  assert.deepEqual(phoneState.calls.filter(c => c.method === 'click').map(c => c.again === true), [false, true]);
});

test('batches that overlap take turns and none is lost', async () => {
  const {send, calls} = await phone(() => new Promise(resolve => setTimeout(resolve, 5, true)));
  const sent = [text('a'), text('b'), text('c')].map(command => send(33, command));
  assert.deepEqual((await Promise.all(sent)).flat(), Array(3).fill('succeeded'));
  assert.deepEqual(calls.map(c => c.text), ['a', 'b', 'c']);
});

test('stop does not wait for its turn', async () => {
  const gate = Promise.withResolvers();
  const {send, calls} = await phone(() => gate.promise);
  const first = send(33, text('a'), text('b'));
  await send(33, {type:'computer.stop'}); // Returns while the first command is still on the phone.
  gate.resolve(true);
  assert.deepEqual(await first, ['succeeded', 'skipped:stale_context']);
  assert.deepEqual(calls.map(c => c.text ?? c.method), ['a', 'skydive_interrupt']);
});

test('a safety check takes back a click the phone has not made yet', async () => {
  // Android answers a click only once the screen has settled. Until then it can still let go of it.
  let letGo;
  const {stream, send, calls} = await phone(method => method === 'click' ? new Promise(resolve => { letGo = resolve; })
    : (method === 'skydive_interrupt' && letGo(false), true));
  const waiting = send(33, move(5, 5), click, text('a'));
  while (!letGo) await new Promise(resolve => setImmediate(resolve));
  await stream.receive({type:'computer.safety.started', check_id:'check'});
  assert.deepEqual(await waiting, ['succeeded', 'skipped:stale_context', 'skipped:stale_context']);
  assert.deepEqual(calls.map(c => c.method), ['skydive_cursor', 'click', 'skydive_interrupt']);
});

test('the user moving something forgets the old place and the old pictures', async t => {
  t.mock.timers.enable({apis:['Date'], now:1_000_000});
  const {send, stream, look} = await phone();
  await send(33, move(5, 5));
  stream.redirect({forgetPictures:true});
  assert.deepEqual(await send(33, click), ['skipped:stale_context']);
  t.mock.timers.tick(600); // Long enough to have heard of it.
  assert.deepEqual(await send(await look(), click), ['failed:invalid_command']);
});

test('a drag names one finger from the first command to the last', async () => {
  const {send, calls} = await phone();
  assert.deepEqual(await send(33, move(5, 5), {type:'computer.drag', button:'left'}, move(50, 60), {type:'computer.release'}), Array(4).fill('succeeded'));
  const drags = calls.filter(c => c.method === 'drag');
  assert.deepEqual(drags.map(c => c.phase), ['down', 'move', 'up']);
  assert.equal(new Set(drags.map(c => c.gesture_id)).size, 1);
});

test('erasing a selection asks Android for proof of it', async () => {
  const {send, calls} = await phone();
  await send(33, press('cmd+a'), press('BackSpace'), text('new'));
  assert.deepEqual(calls.map(c => [c.key ?? c.text, c.require_selection, c.after_delete]),
    [['ctrl+a', undefined, undefined], ['backspace', true, undefined], ['new', true, true]]);
});

test('desktop keys mean their nearest phone action', () => {
  const key = value => phoneKey({type:'computer.press', key:value}, []);
  for (const [name, expected] of Object.entries({
    'cmd+space':'spotlight', 'cmd+tab':'recents', 'cmd+h':'launcher', 'cmd+[':'back', Escape:'back', 'alt+Left':'back',
    'cmd+l':'address', Return:'enter', 'shift+Return':'newline', 'option+Return':'newline', BackSpace:'backspace',
    'cmd+Left':'home', 'option+Left':'ctrl+left', 'shift+Down':'shift+down', Page_Down:'page_down', 'cmd+shift+z':'ctrl+shift+z',
  })) assert.deepEqual(key(name), {key:expected}, name);
  assert.deepEqual(key('a'), {text:'a'});
  assert.deepEqual(key('shift+a'), {text:'A'});
  assert.deepEqual(key('slash'), {text:'/'});
  for (const refused of ['cmd+q', 'ctrl+alt+Delete', 'F13', 'cmd+w']) assert.throws(() => key(refused), refused);
  assert.throws(() => phoneKey({type:'computer.hotkey', name:'lock_screen'}, []));
  assert.deepEqual(phoneKey({type:'computer.press', key:'a'}, ['cmd']), {key:'ctrl+a'});
  const hot = name => phoneKey({type:'computer.hotkey', name}, []).key;
  assert.deepEqual(['notification_center', 'control_center', 'show_desktop'].map(hot), ['notifications', 'quick_settings', 'launcher']);
});

test('wheel and wait keep their size', () => {
  assert.deepEqual(phoneScroll({dy:-300.5}), {dx:0, dy:-300.5});
  assert.equal(phoneScroll({dx:0, dy:0}), undefined);
  assert.throws(() => phoneScroll({dy:NaN}));
  assert.equal(phonePause({type:'computer.wait', timestamp:12.5}, () => 12_000), 500);
  assert.equal(phonePause({type:'computer.wait', timestamp:11}, () => 12_000), 0);
  assert.throws(() => phonePause({type:'computer.sleep', ms:90_000}, () => 0));
});

test('a question to the user leaves nothing out', () => {
  assert.equal(phoneQuestion({title:'Pay', message:'12,000 won\n to the shop', detail:'Card 6411'}), 'Pay. 12,000 won to the shop. Card 6411');
  assert.equal(phoneQuestion({title:'Send?', text:'send?', reason:'New number'}), 'Send? New number');
  assert.equal(phoneQuestion({}), '');
  assert.equal(phoneQuestion({text:'x'.repeat(2000)}).length, 1000);
});

test('the phone learns which words are a question and must show at once', async () => {
  const {send, calls} = await phone();
  const label = text => ({type:'computer.label', text});
  await send(33, label('설정을 엽니다.'), move(5, 5), click, label('어느 쪽으로 할까요?'));
  assert.deepEqual(calls.filter(c => c.method === 'skydive_label').map(c => [c.text, c.question]),
    [['설정을 엽니다.', false], ['어느 쪽으로 할까요?', true]]);
});

test('marks before the words are for the app, and a question is noticed', () => {
  assert.deepEqual(phoneWords('[done] Sent.'), {text:'Sent.', question:false});
  assert.deepEqual(phoneWords('[help] Which one'), {text:'Which one', question:true});
  assert.deepEqual(phoneWords('어느 쪽으로 할까요?'), {text:'어느 쪽으로 할까요?', question:true});
});
