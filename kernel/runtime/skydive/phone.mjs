// The model works a phone with the desktop keys it knows. This file says what
// each of them means here. A key with no honest counterpart is refused.
import {InvalidCommand} from './commands.mjs';

const phoneModifiers = new Map([
  ['shift','shift'], ['alt','option'], ['option','option'], ['ctrl','ctrl'], ['control','ctrl'],
  ['cmd','cmd'], ['command','cmd'], ['meta','cmd'], ['super','cmd'], ['win','cmd'], ['fn','fn'],
]);
const phoneModifier = key => phoneModifiers.get(String(key).toLowerCase().replace(/^(left|right)_?|_?(left|right)$/, ''));

const keyNames = new Map([
  ['return','enter'], ['enter','enter'], ['kp_enter','enter'], ['numpad_enter','enter'],
  ['esc','escape'], ['escape','escape'], ['back','escape'], ['browser_back','escape'], ['browserback','escape'],
  ['backspace','backspace'], ['delete','backspace'], ['forward_delete','delete'], ['forwarddelete','delete'], ['del','delete'],
  ['space','space'], ['spacebar','space'], ['tab','tab'], ['home','home'], ['end','end'],
  ['pageup','page_up'], ['page_up','page_up'], ['pagedown','page_down'], ['page_down','page_down'],
  ...['left','right','up','down'].flatMap(way => [way, 'arrow_' + way, 'arrow' + way, way + '_arrow'].map(name => [name, way])),
]);
const keySymbols = new Map(Object.entries({
  minus:'-', hyphen:'-', equal:'=', equals:'=', plus:'+', comma:',', period:'.', dot:'.', slash:'/', backslash:'\\',
  semicolon:';', colon:':', quote:"'", apostrophe:"'", grave:'`', backtick:'`', underscore:'_', at:'@', hash:'#',
  asterisk:'*', bracket_left:'[', bracketleft:'[', left_bracket:'[', bracket_right:']', bracketright:']', right_bracket:']',
}));
const shiftedKeys = Object.fromEntries([..."1234567890-=[]\\;',./`"].map((key, i) => [key, '!@#$%^&*()_+{}|:"<>?~'[i]]));

// Named system shortcuts, and the chords that open the same thing on a Mac.
const phoneHotkeys = new Map([
  ['spotlight','spotlight'], ['launchpad','spotlight'], ['show_desktop','launcher'], ['mission_control','recents'],
  ['app_expose','recents'], ['app_switcher','recents'], ['home','launcher'], ['back','back'],
  ['notification_center','notifications'], ['control_center','quick_settings'], ['select_all','ctrl+a'], ['undo','ctrl+z'], ['redo','ctrl+shift+z'],
  ['copy','ctrl+c'], ['cut','ctrl+x'], ['paste','ctrl+v'],
]);
const phoneSystem = new Map([
  ['cmd+space','spotlight'], ['cmd+h','launcher'], ['cmd+m','launcher'], ['cmd+tab','recents'],
  ['cmd+[','back'], ['cmd+l','address'], ['option+left','back'], ['ctrl+up','recents'], ['ctrl+down','recents'],
  ['f3','recents'], ['f4','spotlight'], ['f11','launcher'],
]);

function splitChord(raw) {
  // "ctrl++" and a lone "+" both end in the plus key itself.
  const at = raw.length > 1 ? raw.lastIndexOf('+', raw.length - 2) : -1;
  return [at < 0 ? [] : raw.slice(0, at).split('+'), raw.slice(at + 1)];
}

function phoneChord(raw, held) {
  const [before, last] = splitChord(raw);
  const mods = new Set(held);
  for (const part of before) {
    const mod = phoneModifier(part);
    if (!mod) throw new InvalidCommand('Unsupported keyboard chord');
    mods.add(mod);
  }
  const lower = last.toLowerCase();
  const name = keyNames.get(lower);
  const character = keySymbols.get(lower) ?? ([...last].length === 1 ? last : undefined);
  const key = name ?? character?.toLowerCase() ?? lower;
  mods.delete('fn');
  // Alt+Left is Back when written as one key, as it always was here. A held
  // Option with an arrow moves by words.
  const spelled = [...mods].join('+') + (mods.size ? '+' : '') + key;
  if (phoneSystem.has(spelled) && !(spelled === 'option+left' && raw.toLowerCase() !== 'alt+left')) return {key:phoneSystem.get(spelled)};
  const shift = mods.delete('shift'), ctrl = mods.delete('ctrl'), cmd = mods.delete('cmd'), option = mods.delete('option');
  if (ctrl + cmd + option > 1) throw new InvalidCommand('Unsupported keyboard chord');
  const wide = shift ? 'shift+' : '';
  if (ctrl || cmd) {
    if (key === 'z') return {key:'ctrl+' + wide + 'z'};
    if (key === 'y' && !shift) return {key:'ctrl+shift+z'};
    if (/^[acxv]$/.test(key) && !shift) return {key:'ctrl+' + key};
    if (cmd && ['left','right','up','down'].includes(name)) {
      const edge = name === 'left' || name === 'up' ? 'home' : 'end';
      return {key:(name === 'up' || name === 'down' ? 'ctrl+' : '') + wide + edge};
    }
    if (ctrl && ['left','right','home','end'].includes(name)) return {key:'ctrl+' + wide + name};
    if (cmd && name === 'enter') return {key:'enter'};
    throw new InvalidCommand('Unsupported keyboard chord');
  }
  if (option) {
    if (name === 'left' || name === 'right') return {key:'ctrl+' + wide + name};
    if (name === 'enter') return {key:'newline'};
    throw new InvalidCommand('Unsupported keyboard chord');
  }
  if (name === 'escape') return {key:'back'};
  if (name === 'enter') return {key:shift ? 'newline' : 'enter'};
  if (name === 'space') return {key:'space'};
  if (name) return {key:wide + name};
  if (character) return {text:shift ? shiftedKeys[character] ?? character.toUpperCase() : character};
  throw new InvalidCommand('Unknown key');
}

