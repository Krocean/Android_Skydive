import {test} from 'node:test';
import assert from 'node:assert/strict';
import timing from '../kernel/runtime/skydive/timing.json' with {type:'json'};
import {typedSession} from '../kernel/runtime/skydive/session.mjs';

// The call as the app makes it: by voice, with paced results.
async function call(commands = (_, report) => report({command_id:'one', status:'succeeded'}), more = {}) {
  const sent = [], calls = [], notes = [];
  const client = typedSession({voice:true, send:event => sent.push(event), ready:() => calls.push('ready'),
    close:error => calls.push('close ' + (error?.code ?? 'plainly')), redirect:() => calls.push('redirect'), look:() => calls.push('look'),
    linkChanged:() => {}, commands, clock:() => 1500.25, pace:timing.transport, note:what => notes.push(what), ...more});
  const receive = event => client.receive(typeof event === 'string' ? event : JSON.stringify(event));
  client.answer({session:{id:'one'}, transport:{type:'webrtc', sdp:'test'}});
  await receive({type:'session.created', session:{id:'one'}});
  calls.length = 0;
  return {client, receive, sent, calls, notes};
}
const batch = {type:'computer.commands'};

test('one refused message does not end a call', async () => {
  const {receive, sent, calls, notes} = await call();
  await receive({type:'error', error:{code:'outstanding_input', message:'private sample'}});
  assert.deepEqual(calls, ['redirect', 'look']);
  assert.deepEqual(notes, ['error outstanding_input']);
  await receive(batch);
  assert.equal(sent.length, 1);
});

test('errors that cannot get better end it with their reason', async () => {
  for (const code of ['usage_limit_reached', 'insufficient_quota']) {
    const {receive} = await call();
    await assert.rejects(receive({type:'error', error:{code}}), {code:'SKYDIVE_LIMIT'});
  }
  const {receive} = await call();
  await assert.rejects(receive({type:'error', error:{code:'session_expired'}}));
  const stuck = await call();
  for (let i = 0; i < 11; i++) await stuck.receive({type:'error', error:{code:'other'}});
  await assert.rejects(stuck.receive({type:'error', error:{code:'other'}}));
  const well = await call();
  for (let i = 0; i < 30; i++) { await well.receive({type:'error', error:{code:'other'}}); await well.receive(batch); }
});

test('messages this phone does not know are noted by name and passed over', async () => {
  const {receive, sent, calls, notes} = await call();
  for (const type of ['memory.update', 'session.updated', 'Private Sample']) await receive({type});
  await receive('not json');
  await receive('x'.repeat(262145));
  await receive({type:'input.accepted', delivery:'other', client_event_id:'x'});
  await receive({type:'tool.call'});
  assert.deepEqual(notes, ['event memory.update', 'event session.updated', 'event unnamed', 'json', 'size', 'call']);
  assert.deepEqual([sent, calls], [[], []]);
});

test('the service can end the call, and the user hears that it did', async () => {
  for (const [event, end] of [[{type:'closed', reason:'server_closed'}, 'SKYDIVE_CLOSED'],
    [{type:'session.closed', reason:'hangup'}, 'plainly']]) {
    const {receive, calls, sent} = await call();
    await receive(event);
    await receive(batch);
    assert.deepEqual([calls, sent], [['close ' + end], []]);
  }
});

test('results leave at once, share a message when they crowd, and carry the time of the pictures', async t => {
  t.mock.timers.enable({apis:['setTimeout', 'Date'], now:1_000_000});
  const {receive, sent} = await call((event, report) => { for (const command_id of event.ids) report({command_id, status:'skipped'}); });
  const sizes = () => sent.map(m => m.results.length);
  await receive({...batch, ids:['0']});
  assert.deepEqual(sizes(), [1]);
  assert.equal(sent[0].results[0].timestamp, 1_500_250);
  await receive({...batch, ids:Array.from({length:40}, (_, i) => 'a' + i)});
  assert.deepEqual(sizes(), [1]);
  t.mock.timers.tick(25);
  assert.deepEqual(sizes(), [1, 16]);
  t.mock.timers.tick(25);
  t.mock.timers.tick(25);
  assert.deepEqual(sizes(), [1, 16, 16, 8]);
  assert.equal(new Set(sent.flatMap(m => m.results.map(r => r.command_id))).size, 41);
  t.mock.timers.tick(1000);
  assert.equal(sent.length, 4);
});

