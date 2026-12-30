// Android end of a live computer-use session. The transport owns delivery and may
// request one frame while executing a command. Never replay an input.
import {InvalidCommand, axis, commandEvents, desktopCommand, desktopInk, editorKey} from './commands.mjs';
import {harmless, phoneCursor, phoneKey, phonePause, phoneQuestion, phoneScroll, phoneWords} from './phone.mjs';
import timers from 'node:timers/promises';
import timing from './timing.json' with {type:'json'};

// A split screen that has been gone for this long is a new one when it comes back.
const WHOLE_MS = 5000;
// The model is at work when it has sent something this lately.
const WORKING_MS = 20_000;
// It cannot look at a new picture and answer any faster.
const LOOK_MS = 500;
// It goes by one picture for this long at most. After that no newer one gets through to it.
const BLIND_MS = 30_000;
// A film in one half brings thirty new ones a second. A step by one that was forgotten can only be refused, and so can every
// other one of a model that thinks for longer than they last. The phone keeps as many.
const PICTURES = 30 * BLIND_MS / 1000;
// The new picture for whoever tries again is not taken before that.
const ASK_MS = 30;
// So many changes from one half to the other, with nothing sent for both, are a habit.
const TURNS = 2;

function point(x, y, frame) {
  if (![x,y].every(Number.isFinite) || x < 0 || y < 0 || x >= frame.width || y >= frame.height)
    throw new InvalidCommand('Point outside picture');
  return {x,y};
}

// DesktopCommandSyntax uses picture pixels. Keep Android-only gesture mapping
// here so a transport cannot submit arbitrary device calls.
function action(command, cursor, frame, wheel) {
  if (typeof command !== 'string' || command.length > 8192 || /[\r\n]/.test(command))
    throw new InvalidCommand('Invalid command');
  const move = /^move\s*(\d+),(\d+)$/.exec(command);
  if (move) return {cursor:point(+move[1], +move[2], frame)};
  if (command.startsWith('text ') && command.length > 5)
    return {method:'type_text', params:{text:command.slice(5)}};
  const key = /^key ([A-Za-z0-9_+]+)$/.exec(command);
  if (key) return {method:'press_key', params:{key:key[1]}};
  if (!cursor) throw new InvalidCommand('Move inside the picture before using the pointer');
  if (command === 'click' || command === 'rightclick')
    return {method:'click', params:{...cursor, mouse_button:command === 'click' ? 'left' : 'right'}};
  const drag = /^drag (\d+),(\d+)$/.exec(command);
  if (drag) {
    const end = point(+drag[1], +drag[2], frame);
    return {method:'drag', cursor:end, params:{from_x:cursor.x, from_y:cursor.y, to_x:end.x, to_y:end.y}};
  }
  const scroll = /^scroll\s*(-?\d+)(?:,(-?\d+))?$/.exec(command);
  if (scroll) {
    const dy = +scroll[1], dx = +(scroll[2] || 0);
    if ((!dx && !dy) || Math.abs(dx) >= frame.width || Math.abs(dy) >= frame.height)
      throw new InvalidCommand('Invalid scroll distance');
    if (wheel) return {method:'skydive_scroll', params:{...cursor, dx, dy}};
    // Positive wheel deltas move the content down/right. Keep the swipe
    // inside the picture, shifting its origin near an edge if necessary.
    const start = (p,d,size) => Math.max(0, -d, Math.min(p, size - 1 - d));
    const x = start(cursor.x, dx, frame.width), y = start(cursor.y, dy, frame.height);
    return {method:'drag', params:{from_x:x, from_y:y, to_x:x+dx, to_y:y+dy}};
  }
  throw new InvalidCommand('Unsupported Skydive command');
}

// Supplied by the local task owner, never from the signaling or command
// channel. Snapshot it before awaits so later turns cannot take over a lease.
export function skydiveTask(task) {
  const {sessionId, threadId = sessionId} = task ?? {};
  for (const id of [sessionId, threadId]) {
    if (typeof id !== 'string' || !id.trim() || id.length > 512) throw Error('Skydive requires a task and thread');
  }
  return Object.freeze({sessionId, threadId});
}

// A cold task can be visible to ActivityManager before its window joins
// accessibility. Retry one explicitly transient observation, never input.
export async function observeWindow(observe, signal) {
  signal?.throwIfAborted();
  try { return await observe(); }
  catch (error) {
    signal?.throwIfAborted();
    if (!/window is not accessible yet|App control is starting/.test(error.message)) throw error;
    return observe();
  }
}

/** What the model is told when the screen has split. @param halves in pixels of its picture: left, top, right, bottom. */
export function halvesNote([one, two]) {
  const stacked = one[3] <= two[1];
  const [first, second] = stacked ? ['upper', 'lower'] : ['left', 'right'];
  const span = ([l, t, r, b]) => stacked ? `y ${t} to ${b}` : `x ${l} to ${r}`;
  const middle = ([l, t, r, b]) => `(${Math.round((l + r) / 2)}, ${Math.round((t + b) / 2)})`;
  return `[phone] The screen is split now. The ${first} half is ${span(one)}, the ${second} half is ${span(two)}. ` +
    'You have two pointers, one in each half, and they work at the same time. ' +
    'As long as both halves have something left to do, every batch holds the next steps for both, ' +
    `for example: move to ${middle(one)}, click, move to ${middle(two)}, click. ` +
    'A step that opens a new screen ends the steps for its own half only. ' +
    'This is no request and answers no question. Say nothing about it. ' +
    'If you are in the middle of a task, go on with it. If you are waiting for the user, keep waiting.';
}
export const turnsNote = '[phone] You are working in one half after the other. Both pointers can work at the same time: ' +
  'put the next steps for both halves into the same batch. This answers no question. Say nothing about it.';

/** Steps that do something to an app. */
const ACTS = new Set(['computer.click', 'computer.double_click', 'computer.scroll', 'computer.drag', 'computer.text', 'computer.press', 'computer.hotkey']);
const TYPES = new Set(['computer.text', 'computer.press', 'computer.hotkey']);
const PAUSES = new Set(['computer.sleep', 'computer.wait']);
/** Keys that open something over both apps. */
const OVER = new Set(['launcher', 'recents', 'notifications', 'quick_settings', 'spotlight']);
/** Those, keys that carry something from one app to the other, and Back while nobody knows whose page it is for. */
const SHARED = new Set([...OVER, 'back', 'ctrl+c', 'ctrl+x', 'ctrl+v']);
/** Keys that go into no field. Nobody keeps the keyboard for them. */
const LOOSE = new Set(['address', 'page_up', 'page_down']);