/** @returns {{held:string[]}|{key:string}|{text:string}|undefined} undefined when this is no key command. */
export function phoneKey({type, name, key, character, button}, held) {
  if (type === 'computer.hold' || type === 'computer.release') {
    if (button != null || character != null) return;
    if (type === 'computer.release' && key == null) return held.length ? {held:[]} : undefined;
    const value = phoneModifier(key);
    if (!value) throw new InvalidCommand('Only modifiers can be held');
    return {held:type === 'computer.hold' ? [...new Set([...held, value])] : held.filter(m => m !== value)};
  }
  if (type === 'computer.hotkey') {
    if (key != null || character != null || button != null) throw new InvalidCommand('Ambiguous key command');
    const known = phoneHotkeys.get(String(name).toLowerCase());
    if (!known) throw new InvalidCommand('Unknown hotkey');
    return {key:known};
  }
  if (type !== 'computer.press') return;
  if (name != null || button != null || (key == null) === (character == null)) throw new InvalidCommand('Ambiguous key command');
  const value = key ?? character;
  if (typeof value !== 'string' || !value || value.length > 64 || /[\r\n]/.test(value)) throw new InvalidCommand('Invalid key');
  if (key == null && !held.length) {
    if ([...value].length !== 1) throw new InvalidCommand('Invalid character');
    return value === ' ' ? {key:'space'} : {text:value};
  }
  return phoneChord(value === ' ' ? 'space' : value, held);
}

/** Wheel motion in picture pixels. The phone turns it into a finger movement without a fling. */
export function phoneScroll({dx = 0, dy = 0}) {
  if (![dx, dy].every(v => typeof v === 'number' && Number.isFinite(v) && Math.abs(v) <= 100_000))
    throw new InvalidCommand('Invalid scroll distance');
  return Math.abs(dx) < 0.5 && Math.abs(dy) < 0.5 ? undefined : {dx, dy};
}

/** How long to wait, in ms. A wait names a moment on this phone's own clock. Seconds were seen on a desktop.
 * Results carry microseconds, so the service may name those. No call lasts 100,000 seconds, and
 * none gets this far in 100,000 microseconds. */
export function phonePause({type, ms, timestamp}, monotonic) {
  let left = ms ?? 0;
  if (type === 'computer.wait' && timestamp != null) {
    if (typeof timestamp !== 'number' || !Number.isFinite(timestamp)) throw new InvalidCommand('Invalid wait');
    left = (timestamp < 100_000 ? timestamp * 1000 : timestamp / 1000) - monotonic();
  }
  if (typeof left !== 'number' || !Number.isFinite(left) || (ms != null && left < 0) || left > 60_000)
    throw new InvalidCommand('Invalid sleep duration');
  return Math.max(0, Math.round(left));
}

/** Words for the user without the marks the service puts before them, and whether they ask something. */
export function phoneWords(raw) {
  const mark = /^\s*\[(done|help)\]\s*/i.exec(raw);
  const text = mark ? raw.slice(mark[0].length) : raw;
  return {text, question:mark?.[1].toLowerCase() === 'help' || /[?\uff1f]\s*$/.test(text)};
}

/** A wish for another cursor, written like a label. It is for the phone, not for the user to read. */
export const phoneCursor = raw => /^\s*\[cursor\]\s*(.+)/is.exec(typeof raw === 'string' ? raw : '')?.[1].trim().slice(0, 200);

/** What the service asks the user to allow, on one line. Nobody has written down which field holds it. */
export function phoneQuestion(body) {
  const parts = [];
  for (const name of ['title', 'prompt', 'text', 'message', 'description', 'action', 'body', 'detail', 'reason']) {
    const part = typeof body[name] === 'string' ? body[name].replace(/[\s\p{Cc}]+/gu, ' ').trim() : '';
    if (part && !parts.some(p => p.toLowerCase().includes(part.toLowerCase()))) parts.push(part);
  }
  // All of it. The user should not allow something of which a part was left out.
  const all = parts.map((p, i) => i < parts.length - 1 && !/[.?!:]$/.test(p) ? p + '.' : p).join(' ');
  return all.length > 1000 ? all.slice(0, 999) + '\u2026' : all;
}

/** Drawing and inspection leave the screen alone, so refusing one says nothing about the input after it.
 * Anything else does, above all a command this phone has never heard of: it may have been asking for leave. */
export const harmless = type => ['computer.ink', 'computer.annotations.clear', 'computer.label', 'computer.inspect'].includes(type);