test('the last result is not held back by the end of the call', async t => {
  t.mock.timers.enable({apis:['setTimeout', 'Date'], now:1_000_000});
  const {receive, sent, calls} = await call((_, report) => { for (const id of ['a', 'b', 'c']) report({command_id:id, status:'succeeded'}, id === 'c'); });
  await receive(batch);
  assert.deepEqual(sent.map(m => m.results?.map(r => r.command_id) ?? m.type), [['a'], ['b', 'c'], 'session.close']);
  assert.deepEqual(calls, ['close plainly']);
});

test('a service that minds the time gets results without it', async t => {
  t.mock.timers.enable({apis:['setTimeout', 'Date'], now:1_000_000});
  const {receive, sent} = await call();
  await receive(batch);
  await receive({type:'error', error:{code:'invalid_event', message:'timestamp'}});
  t.mock.timers.tick(25);
  await receive(batch);
  assert.deepEqual(sent.map(m => 'timestamp' in m.results[0]), [true, false]);
});

test('a service that minds the order of the results still gets their time', async t => {
  t.mock.timers.enable({apis:['setTimeout', 'Date'], now:1_000_000});
  let overtook = true;
  const {receive, sent} = await call(undefined, {minds:() => { const was = overtook; overtook = false; return was; }});
  await receive(batch);
  for (const timed of [true, false]) {
    await receive({type:'error', error:{code:'invalid_event', message:'timestamp'}});
    t.mock.timers.tick(25);
    await receive(batch);
    assert.equal('timestamp' in sent.at(-1).results[0], timed);
  }
});

test('a word from the phone drops nothing, and a service that does not want it gets no more', async () => {
  const {client, receive, sent, calls, notes} = await call();
  await receive(batch);
  // It keeps the same distance as everything else, and comes after what is known already.
  assert.equal(client.remark('[phone] one'), false);
  await new Promise(resolve => setTimeout(resolve, 60));
  assert.equal(client.remark('[phone] one'), true);
  assert.deepEqual(sent.map(event => event.type), ['computer.command.results', 'input.text.append']);
  assert.equal(sent[1].text, '[phone] one');
  assert.equal(sent[1].source, 'typed');
  await receive({type:'input.accepted', delivery:'inference_transport', client_event_id:sent[1].event_id, submission_id:sent[1].submission_id});
  assert.deepEqual(calls, []);
  assert.equal(client.remark('[phone] two'), false);
  await new Promise(resolve => setTimeout(resolve, 60));
  assert.equal(client.remark('[phone] two'), true);
  await receive({type:'error', error:{code:'invalid_event', message:'not now'}});
  assert.deepEqual(calls, []);
  assert.deepEqual(notes, ['error invalid_event', 'remark refused']);
  assert.equal(client.remark('[phone] three'), false);
  // The clock in the results was not what the service minded.
  await receive(batch);
  await new Promise(resolve => setTimeout(resolve, 60));
  assert.ok(sent.at(-1).results[0].timestamp > 0);
  // Whatever is wrong now is about something else.
  await receive({type:'error', error:{code:'other'}});
  assert.deepEqual(calls, ['redirect', 'look']);
  client.stop();
  assert.equal(client.remark('[phone] four'), false);
});

test('an end of the call right after a word from the phone is still an end', async () => {
  const {client, receive} = await call();
  client.remark('[phone] one');
  await assert.rejects(receive({type:'error', error:{code:'usage_limit_reached'}}), {code:'SKYDIVE_LIMIT'});
});