export async function openSkydive(app, call, signal, task, onFailure, retainDisplay = false, onLabel, note, remark) {
  if (typeof app !== 'string' || !app.trim()) throw Error('App required');
  const {sessionId, threadId} = skydiveTask(task);
  const rpc = (method, params) => call('cua.call', {method, params:{...params, app}}, sessionId, threadId);
  let stopped, reading = false, asked = 0, cursor, pressed, ahead, frame, stream_id, showCursor, foreground, wheel;
  const acting = new Set(), sleeping = new Map(); // One for each half of a split screen.
  // The fingers that are down, with the half that each belongs to. Without one it has the whole screen.
  const grips = new Set();
  let modifierTimer, modifiers = [];
  // What was selected in a field, until something else happens there. Each half has its own.
  const edits = new Map();
  /** The half of the field that keys go to. */
  const fieldOf = ({key}) => (key ?? pressed)?.half;
  let liveVoice = false, ink = false;
  // The phone can compare a command with the picture it was based on. Then a
  // batch can go on after its own input, and the phone refuses what no longer fits.
  let checks = false;
  let questionAt = -Infinity, confirming = false;
  // A model that sees one picture tends to go through the halves of a split screen in turn, and then the second pointer
  // is of no use. The phone says so when the screen has split, and once more if the model goes on that way. It speaks
  // when no step is under way, so that nothing can be called off for it.
  // [burst]: the halves with steps in what the model has sent without looking at the screen in between.
  const pair = {told:false, warned:false, due:false, wholeAt:0, heardAt:-Infinity, open:0, sentAt:-Infinity, asked:false, going:false, burst:new Set(), last:undefined, turns:0};
  function brief() {
    const now = Date.now();
    if (!frame?.panes) { pair.wholeAt ||= now; return; }
    // Something may lie over both halves for a moment.
    if (pair.wholeAt && now - pair.wholeAt > WHOLE_MS) Object.assign(pair, {told:false, warned:false, due:false, last:undefined, turns:0});
    pair.wholeAt = 0;
    // Not while the user has the phone, and not before the model has done something after its last words to the user:
    // it could be taken for the answer.
    if (pair.open || pair.asked || now - pair.heardAt > WORKING_MS || events.paused || events.writing || confirming) return;
    if (!pair.told) pair.told = remark?.(halvesNote(frame.panes)) === true;
    else if (pair.due && !pair.warned) pair.warned = remark?.(turnsNote) === true;
  }
  /** @param used how many steps there are for each half */
  function worked(used) {
    const now = Date.now(), {burst} = pair;
    if (now - pair.sentAt > LOOK_MS) burst.clear();
    pair.sentAt = now;
    if (used.some(Boolean)) note?.('halves ' + used.join('|'));
    const before = burst.size;
    used.forEach((n, i) => { if (n) burst.add(i); });
    if (burst.size === 2) { pair.turns = 0; pair.last = undefined; pair.due = false; }
    else if (burst.size === 1 && !before) {
      const [side] = burst;
      if (pair.last === 1 - side && ++pair.turns >= TURNS) pair.due = true;
      pair.last = side;
    }
  }
  let refresh, inputEpoch = 0, lastStamp = -1, resample = false, lookedAt = -Infinity;
  // The halves take turns as they like, but each does its own steps in order.
  const sequences = [-1, -1];
  // The steps for a split screen that are not over, as they were sent, and which of those before has set [cursor] and [pressed].
  let trail = [], tip, sent = 0, cursorBy = 0, pressedBy = 0, forgotten = 0;
  const pictures = new Map();
  // Those that steps still wait with. A film in one half brings thirty new ones a second, and the user may take their time
  // to say yes.
  let kept = new Set();
  function keep() {
    const named = new Set(trail.filter(step => !step.over && !step.off && pictures.has(step.stamp)).map(step => step.stamp));
    if ([...named].every(stamp => kept.has(stamp))) return;
    kept = named;
    void rpc('skydive_keep', {stream_id, pictures:[...kept]}).catch(() => {});
  }
  /** The finger that is down in this half. Without a half, whichever it is. */
  const gripped = half => [...grips].find(grip => half === undefined || grip.half === half);
  /** Moves, fresh frames and sleeps cannot make it longer. */
  function grab(grip) {
    grip.timer = setTimeout(() => drop(grip.half), timing.input.skydiveHoldMs);
    grips.add(grip);
    return grip;
  }
  function letGo(grip) {
    clearTimeout(grip.timer);
    grips.delete(grip);
  }
  /** Take a finger away without dropping what it holds. */
  function giveUp(grip) {
    letGo(grip);
    // Cancellation never needs a fresh target. The stream and gesture
    // ids prevent a late cancel from lifting a subsequent touch.
    const {gesture_id, input_window} = grip;
    if (!stopped) void rpc('drag', {stream_id, gesture_id, input_window, phase:'cancel'})
      .catch(error => { if (!stopped) { onFailure?.(error); void stop().catch(() => {}); } });
  }
  function releaseModifiers() {
    clearTimeout(modifierTimer);
    modifierTimer = undefined;
    modifiers = [];
  }
  function wake(half) { for (const [nap, where] of sleeping) if (half === undefined || where === half) nap.abort(); }
  function stop(completed = false) {
    releaseModifiers();
    wake();
    grips.forEach(letGo);
    return stopped ??= Promise.resolve().then(() => stream_id
      ? rpc('skydive_stop', {stream_id, ...(completed && retainDisplay && {retain_display:true})}) : undefined);
  }
  function active() { if (stopped) throw Error('Stream closed'); }
  const monotonic = () => globalThis.phoneClock?.() ?? performance.now();
  async function fail(error) {
    // Publish the failure before releasing the encoder. A simultaneous
    // microphone read can otherwise report normal shutdown first.
    if (!stopped) onFailure?.(error);
    await stop();
    throw error;
  }
  try {
    const state = await observeWindow(() => rpc('skydive_open', {}), signal);
    if (typeof state.stream_id !== 'string' || !state.stream_id) throw Error('A live agent display is required. Check the installed service and app location.');
    app = state.app;
    stream_id = state.stream_id;
    showCursor = state.cursor === true;
    foreground = state.foreground === true;
    liveVoice = foreground && state.live_voice === true;
    ink = foreground && state.ink === true;
    checks = foreground && state.checks === true;
    wheel = !foreground && state.wheel === true;
    signal?.throwIfAborted();
  } catch (error) { await stop(); throw error; }
  // Coalesce concurrent decoder feedback. This request only wakes the
  // existing reader. It cannot open a display or start another frame read.
  async function requestKeyFrame() {
    active();
    return refresh ??= rpc('skydive_key_frame', {stream_id}).finally(() => { refresh = undefined; });
  }
  async function next({video = false, keyFrame = false, publish} = {}) {
    const mimeType = video ? 'video/avc' : 'image/jpeg';
    active();
    if (reading) throw Error('A frame is already pending');
    reading = true;
    const epoch = inputEpoch;
    if (video && resample) keyFrame = true;
    try {
      const image = await rpc('skydive_frame', {stream_id, mimeType, key_frame:keyFrame, after:frame?.deviceFrame ?? -1});
      active();
      if (image.stopped === true) return {stopped:true};
      if (image.unchanged) return image;
      const {frame_id, width, height} = image;
      const refreshed = image.sync_requested === true && (video || image.input_window !== frame?.input_window);
      if (!Number.isSafeInteger(frame_id) || frame_id < (frame?.deviceFrame ?? -1) ||
          (!keyFrame && !refreshed && frame_id === frame?.deviceFrame)
          || !Number.isInteger(width) || !Number.isInteger(height) || width <= 0 || height <= 0
          || !image.data || image.mimeType !== mimeType) throw Error('Invalid frame');
      // Android rotates the live projection in place and issues a new input
      // window. Only that boundary can authorize a change of picture coordinates.
      if (frame && (width !== frame.width || height !== frame.height) &&
          !(foreground && video && Number.isSafeInteger(image.input_window) &&
            image.input_window > frame.input_window)) throw Error('Display geometry changed');
      // Retain only metadata. Animation need not invalidate the command, but a
      // different window or a previously dispatched gesture changes the target.
      if (!checks && image.input_window !== frame?.input_window) {
        pictures.clear();
        events.interrupt();
      }
      // The local viewer addresses a JPEG by ID alone. A focus refresh
      // can reuse the same device buffer but must retire the previous ID.
      const id = video ? frame_id : Math.max(frame_id, (frame?.frame_id ?? -1) + 1);
      if (!Number.isSafeInteger(id)) throw Error('Frame sequence exhausted');
      frame = {frame_id:id, deviceFrame:frame_id, width, height, input_window:image.input_window, panes:image.panes};
      brief();
      // Advance the device reader even across a lost link, without making
      // an unsent picture addressable by a command.
      if (publish && !publish()) return {unchanged:true};
      // A read spanning an input may contain pixels captured before it.
      // Drop it and request an independent frame so the peer never has to
      // act on unaddressable pixels or decode a missing reference frame.
      resample = video && !checks && epoch !== inputEpoch;
      if (resample) return {unchanged:true};
      // A keyframe can resample a static display with the same content ID.
      // Only a new capture timestamp from a post-action read can authorize it.
      const stamp = image.input_video_capture_ntp_ms;
      const fresh = Number.isSafeInteger(stamp) && stamp > lastStamp;
      if (fresh) lastStamp = stamp;
      if (epoch === inputEpoch && fresh) {
        pictures.set(image.input_video_capture_ntp_ms, frame);
        // A release can still refer to the button-down picture after
        // many intervening video frames. Pin only that one observation.
        if (pictures.size > (checks ? PICTURES : 64) + kept.size) for (const old of pictures.keys()) {
          if (kept.has(old) || [...grips].some(grip => grip.stamp === old)) continue;
          pictures.delete(old);
          break;
        }
      }
      return video ? image : {...image,frame_id:id};
    } catch (error) { return fail(error); }
    finally { reading = false; }
  }
  async function execute({command_id, frame_id, command, x, y, wheel:turn, more, twice, half, placed, key, grip, order, input_video_capture_ntp_ms: capture}, typedText, phase, tapPicture) {
    active();
    if (acting.has(half)) throw Error('A command is already pending');
    const edit = edits.get(fieldOf({placed, key}));
    const picture = capture === undefined ? frame : tapPicture ?? pictures.get(capture) ??
      (edit?.stamp === capture ? edit.picture : undefined);
    if (!picture || (capture === undefined && picture.frame_id !== frame_id)) throw Error('Stale picture');
    frame_id = picture.frame_id;
    const own = half === undefined ? [0, 1] : [half];
    if (!Number.isSafeInteger(command_id) || own.some(n => command_id <= sequences[n])) throw Error('Out-of-order command');
    const origin = x === undefined && y === undefined ? cursor ??
      (turn || (typeof command === 'string' && command.startsWith('scroll')) ?
        {x:Math.floor(frame.width/2), y:Math.floor(frame.height/2)} : undefined) : point(x, y, frame);
    // A structured text command is one insertion, even across newlines.
    // Keep it out of the line-oriented local viewer's command parser.
    const op = turn ? {method:'skydive_scroll', params:{...origin, ...turn, ...(more && {more})}}
      : phase && phase !== 'move' ? {cursor:origin} : typedText === undefined
      ? action(command, origin, frame, wheel) : {method:'type_text', params:{text:typedText}};
    if (phase) {
      op.method = 'drag';
      op.params = {...op.cursor, gesture_id:grip.gesture_id, phase};
      // It stays in this half, as far as anybody knows. Others may touch the rest of the screen.
      if (phase === 'down' && half !== undefined) op.params.half = true;
    }
    const started = events.revision, called = events.calls, known = forgotten;
    // What has come since the user called everything off was not built on this. When it was the phone or the service, whoever
    // has sent that did not know.
    const builtOn = () => checks ? called === events.calls : started === events.revision;
    for (const n of own) sequences[n] = command_id;
    acting.add(half);
    try {
      if (op.method || (showCursor && op.cursor)) {
        const params = {...(op.method ? op.params : op.cursor), stream_id};
        if (checks) {
          params.picture = capture;
          if (tapPicture) params.again = true;
          if (twice) params.twice = true;
          // As on a desktop, keys go to where the last press was, not to where the pointer is. Back is for the page under that.
          const last = params.key === 'back' ? origin : key ?? pressed;
          if (picture.panes && last && params.x === undefined) { params.px = last.x; params.py = last.y; }
          // Every touch takes the keys to its half. The phone leaves the other one alone until what is typed next is there,
          // or the second of two quick clicks.
          if (['click', 'type_text', 'press_key'].includes(op.method)) {
            const next = follows({half, order});
            if (next?.written || op.method === 'click' && next?.type === 'computer.click' && next.place?.x === params.x && next.place?.y === params.y) params.more = true;
          }
        }
        if (foreground && op.method === 'drag' && (phase || command.startsWith('drag '))) params.pointer_drag = true;
        if (picture.input_window !== undefined) params.input_window = picture.input_window;
        // A delivered Ctrl+A does not prove selection. Keep checking on
        // every destructive key and the insertion, even after a Delete.
        if (edit?.replacement && (typedText !== undefined ||
            (op.method === 'press_key' && ['BackSpace','Delete','backspace','delete','ctrl+x','ctrl+v','ctrl+c'].includes(params.key)))) {
          params.require_selection = true;
          if (edit.replacement === 'deleted' && (typedText !== undefined || params.key === 'ctrl+v'))
            params.after_delete = true;
        }
        asked++;
        const accepted = await rpc(op.method ?? 'skydive_cursor', params).finally(() => { asked--; });
        // Nothing to do with an old picture. The phone has no such key, or the
        // field did not take the text. What follows would build on it.
        if (accepted === 'failed') {
          if (builtOn()) drop(half);
          return {type:'command_result', command_id, frame_id, invalid:true};
        }
        if (accepted === false) {
          if (!checks) pictures.clear();
          if (builtOn()) drop(half);
          return {type:'command_result', command_id, frame_id, interrupted:true};
        }
      }
      if (op.method && !checks && (!phase || phase === 'up')) {
        inputEpoch++;
        pictures.clear();
      }
      active();
      // UP itself can open a different window before its receipt arrives.
      // Never restore a retired cursor, but report a delivered release once.
      if (started !== events.revision && phase && phase !== 'up') {
        // Its finger is gone, and with it what was to be done with that.
        if (checks && builtOn()) drop(half);
        return {interrupted:true};
      }
      if (known === forgotten) {
        // The halves do not get here in the order of the steps. The pointer is where the last of those that were done has left it.
        // A scroll without a pointer is in the middle. That does not bring the pointer there.
        const press = op.method === 'click' || phase === 'down', at = op.cursor ?? (x === undefined && y === undefined ? cursor : origin);
        // Text goes to its field, wherever the pointer is on its way to by then.
        const keys = op.method === 'type_text' || op.method === 'press_key';
        if (!keys && (!placed || order > cursorBy)) { cursor = at; cursorBy = order ?? cursorBy; }
        if (press && (!placed || order > pressedBy)) { pressed = placed ? key : at; pressedBy = order ?? pressedBy; }
      }
      return {type:'command_result', command_id, frame_id, cursor};
    } catch (error) { return fail(error); }
    finally { acting.delete(half); }
  }
  /** What did not work in one half of the screen says nothing about the other. */
  function drop(half) {
    events.refuse(half);
    if (half === undefined) return;
    const grip = gripped(half);
    if (grip) giveUp(grip);
    wake(half);
  }
  /** The half that something is held in. -1 when that needs the whole phone, undefined when nothing is. */
  function holding() {
    const grip = gripped();
    return grip ? grip.half ?? -1 : modifiers.length ? -1 : undefined;
  }
  /** Whether a drag still waits for its turn, and its release has not come. */
  function dragging() {
    const step = trail.findLast(step => !step.over && !step.off && step.revision === events.revision && (step.grab || step.type === 'computer.release'));
    return step?.grab === true;
  }
  /** Who does what on a split screen. The pointer is followed in the order the steps were sent, because
   * the two halves do not get to them in that order. [fresh]: nothing is waiting before these. [along]: what is waiting
   * goes on in two halves. [undone]: what was not done before, and some of these were written without knowing that. */
  const beside = ({type, text}) => ['computer.label','computer.ink'].includes(type) ? !(typeof text === 'string' && phoneWords(text).question)
    : ['computer.move','computer.click','computer.double_click','computer.scroll','computer.sleep','computer.wait','computer.inspect'].includes(type);
  const grabs = ({type, button}) => type === 'computer.drag' || type === 'computer.hold' && button != null;
  /** Never part of a drag. */
  const apart = ({type, button}) => type === 'computer.confirm' || type === 'computer.hold' && button == null;
  const presses = command => Boolean(command) && (['computer.click','computer.double_click'].includes(command.type) || grabs(command));
  /** The key that this stands for. Null when the phone has none like it. */
  function keyOf(command) { try { return phoneKey(command, []).key; } catch { return null; } }
  /** Whether this is only for the half that has the keys. [written]: and goes into a field there. */
  function typed(command, written) {
    if (command.type === 'computer.text') return true;
    const key = keyOf(command);
    return key !== null && !SHARED.has(key) && !(written && LOOSE.has(key));
  }
  /** The half of a picture that this place is in. -1 when it is in none. */
  const halfAt = (picture, x, y) => picture?.panes?.findIndex(([l, t, r, b]) => x >= l && x < r && y >= t && y < b) ?? -1;
  /** The half that a drawing stays in. */
  function drawn({points}, picture) {
    const sides = new Set(Array.isArray(points) ? points.map(p => halfAt(picture, ...String(p).split(',').map(Number))) : []);
    return sides.size === 1 ? [...sides][0] : -1;
  }
  function plan(ready, fresh, along, undone) {
    const {revision} = events, types = ready.map(({command}) => command?.type), same = ahead?.revision === revision;
    // Go on from what is still to come, and otherwise from what has been. Whoever does not know that something was not done
    // goes on from there all the same.
    trail = trail.filter(step => step.no ? undone.has(step)
      : !fresh && !step.over && !step.off && (step.revision === revision || step.begun && step.aimed && step.known === forgotten));
    const press = trail.findLast(step => step.press && step.revision === revision);
    // Keys and drawings can go on in the other half when the pointer has not got to where they were planned.
    const aimed = trail.findLast(step => step.aimed);
    // Nobody knows yet what comes of a step that was under way when the rest was called off. Up to the next place that is
    // named, everything waits for that and begins where the pointer is then.
    const further = aimed?.order > cursorBy;
    let at = aimed && aimed.revision !== revision ? undefined : further ? aimed.at : cursor;
    // Whoever goes on from a place or a field that was never reached may know that or not. Then the one before counts, which may still be to
    // come. When those are in two halves, both are meant.
    let astray = further && aimed.no;
    const firm = trail.findLast(step => step.aimed && !step.no && step.order > cursorBy)?.at ?? cursor;
    // What is held after the last step that was sent. The phone may be past that one and still at a drag in the other half.
    // What was refused, or held for too long, is not held any more.
    const holds = holding();
    let hold = tip?.revision !== revision ? holds : holds !== undefined || trail.some(step => step.grab) ? tip.hold : undefined;
    let key = press?.order > pressedBy ? press.place?.key : same || fresh ? pressed : undefined;
    if (press?.no && key?.half !== (trail.findLast(step => step.press && !step.no && step.order > pressedBy)?.place?.key ?? pressed)?.half) key = undefined;
    const before = key;
    const places = ready.map(({command, stamp}) => {
      const order = ++sent;
      if (!command) return {side:-1, order, at};
      const {type, x, y} = command, from = at;
      try {
        if (type === 'computer.move') {
          at = {x:axis(x, at?.x), y:axis(y, at?.y)};
          astray &&= x?.absolute === undefined || y?.absolute === undefined;
        } else if (['computer.click','computer.double_click'].includes(type) && (x != null || y != null)) {
          at = {x:x?.absolute ?? x, y:y?.absolute ?? y};
          astray = false;
        }
      } catch { return {side:-1, order, at}; } // It is refused when its turn comes.
      // A pause and words depend on no picture, and need not name one.
      const picture = pictures.get(stamp) ?? (PAUSES.has(type) || stamp === undefined && harmless(type) ? frame : undefined);
      let side = at ? halfAt(picture, at.x, at.y) : -1;
      if (astray && side !== (firm ? halfAt(picture, firm.x, firm.y) : -1)) side = -1;
      // A distance from a place in the other half builds on what is done there.
      if (type === 'computer.move' && (x?.relative ?? y?.relative) !== undefined && side !== halfAt(picture, from.x, from.y)) side = -1;
      // Back leaves the page in the half of the pointer. Nobody has to press anything there first.
      const here = at && {...at, half:side < 0 ? undefined : side}, back = TYPES.has(type) && keyOf(command) === 'back';
      if (presses(command)) key = here;
      return {place:at && {...at, key:back ? here : key, placed:true, order}, side, order, at, back, press:presses(command), mark:type === 'computer.ink' ? drawn(command, picture) : undefined};
    });
    // After the search for an app, or whatever else has just come up over both halves, Back is for that.
    let wide = tip?.revision === revision && tip.wide;
    const until = i => { const up = types.indexOf('computer.release', i); return up < 0 ? types.length : up; };
    const steps = ready.map(({command}, i) => {
      const {side, place, order, at, press, mark} = places[i], type = types[i], held = hold !== undefined;
      const own = {place, order, at, press, revision, known:forgotten, stamp:ready[i].stamp};
      if (!command) return Object.assign(own, {hold});
      // What is held belongs to its half as long as it stays there. Once out of it, it has the whole screen until its
      // release. While that has not come it may still get out, and what the other half had to do before must be done by then.
      // Nor may anything that needs both halves come before the release: the other half could be waiting for that.
      if (type === 'computer.hold' && !grabs(command)) hold = -1;
      else if (grabs(command) && !held) hold = ready.slice(i, until(i)).every(({command:next}, n) => places[i + n].side === side && (!n || next && !apart(next))) ? side : -1;
      // A release is where the finger is, whatever picture it names.
      else if (hold !== undefined && hold !== side && type !== 'computer.release') hold = -1;
      // Whatever comes while a finger is held has to do with that finger, even if only to be refused.
      const back = places[i].back && side >= 0 && !held && !wide, keys = TYPES.has(type) && !back;
      wide = keys && (wide || OVER.has(keyOf(command)));
      const half = grabs(command) || type === 'computer.release' ? hold ?? -1 : back || beside(command) || hold >= 0 && !apart(command) ? hold ?? mark ?? side : -1;
      if (type === 'computer.release') hold = undefined;
      return Object.assign(own, {half:half < 0 ? undefined : half, held, keys, wide, aimed:!TYPES.has(type) && mark === undefined, alone:keys && !held && typed(command), written:keys && !held && typed(command, true),
        grab:grabs(command), after:grabs(command) && until(i) === types.length, hold, light:harmless(type), type});
    });
    tip = steps.findLast((_, i) => ready[i].command) ?? tip;
    // Text goes to the field that was pressed last, and so it belongs to that half. When a key on the way needs both
    // halves, the press does too: nothing may be touched between the two.
    let field = same && before && ahead.field === before.half ? before.half : undefined;
    for (let from = -1; from < steps.length;) {
      const next = steps.findIndex((step, i) => i > from && !step.held && presses(ready[i].command)), end = next < 0 ? steps.length : next;
      const run = steps.slice(from + 1, end), way = run.slice(0, run.findLastIndex(step => step.keys) + 1);
      if (from >= 0) field = steps[from].half;
      if (field !== undefined && way.every(step => step.keys ? step.alone : step.half !== undefined)) {
        for (const step of way) if (step.keys) step.half = field;
      } else if (way.length && from >= 0) {
        for (const step of steps.slice(from, grabs(ready[from].command) ? until(from) + 1 : from + 1)) step.half = undefined;
      }
      if (steps.slice(Math.max(from, 0), end).some(step => step.half === undefined)) field = undefined;
      from = end;
    }
    if (frame?.panes) worked([0, 1].map(half => steps.filter(step => step.half === half).length));
    trail.push(...steps.filter((_, i) => ready[i].command));
    keep();
    // The model writes its steps one after the other, and the phone may be at the last one by the time the next one is there.
    for (const [half, step] of rolling) if (goesOn(step)) { rolling.delete(half); void rpc('skydive_more', {stream_id, half}).catch(() => {}); }
    ahead = {field, revision};
    return {steps, alone:!along && steps.every(step => step.half === undefined)};
  }
  /** The scroll that the phone is at in each half, as long as it has not been told that another one follows. */
  const rolling = new Map();
  /** What this half does right after this step, as far as anybody knows. */
  function follows({half, order}) {
    const next = half !== undefined && trail.find(step => step.order > order && !step.off && !step.no && !step.light && step.type !== 'computer.move' && (step.half ?? half) === half);
    return next && next.half === half ? next : undefined;
  }
  /** Whether it scrolls again. The phone then makes room for both halves to scroll at once. */
  const goesOn = step => follows(step)?.type === 'computer.scroll';
  /** Words on their way to the user. */
  function say(raw) {
    const {text, question} = phoneWords(raw);
    questionAt = question ? monotonic() : -Infinity;
    // A model that says something and works on is not waiting for an answer.
    if (question || !pair.going) pair.asked = true;
    if (question) pair.going = false;
    return text.trim() ? text : raw;
  }
  async function pause(ms, half) {
    const nap = new AbortController(), {signal} = nap;
    sleeping.set(nap, half);
    try { await timers.setTimeout(ms, undefined, {signal}); }
    catch (error) { if (!signal.aborted) throw error; }
    finally { sleeping.delete(nap); }
    return !signal.aborted;
  }
  // Desktop commands on a phone that checks them. Every branch is one RPC.
  async function phone(body, source) {
    const {type} = body, {half, placed, grip:drag} = source;
    const pointer = placed ? {x:source.x, y:source.y} : cursor;
    if (type === 'computer.confirm') {
      // Only a finger on the screen can say yes. No answer, a cancel and the end of the call are all a no.
      confirming = true;
      const allowed = await rpc('skydive_confirm', {stream_id, text:phoneQuestion(body)})
        .finally(() => { confirming = false; }) === true;
      if (!allowed) { pair.asked = true; pair.going = false; events.refuse(); }
      return allowed ? {} : {invalid:true, code:'execution_failed'};
    }
    const look = ['computer.label', 'computer.ink'].includes(type) && phoneCursor(body.text);
    if (look) return await rpc('skydive_restyle', {stream_id, text:look}) === true ? {} : {invalid:true};
    const stamp = source.input_video_capture_ntp_ms ?? (harmless(type) ? lastStamp : undefined);
    if (!pictures.has(stamp)) {
      drop(half);
      return {interrupted:true};
    }
    const keyboard = drag ? undefined : phoneKey(body, modifiers);
    if (keyboard?.held) {
      if (!keyboard.held.length) releaseModifiers();
      else {
        modifierTimer ??= setTimeout(() => drop(), timing.input.skydiveHoldMs);
        modifiers = keyboard.held;
      }
      return {};
    }
    if (keyboard?.text !== undefined || (type === 'computer.text' && !drag)) {
      const text = keyboard?.text ?? body.text;
      if (typeof text !== 'string' || !text.length || text.length > 8192) throw new InvalidCommand('Invalid text');
      const field = fieldOf(source);
      try { return await execute(source, text); }
      finally { edits.delete(field); }
    }
    if (keyboard?.key) {
      const {key} = keyboard, field = fieldOf(source), {replacement:before} = edits.get(field) ?? {};
      const deleting = key === 'backspace' || key === 'delete';
      if (before === 'deleted' && deleting) return {noop:true};
      const result = await execute({...source, command:'key ' + key});
      if (!result.interrupted && !result.invalid) {
        const replacement = key === 'ctrl+a' ? 'selected' : deleting && before ? 'deleted' : undefined;
        if (half === undefined) edits.clear();
        edits.set(field, replacement && {replacement});
      }
      return result;
    }
    if (half === undefined) edits.clear();
    else edits.delete(half);
    if (type === 'computer.drag' || (type === 'computer.hold' && body.button)) {
      if (!pointer || drag || (body.button ?? 'left') !== 'left') throw new InvalidCommand('Invalid drag start');
      const grip = grab({gesture_id:source.command_id, input_window:pictures.get(stamp).input_window, stamp, half});
      return execute({...source, grip}, undefined, 'down');
    }
    if (type === 'computer.release') {
      if (!drag) return {}; // Nothing is held, so everything is released.
      clearTimeout(drag.timer);
      const result = await execute(source, undefined, 'up');
      letGo(drag);
      return result;
    }
    if (drag && type !== 'computer.move') throw new InvalidCommand('Expected drag motion or release');
    if (type === 'computer.scroll') {
      const wheel = phoneScroll(body);
      if (!wheel) return {noop:true};
      // The middle of a split screen is the bar between its halves.
      if (!pointer && pictures.get(stamp).panes) throw new InvalidCommand('Invalid scroll place');
      const more = goesOn(source);
      if (half !== undefined && !more) rolling.set(half, source);
      return execute({...source, wheel, more}).finally(() => rolling.delete(half));
    }
    if (type === 'computer.double_click') {
      if (!['left', undefined, null].includes(body.button)) throw new InvalidCommand('Unsupported button');
      const {x, y} = body;
      return execute({...source, ...((x != null || y != null) && {x:x?.absolute ?? x, y:y?.absolute ?? y}), command:'click', twice:true});
    }
    if (type === 'computer.ink' || type === 'computer.annotations.clear') {
      const picture = pictures.get(stamp), mark = desktopInk(body, picture);
      if (mark.text) mark.text = say(mark.text);
      return {interrupted:await rpc('skydive_ink', {stream_id, input_window:picture.input_window, ...mark}) !== true};
    }
    if (type === 'computer.label') {
      if (typeof body.text !== 'string' || !body.text.trim() || body.text.length > 8192) return {invalid:true};
      return {interrupted:await rpc('skydive_label', {stream_id, input_window:pictures.get(stamp).input_window, text:say(body.text), question:questionAt > -Infinity,
        ...(pictures.get(stamp).panes && pointer && {px:pointer.x, py:pointer.y})}) !== true};
    }
    const picture = pictures.get(stamp);
    if (type === 'computer.click' && (body.x != null || body.y != null)) {
      // Some peers name the place in the click itself.
      const {x, y, ...rest} = body;
      source = {...source, x:x?.absolute ?? x, y:y?.absolute ?? y};
      body = rest;
    }
    const decoded = placed && type === 'computer.move' ? {command:`move ${source.x},${source.y}`} : desktopCommand(body, pointer, picture);
    const result = await execute({...decoded, ...source}, undefined, drag ? 'move' : undefined);
    if (type === 'computer.click' && body.button === 'left' && !result.interrupted && !result.invalid)
      result.tap = {picture, stamp, revision:events.revision, origin:source.x === undefined ? pointer : {x:source.x, y:source.y}, at:Date.now()};
    return result;
  }
  async function dispatch(body, command_id, input_video_capture_ntp_ms, tap, place) {
    if (stopped) return {interrupted:true};
    const drag = gripped(place?.half);
    // It leaves its half. From now on it has the whole screen.
    if (drag && place?.half === undefined && ['computer.move', 'computer.release'].includes(body.type)) drag.half = undefined;
    const source = {command_id, input_video_capture_ntp_ms, grip:drag, ...place};
    const pointer = place?.placed ? {x:place.x, y:place.y} : cursor;
    // Relative sleep never changes the active picture or extends the hold
    // watchdog. Stop, steering and window changes abort the wait immediately.
    if (checks && (body.type === 'computer.sleep' || body.type === 'computer.wait')) {
      const ms = phonePause(body, monotonic);
      if (drag && ms >= timing.input.skydiveHoldMs) throw new InvalidCommand('Invalid sleep duration');
      if (ms && !await pause(ms, source.half)) return {interrupted:true};
      return tap && !tap.paused && tap.stamp === input_video_capture_ntp_ms && ms <= timing.input.doubleTapLimitMs
        ? {tap:{...tap, paused:true}} : {};
    }
    if (body.type === 'computer.sleep') {
      if (!Number.isSafeInteger(body.ms) || body.ms < 0 || body.ms >= timing.input.skydiveHoldMs)
        throw new InvalidCommand('Invalid sleep duration');
      if (drag && !pictures.has(input_video_capture_ntp_ms)) {
        events.interrupt();
        return {interrupted:true};
      }
      if (!await pause(body.ms)) return {interrupted:true};
      if (tap && !tap.paused && tap.stamp === input_video_capture_ntp_ms && body.ms <= timing.input.doubleTapLimitMs)
        return {tap:{...tap, paused:true}};
      return {};
    }
    // Keep the spent picture private to the second half of this gesture. Never
    // put it back in pictures, even when the peer inserts a short sleep.
    const left = foreground && body.type === 'computer.click' && body.button === 'left';
    const named = checks && (body.x != null || body.y != null);
    if (left && tap && tap.stamp === input_video_capture_ntp_ms && !named &&
        !(checks && (Date.now() - tap.at > timing.input.doubleTapLimitMs || tap.revision !== events.revision))) {
      const decoded = desktopCommand(body, pointer, frame);
      const age = Date.now() - tap.at;
      if (age < 0 || age > timing.input.doubleTapLimitMs) return {interrupted:true};
      const remaining = timing.input.doubleTapGapMs - age;
      if (remaining > 0 && !await pause(remaining, source.half)) return {interrupted:true};
      const elapsed = Date.now() - tap.at;
      if (elapsed < 0 || elapsed > timing.input.doubleTapLimitMs || tap.revision !== events.revision ||
          (!checks && tap.picture.input_window !== frame.input_window) || tap.origin.x !== pointer?.x || tap.origin.y !== pointer?.y || stopped) {
        // It was not made, so nothing may be built on it.
        if (checks && tap.revision === events.revision && !stopped) drop(source.half);
        return {interrupted:true};
      }
      return execute({...decoded, ...source}, undefined, undefined, tap.picture);
    }
    if (checks) {
      const result = await phone(body, source);
      if (ACTS.has(body.type) && !result.interrupted && !result.invalid && !result.noop) { pair.going ||= pair.asked; pair.asked = false; }
      return result;
    }
    // Dependent editing steps may share one observation, even across
    // batches. Never reuse it for a different gesture or a second insertion.
    const keyboard = drag ? undefined : editorKey(body, modifiers);
    const key = keyboard?.key;
    if (!keyboard && body.type !== 'computer.text' || edits.get(undefined)?.finished && body.type !== 'computer.release') edits.clear();
    const edit = edits.get(undefined);
    if (!pictures.has(input_video_capture_ntp_ms) && edit?.stamp !== input_video_capture_ntp_ms) {
      events.interrupt();
      return {interrupted:true};
    }
    if (keyboard?.held) {
      if (!keyboard.held.length) releaseModifiers();
      else {
        // Adding another modifier cannot extend the original deadline.
        modifierTimer ??= setTimeout(() => events.interrupt(), timing.input.skydiveHoldMs);
        modifiers = keyboard.held;
      }
      return {};
    }
    if (key) {
      // One guarded Delete consumes the whole selection. A repeated
      // erasure in this same edit has nothing left to remove. Do not send
      // another destructive key to a field that may no longer expose text.
      if (edit?.replacement === 'deleted' && (key === 'BackSpace' || key === 'Delete'))
        return {noop:true};
      const picture = pictures.get(input_video_capture_ntp_ms) ?? edit.picture;
      const started = events.revision;
      const result = await execute({...source, command:'key ' + key});
      if (started === events.revision && !result.interrupted) {
        const deleting = key === 'BackSpace' || key === 'Delete';
        const replacement = key === 'ctrl+a' ? 'selected'
          : deleting && edit?.replacement ? 'deleted' : undefined;
        // Clipboard and history actions can replace the whole editor.
        // Keep only the release of an outstanding modifier on that frame.
        const finished = ['ctrl+c','ctrl+x','ctrl+v','ctrl+z','ctrl+shift+z'].includes(key);
        edits.set(undefined, {stamp:input_video_capture_ntp_ms, picture, replacement, finished});
      }
      return result;
    }
    // Desktop drag presses the button now. Motion and release share the
    // same touch, even when all three refer to the original picture.
    if (body.type === 'computer.drag') {
      if (!cursor || drag || body.button !== 'left' || body.x !== undefined || body.y !== undefined)
        throw new InvalidCommand('Invalid drag start');
      // Begin the one gesture budget before DOWN crosses the device
      // boundary. Moves, fresh frames and sleeps cannot extend it.
      const grip = grab({gesture_id:command_id, input_window:frame.input_window, stamp:input_video_capture_ntp_ms});
      return execute({...source, grip}, undefined, 'down');
    }
    if (body.type === 'computer.release') {
      if (!drag || !cursor) return {interrupted:true};
      if (body.key != null || body.character != null || (body.button != null && body.button !== 'left') ||
          body.x != null || body.y != null) throw new InvalidCommand('Invalid pointer release');
      // Once UP is in flight, Android owns the deadline. Its watchdog
      // rejects an expired touch, but a delayed receipt cannot undo UP.
      clearTimeout(drag.timer);
      const result = await execute(source, undefined, 'up');
      letGo(drag);
      return result;
    }
    if (drag && body.type !== 'computer.move') throw new InvalidCommand('Expected drag motion or release');
    if (foreground && body.type === 'computer.hotkey' && body.name === 'spotlight')
      return execute({...source, command:'key spotlight'});
    if (body.type === 'computer.ink' || body.type === 'computer.annotations.clear') {
      if (!ink) throw new InvalidCommand('No ink surface');
      const picture = pictures.get(input_video_capture_ntp_ms);
      const shown = await rpc('skydive_ink', {stream_id, input_window:picture.input_window,
        ...desktopInk(body, picture)});
      return {interrupted:shown !== true};
    }
    if (body.type === 'computer.label') {
      // An annotation is output, never keyboard input or an approval.
      if (typeof body.text !== 'string' || !body.text.trim() || body.text.length > 8192)
        return {invalid:true};
      if (foreground) {
        const picture = pictures.get(input_video_capture_ntp_ms);
        const shown = await rpc('skydive_label', {stream_id, input_window:picture.input_window, text:body.text});
        return {interrupted:shown !== true};
      }
      if (!onLabel) return {invalid:true};
      onLabel(body.text);
      return {yielded:true};
    }
    if (body.type === 'computer.text') {
      if (typeof body.text !== 'string' || !body.text.length || body.text.length > 8192)
        throw new InvalidCommand('Invalid text');
      try { return await execute(source, body.text); }
      finally { edits.clear(); }
    }
    const decoded = desktopCommand(body, cursor, frame);
    if (decoded.noop) return decoded;
    if (left) {
      const picture = pictures.get(input_video_capture_ntp_ms);
      const revision = events.revision;
      const result = await execute({...decoded, ...source});
      if (!result.interrupted && revision === events.revision && Number.isSafeInteger(picture.input_window))
        result.tap = {picture, stamp:input_video_capture_ntp_ms, revision, origin:cursor, at:Date.now()};
      return result;
    }
    return execute({...decoded, ...source}, undefined, drag ? 'move' : undefined);
  }
  const events = commandEvents(async (...args) => {
    try { return await dispatch(...args); }
    catch (error) {
      if (!(error instanceof InvalidCommand)) throw error;
      // A decoded but inapplicable command never reached Android. Reject just
      // this command and any dependent input. Keep transport failures fatal.
      const {type, name} = args[0];
      const kind = ['computer.click','computer.press','computer.scroll','computer.hotkey','computer.move',
        'computer.drag','computer.release','computer.text','computer.wait','computer.sleep','computer.hold',
        'computer.inspect','computer.confirm','computer.double_click'].includes(type) ? type : 'other';
      const reason = kind === 'computer.scroll'
        ? (error.message === 'Invalid scroll distance' ? 'distance' : 'fields')
        : kind === 'computer.hotkey' && ['spotlight','copy','paste','select_all','back'].includes(name) ? name : '';
      if (!checks && !modifiers.length && type === 'computer.hold') {
        pictures.clear();
        inputEpoch++;
      }
      console.error('Skydive rejected command:', kind, reason);
      if (!checks || !harmless(type)) drop(args[4]?.half);
      return {invalid:true};
    }
  }, stop, cleanVoiceStop => {
    // The phone may still be waiting for the screen to settle before it presses.
    if (checks && asked && !stopped) void rpc('skydive_interrupt', {stream_id}).catch(() => {});
    if (!checks && modifiers.length && pictures.size) {
      pictures.clear();
      inputEpoch++;
    }
    releaseModifiers();
    wake();
    edits.clear();
    // Home keeps the pointer visible between voice turns. Retain only its
    // settled position. A new input window still resets it before use.
    // The phone compares each place with the picture. There the pointer stays where it is, and the keys where the last press was,
    // also when a finger is called off.
    if (!checks && (!cleanVoiceStop || !showCursor || acting.size || grips.size || !Number.isSafeInteger(frame?.input_window)))
      { cursor = pressed = undefined; forgotten++; }
    if (grips.size) {
      inputEpoch++;
      if (!checks) pictures.clear();
      grips.forEach(giveUp);
    }
  }, liveVoice ? () => {
    if (checks) return;
    // The next spoken instruction needs its own post-stop observation.
    pictures.clear();
    inputEpoch++;
    resample = true;
  } : undefined, () => grips.size || checks && dragging() ? 'held' : modifiers.length ? 'editing' : undefined, checks, {
    note,
    plan,
    now:monotonic,
    // It takes a moment to hear of a step that was not done. And whoever still goes by the picture which that step went by
    // has not looked at the screen since. So there is a new one for whoever tries again.
    heard:({told, seen:old}, {at, seen}) => at - told >= LOOK_MS && (!(seen <= old) || lastStamp <= old) || at - told >= BLIND_MS,
    refused:() => {
      if (stopped || monotonic() - lookedAt < ASK_MS) return;
      lookedAt = monotonic();
      void rpc('skydive_look', {stream_id}).catch(() => {});
    },
    missed:half => { for (const grip of grips) if (half === undefined || (grip.half ?? half) === half) giveUp(grip); },
    withdraw:() => { if (confirming) void rpc('skydive_confirm', {stream_id, cancel:true}).catch(() => {}); },
    // Nobody reads and answers a question this fast. Hanging up now would cut the user off.
    mayHangUp:() => !(monotonic() - questionAt < timing.input.answerMs),
  });
  async function receive(event, report, skip = false) {
    active();
    const steps = event?.type === 'computer.commands';
    if (steps) {
      // What was on its way when the user touched the phone does not count.
      if (Array.isArray(event.updates) && event.updates.some(update => pictures.has(update?.input_video_capture_ntp_ms))) pair.heardAt = Date.now();
      pair.open++;
    }
    try { return await events.receive(event, report, skip); }
    catch (error) { return fail(error); }
    finally { if (steps) { pair.open--; brief(); } }
  }
  function redirect({forgetPictures = false} = {}) {
    active();
    pair.going = false;
    if (forgetPictures) { pictures.clear(); pair.heardAt = -Infinity; }
    events.interrupt();
    // The user moved something, or the picture has a new shape. The old place means nothing now.
    if (forgetPictures && checks) { cursor = pressed = undefined; forgotten++; }
  }
  // Service status is display-only. Use the last eligible picture unless
  // the update names one, and let Android recheck the focused window.
  async function announce(text, stamp = lastStamp) {
    if (!foreground || stopped || !pictures.has(stamp) || events.paused) return;
    const picture = pictures.get(stamp);
    await rpc('skydive_label', {stream_id, input_window:picture.input_window, text});
  }
  function audio() { active(); return rpc('skydive_audio', {stream_id}); }
  return {next, audio, announce, requestKeyFrame, execute:input => execute(input), receive, redirect, minds:events.minds, stop};
}
