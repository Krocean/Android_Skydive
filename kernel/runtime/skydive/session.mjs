// Typed, fresh-session subset of SkydiveTransceiver. No account, network,
// history, microphone or device access here. A session ID binds two replies
// from the same peer. It does not authenticate the signaling service.
import {randomUUID} from 'node:crypto';
import timing from './timing.json' with {type:'json'};

export const channelOptions = Object.freeze({negotiated:true, id:0});

function identifier(value, kind) {
  if (typeof value !== 'string' || !value.trim() || value.length > 256) throw Error('Invalid Skydive ' + kind + ' ID');
  return value;
}

export function offerBody({type, sdp}) {
  if (type !== 'offer' || typeof sdp !== 'string' || !sdp) throw Error('Invalid Skydive offer');
  // Local peers see this offer. For authenticated calls the kernel takes
  // only the SDP and constructs its own session.
  // TODO: Match ANDROID when SkydiveSignaling retires PROTOTYPE_PLATFORM.
  return {session:{type:'skydive', computer:{platform:'macos'}},
    transport:{type:'webrtc', dcid:channelOptions.id, sdp}};
}

function validate(instruction) {
  if (typeof instruction !== 'string' || !instruction.trim() || instruction.length > 8192)
    throw Error('A typed Skydive instruction is required');
}

// A startup error can contain arbitrary text, including the offer. Report
// only recognized categories and names of fields this client constructs.
function serviceError(event, beforeCreation) {
  const {code, type, message} = event.error ?? event;
  const reason = [code, message, event.error].filter(v => typeof v === 'string').join(' ').toLowerCase();
  const terms = reason.split(/[^a-z]+/);
  const categories = [
    'access','denied','forbidden','unauthorized','entitlement','authentication','quota','limit',
    'platform','macos','android','keyboard','keys','drawing','previews','reasoning','extensions',
    'timing','monotonic','freshness','model','context','input','audio','video','transport','computer',
    'session','unsupported','invalid','missing','required','unknown','expected','allowed','unavailable',
    'command','status','result','results','interrupted','cancelled','failed','code','timestamp','error','value',
  ].filter(name => terms.includes(name));
  const error = Error('Skydive service error' + (categories.length ? ' (' + categories.join(',') + ')' : ''));
  // A message can mention an unrelated limit, such as the input size.
  if ([code, type].some(id => ['rate_limit_exceeded','usage_limit_reached','insufficient_quota'].includes(id))) {
    error.code = 'SKYDIVE_LIMIT';
    return error;
  }
  // Only a refusal before session.created guarantees that neither text
  // nor a frame could have reached the peer.
  if (beforeCreation && categories.includes('platform')) error.code = 'SKYDIVE_PLATFORM';
  else if (beforeCreation && /\b(entitlement|forbidden|not entitled|access denied|permission denied|no access|not have access|(?:don|doesn) t have access|skydive access required|skydive (is )?not enabled)\b/.test(terms.join(' ')))
    error.code = 'SKYDIVE_ACCESS';
  // The offer itself was turned down. A plainer one may still be welcome.
  else if (beforeCreation) error.code = 'SKYDIVE_OFFER';
  return error;
}

// Names the service gives its errors and events. Its texts can quote what was typed or shown, so they are never kept.
const plainName = value => typeof value === 'string' && /^[a-z0-9_.]{1,48}$/.test(value) ? value : 'unnamed';
const MISHAPS = 12;
// An error this soon after a remark is about the remark.
const REMARK_MS = 4000;

