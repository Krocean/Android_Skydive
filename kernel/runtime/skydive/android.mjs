// Android end of a live computer-use session. The transport owns delivery and may
// request one frame while executing a command. Never replay an input.
import {InvalidCommand, commandEvents, desktopCommand, desktopInk, editorKey} from './commands.mjs';
import {harmless, phoneKey, phonePause, phoneQuestion, phoneScroll, phoneWords} from './phone.mjs';
import timers from 'node:timers/promises';
import timing from './timing.json' with {type:'json'};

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

export async function openSkydive(app, call, signal, task, onFailure, retainDisplay = false, onLabel, note) {
  if (typeof app !== 'string' || !app.trim()) throw Error('App required');
  const {sessionId, threadId} = skydiveTask(task);
  const rpc = (method, params) => call('cua.call', {method, params:{...params, app}}, sessionId, threadId);
  let stopped, reading = false, acting = false, asked = false, cursor, frame, stream_id, showCursor, foreground, wheel;
  let drag, edit, sleeping, modifierTimer, modifiers = [];
  let liveVoice = false, ink = false;
  // The phone can compare a command with the picture it was based on. Then a
  // batch can go on after its own input, and the phone refuses what no longer fits.
  let checks = false;
  let questionAt = -Infinity, confirming = false;
  let sequence = -1, refresh, inputEpoch = 0, lastStamp = -1, resample = false;
  const pictures = new Map();
  function endDrag() {
    if (!drag) return;
    clearTimeout(drag.timer);
    drag = undefined;
  }
  function releaseModifiers() {
    clearTimeout(modifierTimer);
    modifierTimer = undefined;
    modifiers = [];
  }
  function stop(completed = false) {
    releaseModifiers();
    sleeping?.abort();
    endDrag();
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
      frame = {frame_id:id, deviceFrame:frame_id, width, height, input_window:image.input_window};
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
        if (pictures.size > (checks ? 300 : 64)) {
          const keys = pictures.keys();
          const oldest = keys.next().value;
          pictures.delete(oldest === drag?.stamp ? keys.next().value : oldest);
        }
      }
      return video ? image : {...image,frame_id:id};
    } catch (error) { return fail(error); }
    finally { reading = false; }
  }
  async function execute({command_id, frame_id, command, x, y, wheel:turn, twice, input_video_capture_ntp_ms: capture}, typedText, phase, tapPicture) {
    active();
    if (acting) throw Error('A command is already pending');
    const picture = capture === undefined ? frame : tapPicture ?? pictures.get(capture) ??
      (edit?.stamp === capture ? edit.picture : undefined);
    if (!picture || (capture === undefined && picture.frame_id !== frame_id)) throw Error('Stale picture');
    frame_id = picture.frame_id;
    if (!Number.isSafeInteger(command_id) || command_id <= sequence) throw Error('Out-of-order command');
    const origin = x === undefined && y === undefined ? cursor ??
      (turn || (typeof command === 'string' && command.startsWith('scroll')) ?
        {x:Math.floor(frame.width/2), y:Math.floor(frame.height/2)} : undefined) : point(x, y, frame);
    // A structured text command is one insertion, even across newlines.
    // Keep it out of the line-oriented local viewer's command parser.
    const op = turn ? {method:'skydive_scroll', params:{...origin, ...turn}}
      : phase && phase !== 'move' ? {cursor:origin} : typedText === undefined
      ? action(command, origin, frame, wheel) : {method:'type_text', params:{text:typedText}};
    if (phase) {
      op.method = 'drag';
      op.params = {...op.cursor, gesture_id:drag.gesture_id, phase};
    }
    const started = events.revision;
    sequence = command_id;
    acting = true;
    try {
      if (op.method || (showCursor && op.cursor)) {
        const params = {...(op.method ? op.params : op.cursor), stream_id};
        if (checks) {
          params.picture = capture;
          if (tapPicture) params.again = true;
          if (twice) params.twice = true;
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
        asked = true;
        const accepted = await rpc(op.method ?? 'skydive_cursor', params).finally(() => { asked = false; });
        // Nothing to do with an old picture. The phone has no such key, or the
        // field did not take the text. What follows would build on it.
        if (accepted === 'failed') {
          events.interrupt();
          return {type:'command_result', command_id, frame_id, invalid:true};
        }
        if (accepted === false) {
          if (!checks) pictures.clear();
          events.interrupt();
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
      if (started !== events.revision && phase && phase !== 'up') return {interrupted:true};
      if (started === events.revision) cursor = op.cursor ?? origin;
      return {type:'command_result', command_id, frame_id, cursor};
    } catch (error) { return fail(error); }
    finally { acting = false; }
  }
  /** Words on their way to the user. */
  function say(raw) {
    const {text, question} = phoneWords(raw);
    questionAt = question ? Date.now() : -Infinity;
    return text.trim() ? text : raw;
  }
  async function pause(ms) {
    sleeping = new AbortController();
    const {signal} = sleeping;
    try { await timers.setTimeout(ms, undefined, {signal}); }
    catch (error) { if (!signal.aborted) throw error; }
    finally { sleeping = undefined; }
    return !signal.aborted;
  }
  // Desktop commands on a phone that checks them. Every branch is one RPC.
  async function phone(body, source) {
    const {type} = body;
    if (type === 'computer.confirm') {
      // Only a finger on the screen can say yes. No answer, a cancel and the end of the call are all a no.
      confirming = true;
      const allowed = await rpc('skydive_confirm', {stream_id, text:phoneQuestion(body)})
        .finally(() => { confirming = false; }) === true;
      if (!allowed) events.interrupt();
      return allowed ? {} : {invalid:true, code:'execution_failed'};
    }
    const stamp = source.input_video_capture_ntp_ms ?? (harmless(type) ? lastStamp : undefined);
    if (!pictures.has(stamp)) {
      events.interrupt();
      return {interrupted:true};
    }
    const keyboard = drag ? undefined : phoneKey(body, modifiers);
    if (keyboard?.held) {
      if (!keyboard.held.length) releaseModifiers();
      else {
        modifierTimer ??= setTimeout(() => events.interrupt(), timing.input.skydiveHoldMs);
        modifiers = keyboard.held;
      }
      return {};
    }
    if (keyboard?.text !== undefined || (type === 'computer.text' && !drag)) {
      const text = keyboard?.text ?? body.text;
      if (typeof text !== 'string' || !text.length || text.length > 8192) throw new InvalidCommand('Invalid text');
      try { return await execute(source, text); }
      finally { edit = undefined; }
    }
    if (keyboard?.key) {
      const {key} = keyboard;
      const deleting = key === 'backspace' || key === 'delete';
      if (edit?.replacement === 'deleted' && deleting) return {noop:true};
      const result = await execute({...source, command:'key ' + key});
      if (!result.interrupted && !result.invalid) {
        const replacement = key === 'ctrl+a' ? 'selected' : deleting && edit?.replacement ? 'deleted' : undefined;
        edit = replacement && {replacement};
      }
      return result;
    }
    edit = undefined;
    if (type === 'computer.drag' || (type === 'computer.hold' && body.button)) {
      if (!cursor || drag || (body.button ?? 'left') !== 'left') throw new InvalidCommand('Invalid drag start');
      const timer = setTimeout(() => events.interrupt(), timing.input.skydiveHoldMs);
      drag = {gesture_id:source.command_id, input_window:pictures.get(stamp).input_window, stamp, timer};
      return execute(source, undefined, 'down');
    }
    if (type === 'computer.release') {
      if (!drag) return {}; // Nothing is held, so everything is released.
      clearTimeout(drag.timer);
      const result = await execute(source, undefined, 'up');
      endDrag();
      return result;
    }
    if (drag && type !== 'computer.move') throw new InvalidCommand('Expected drag motion or release');
    if (type === 'computer.scroll') {
      const wheel = phoneScroll(body);
      return wheel ? execute({...source, wheel}) : {noop:true};
    }
    if (type === 'computer.double_click') {
      if (!['left', undefined, null].includes(body.button)) throw new InvalidCommand('Unsupported button');
      return execute({...source, command:'click', twice:true});
    }
    if (type === 'computer.ink' || type === 'computer.annotations.clear') {
      const picture = pictures.get(stamp), mark = desktopInk(body, picture);
      if (mark.text) mark.text = say(mark.text);
      return {interrupted:await rpc('skydive_ink', {stream_id, input_window:picture.input_window, ...mark}) !== true};
    }
    if (type === 'computer.label') {
      if (typeof body.text !== 'string' || !body.text.trim() || body.text.length > 8192) return {invalid:true};
      return {interrupted:await rpc('skydive_label', {stream_id, input_window:pictures.get(stamp).input_window, text:say(body.text), question:questionAt > -Infinity}) !== true};
    }
    const picture = pictures.get(stamp);
    if (type === 'computer.click' && (body.x != null || body.y != null)) {
      // Some peers name the place in the click itself.
      const {x, y, ...rest} = body;
      source = {...source, x:x?.absolute ?? x, y:y?.absolute ?? y};
      body = rest;
    }
    const result = await execute({...desktopCommand(body, cursor, picture), ...source}, undefined, drag ? 'move' : undefined);
    if (type === 'computer.click' && body.button === 'left' && !result.interrupted && !result.invalid)
      result.tap = {picture, stamp, revision:events.revision, origin:cursor, at:Date.now()};
    return result;
  }
  async function dispatch(body, command_id, input_video_capture_ntp_ms, tap) {
    if (stopped) return {interrupted:true};
    const source = {command_id, input_video_capture_ntp_ms};
    // Relative sleep never changes the active picture or extends the hold
    // watchdog. Stop, steering and window changes abort the wait immediately.
    if (checks && (body.type === 'computer.sleep' || body.type === 'computer.wait')) {
      const ms = phonePause(body, monotonic);
      if (drag && ms >= timing.input.skydiveHoldMs) throw new InvalidCommand('Invalid sleep duration');
      if (ms && !await pause(ms)) return {interrupted:true};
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
    if (left && tap?.stamp === input_video_capture_ntp_ms &&
        !(checks && Date.now() - tap.at > timing.input.doubleTapLimitMs)) {
      const decoded = desktopCommand(body, cursor, frame);
      const age = Date.now() - tap.at;
      if (age < 0 || age > timing.input.doubleTapLimitMs) return {interrupted:true};
      const remaining = timing.input.doubleTapGapMs - age;
      if (remaining > 0 && !await pause(remaining)) return {interrupted:true};
      const elapsed = Date.now() - tap.at;
      if (elapsed < 0 || elapsed > timing.input.doubleTapLimitMs || tap.revision !== events.revision ||
          (!checks && tap.picture.input_window !== frame.input_window) || tap.origin !== cursor || stopped)
        return {interrupted:true};
      return execute({...decoded, ...source}, undefined, undefined, tap.picture);
    }
    if (checks) return phone(body, source);
    // Dependent editing steps may share one observation, even across
    // batches. Never reuse it for a different gesture or a second insertion.
    const keyboard = drag ? undefined : editorKey(body, modifiers);
    const key = keyboard?.key;
    if (!keyboard && body.type !== 'computer.text') edit = undefined;
    if (edit?.finished && body.type !== 'computer.release') edit = undefined;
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
        edit = {stamp:input_video_capture_ntp_ms, picture, replacement, finished};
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
      const timer = setTimeout(() => events.interrupt(), timing.input.skydiveHoldMs);
      drag = {gesture_id:command_id, input_window:frame.input_window, stamp:input_video_capture_ntp_ms,
        timer};
      return execute(source, undefined, 'down');
    }
    if (body.type === 'computer.release') {
      if (!drag || !cursor) return {interrupted:true};
      if (body.key != null || body.character != null || (body.button != null && body.button !== 'left') ||
          body.x != null || body.y != null) throw new InvalidCommand('Invalid pointer release');
      // Once UP is in flight, Android owns the deadline. Its watchdog
      // rejects an expired touch, but a delayed receipt cannot undo UP.
      clearTimeout(drag.timer);
      const result = await execute(source, undefined, 'up');
      endDrag();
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
      finally { edit = undefined; }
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
      if (!checks || !harmless(type)) events.interrupt();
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
    sleeping?.abort();
    edit = undefined;
    // Home keeps the pointer visible between voice turns. Retain only its
    // settled position. A new input window still resets it before use.
    if (checks ? drag : !cleanVoiceStop || !showCursor || acting || drag || !Number.isSafeInteger(frame?.input_window))
      cursor = undefined;
    if (drag) {
      const {gesture_id, input_window} = drag;
      endDrag();
      inputEpoch++;
      if (!checks) pictures.clear();
      // Cancellation never needs a fresh target. The stream and gesture
      // ids prevent a late cancel from lifting a subsequent touch.
      if (!stopped) void rpc('drag', {stream_id, gesture_id, input_window, phase:'cancel'})
        .catch(error => { if (!stopped) { onFailure?.(error); void stop().catch(() => {}); } });
    }
  }, liveVoice ? () => {
    if (checks) return;
    // The next spoken instruction needs its own post-stop observation.
    pictures.clear();
    inputEpoch++;
    resample = true;
  } : undefined, () => drag ? 'held' : modifiers.length ? 'editing' : undefined, checks, {
    note,
    blocked:() => { void rpc('skydive_blocked', {stream_id}).catch(() => {}); },
    withdraw:() => { if (confirming) void rpc('skydive_confirm', {stream_id, cancel:true}).catch(() => {}); },
    // Nobody reads and answers a question this fast. Hanging up now would cut the user off.
    mayHangUp:() => !(Date.now() - questionAt < timing.input.answerMs),
  });
  async function receive(event, report, skip = false) {
    active();
    try { return await events.receive(event, report, skip); }
    catch (error) { return fail(error); }
  }
  function redirect({forgetPictures = false} = {}) {
    active();
    if (forgetPictures) pictures.clear();
    events.interrupt();
    // The user moved something, or the picture has a new shape. The old place means nothing now.
    if (forgetPictures && checks) cursor = undefined;
  }
  // Service status is display-only. Use the last eligible picture unless
  // the update names one, and let Android recheck the focused window.
  async function announce(text, stamp = lastStamp) {
    if (!foreground || stopped || !pictures.has(stamp) || events.paused) return;
    const picture = pictures.get(stamp);
    await rpc('skydive_label', {stream_id, input_window:picture.input_window, text});
  }
  function audio() { active(); return rpc('skydive_audio', {stream_id}); }
  return {next, audio, announce, requestKeyFrame, execute:input => execute(input), receive, redirect, stop};
}