export function typedSession({instruction, voice = false, send, ready, close, commands, redirect, linkChanged, onStage, onLabel, clock,
  pace = {}, note, look, minds}) {
  if (!voice) validate(instruction);
  else if (instruction !== undefined) throw Error('Voice requires an empty initial instruction');
  let id, receipt, active = false, ended = false, disconnected = false;
  // Each result has its own client event ID. Its acknowledgement
  // must never satisfy a text submission, even while steering.
  const results = new Set();
  function sendResult(body) {
    const event_id = randomUUID();
    results.add(event_id);
    // Keep every outstanding receipt up to the command session limit. A call goes on without the oldest.
    if (results.size > 65536) {
      if (!voice) throw Error('Command session limit reached');
      results.delete(results.values().next().value);
    }
    send({...body, event_id});
  }
  // A voice call is worth more than a message in it. An error there turns down one message or drops what
  // was planned, and the service goes on. Most of what this phone does not know needs no answer.
  const forgiving = () => voice && active;
  let mishaps = 0;
  function mishap(event) {
    const {code, type} = event.error ?? event;
    const name = plainName(code ?? type);
    note?.('error ' + name);
    const error = serviceError(event, false);
    if (error.code || name === 'session_expired' || name === 'invalid_session' || ++mishaps >= MISHAPS) throw error;
    if (Date.now() - remarkAt < REMARK_MS) {
      remarkAt = -Infinity;
      hushed = true;
      return note?.('remark refused');
    }
    // The offer promised this phone's clock on every result. If that is what the service minds, go on without. But an answer that
    // has just overtaken another one is the likelier reason.
    if (!minds?.() && clock && (name === 'invalid_event' || /timestamp|invalid|value/.test(error.message))) clock = undefined;
    redirect();
    look?.();
  }
  // The service turns down messages that follow each other too closely, and ones with too many results.
  // The first result leaves at once. Those that come right after it share the next message.
  const {resultGapMs = 0, resultsAtOnce = 1} = pace;
  const outbox = [];
  let sentAt = -Infinity, later;
  function flush(now = false) {
    while (outbox.length && (now || !later)) {
      const wait = Math.min(resultGapMs, sentAt + resultGapMs - Date.now());
      if (wait > 0 && !now) {
        later = setTimeout(() => { later = undefined; if (!ended) flush(); }, wait);
        later.unref();
        return;
      }
      sentAt = Date.now();
      sendResult({type:'computer.command.results', held_modifiers:[], results:outbox.splice(0, resultsAtOnce)});
    }
  }
  function deadline(reason = 'Skydive input handshake timed out') {
    const timer = setTimeout(() => {
      stop();
      close(Object.assign(Error(reason), {code:disconnected ? 'SKYDIVE_LINK' : 'SKYDIVE_TIMEOUT'}));
    }, timing.transport.skydiveHandshakeMs);
    timer.unref();
    return timer;
  }
  let timeout = deadline(), reconnect;

  // ICE may recover on this very same peer. Never renegotiate or replay
  // an instruction, especially when its delivery is still uncertain.
  function connection(state) {
    if (ended) return;
    if (state === 'connected' && disconnected) {
      clearTimeout(timeout);
      disconnected = false;
      reconnect.resolve();
      reconnect = undefined;
      linkChanged(true);
    } else if (state === 'disconnected' && active && !receipt) {
      if (disconnected) return;
      disconnected = true;
      reconnect = Promise.withResolvers();
      timeout = deadline('Skydive peer disconnected');
      linkChanged(false);
    } else if (['failed','disconnected','closed'].includes(state)) {
      stop();
      close(Object.assign(Error('Skydive peer ' + state), {code:'SKYDIVE_LINK'}));
    }
  }

  function submit(text, completion) {
    const event_id = randomUUID(), submission_id = randomUUID();
    receipt = {event_id, submission_id, completion};
    send({type:'input.text.append', source:'typed', text, event_id, submission_id});
  }
  // A word from the phone itself, for the model alone. Nothing is dropped for it and nobody waits for its receipt.
  // A service that does not take it says so once and gets no more. It goes at once or not at all: a step may begin
  // a moment later, and what came of the steps before comes first.
  let remarkAt = -Infinity, hushed = false;
  function remark(text) {
    const now = Date.now();
    if (hushed || ended || disconnected || receipt || !forgiving() || outbox.length || sentAt + resultGapMs > now) return false;
    validate(text);
    sentAt = remarkAt = now;
    send({type:'input.text.append', source:'typed', text, event_id:randomUUID(), submission_id:randomUUID()});
    return true;
  }
  // One outstanding submission. Never replay text after a missing receipt.
  async function append(text) {
    if (ended || !active) throw Error('No active Skydive session');
    // A follow-up taken off the kernel queue has not been sent yet. Wait
    // through the existing bounded ICE recovery, never resend after submit.
    if (reconnect) await reconnect.promise;
    if (ended || disconnected) throw Error('Skydive peer disconnected');
    if (receipt) throw Error('Skydive input already pending');
    validate(text);
    redirect();
    timeout = deadline();
    const completion = Promise.withResolvers();
    try { submit(text, completion); }
    catch {
      stop();
      close(Error('Could not send Skydive instruction'));
    }
    return completion.promise;
  }
  function answer(body) {
    const {session, transport} = body ?? {};
    if (ended || id || transport?.type !== 'webrtc' || typeof transport.sdp !== 'string' ||
        !transport.sdp.trim() || (transport.dcid !== undefined && transport.dcid !== channelOptions.id))
      throw Error('Invalid Skydive answer');
    id = identifier(session?.id, 'session');
    return {type:'answer', sdp:transport.sdp};
  }
  function stop() {
    clearTimeout(timeout);
    clearTimeout(later);
    outbox.length = 0;
    ended = true;
    reconnect?.resolve();
    results.clear();
    receipt?.completion?.reject(Error('Skydive ended before input receipt'));
    instruction = receipt = undefined;
  }
  function disconnect() {
    const notify = !ended && (active || receipt !== undefined);
    stop();
    // The display must still be released if the channel has already failed.
    if (notify) {
      try { send({type:'session.close', event_id:randomUUID()}); } catch {}
    }
  }
  async function receive(data) {
    if (ended) return;
    try {
      if (typeof data !== 'string' || Buffer.byteLength(data) > (forgiving() ? 262144 : 65536)) {
        if (forgiving()) return note?.('size');
        throw Error('Invalid Skydive event');
      }
      let event;
      try { event = JSON.parse(data); } catch {
        if (forgiving()) return note?.('json');
        throw Error('Invalid Skydive JSON');
      }
      if (event?.type === 'error') {
        if (forgiving()) return mishap(event);
        throw serviceError(event, !active && !receipt);
      }
      if (forgiving() && ['closed','session.closed'].includes(event?.type)) {
        note?.('closed ' + plainName(event.reason));
        stop();
        close(event.reason === 'hangup' ? undefined : Object.assign(Error('Skydive closed the session'), {code:'SKYDIVE_CLOSED'}));
        return;
      }
      if (event?.type === 'closed') {
        if (!active || event.reason !== 'server_closed') throw Error('Unexpected Skydive closure');
        stop();
        close();
        return;
      }
      if (!id) throw Error('Skydive answer required');
      if (event?.type === 'session.created') {
        if (forgiving()) return;
        if (active || receipt || event.session?.id !== id) throw Error('Skydive session mismatch');
        if (voice) {
          clearTimeout(timeout);
          active = true;
          ready();
          return;
        }
        submit(instruction);
        instruction = undefined;
        return;
      }
      if (event?.type === 'input.accepted') {
        if (active && event.delivery === 'inference_transport' && event.submission_id == null &&
            results.delete(event.client_event_id)) {
          onStage?.('resultReceipt');
          return;
        }
        if (voice && active && !receipt && event.delivery === 'inference_transport') return;
        if (!receipt || event.delivery !== 'inference_transport' ||
            event.client_event_id !== receipt.event_id ||
            (event.submission_id !== undefined && event.submission_id !== receipt.submission_id)) {
          onStage?.(event.delivery !== 'inference_transport' ? 'otherDelivery'
            : results.has(event.client_event_id) ? 'resultWithSubmission'
            : receipt ? 'mismatchedReceipt' : 'unmatchedReceipt');
          if (forgiving()) return;
          throw Error('Invalid Skydive input receipt');
        }
        receipt.completion?.resolve();
        receipt = undefined;
        clearTimeout(timeout);
        if (!active) {
          active = true;
          ready();
        }
        return;
      }
      if (!active)
        throw Error('Skydive instruction not accepted');
      if (event?.type === 'telemetry.frame') return;
      if (event?.type === 'computer.label.updated') {
        const label = event.label?.text ?? event.label ?? event.text;
        if (!receipt && !disconnected && typeof label === 'string' && label.trim() && label.length <= 8192)
          await onLabel?.(label, event.input_video_capture_ntp_ms);
        return;
      }
      if (event?.type === 'tool.call') {
        if (forgiving() && !(typeof event.call_id === 'string' && event.call_id.trim())) return note?.('call');
        // Like the Mac client, declare no local tools. Only the parent Codex turn owns MCP.
        sendResult({type:'tool.result.submit', call_id:identifier(event.call_id, 'call'),
          status:'failed', output:'Tool not declared by Skydive.'});
        return;
      }
      if (!['computer.commands','computer.safety.started','computer.safety.finished'].includes(event?.type)) {
        // Memory, transcripts, usage and whatever comes next. None of it asks for a touch.
        if (forgiving()) return note?.('event ' + plainName(event?.type));
        throw Error('Unsupported Skydive event');
      }
      await commands(event, (result, terminal) => {
        if (ended) return;
        if (result.status === 'skipped') onStage?.('skipped');
        if (result.status === 'succeeded') mishaps = 0;
        // Microseconds of the clock that is in the pictures, so the service can tell which of them show the result.
        outbox.push(clock ? {...result, timestamp:Math.round(clock() * 1000)} : result);
        flush(terminal);
        if (terminal) {
          disconnect();
          close();
        }
      }, Boolean(receipt) || disconnected);
    } catch (error) {
      stop();
      throw error;
    }
  }
  return {answer, receive, stop, disconnect, append, remark, connection};
}
