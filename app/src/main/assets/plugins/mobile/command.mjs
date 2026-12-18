// Minimal host for the bundled QQ plugins. No panel, network or administrator role.
import request from 'packet' with { type: 'json' };
import plugin from 'selected';

const commands = new Map();
const storage = Object.assign(Object.create(null), request.scores);
let listener;
let answer;
let changed = false;
plugin.setup({
  prefix: '/', name: '小栖',
  command(pattern, meta, handler) { commands.set(pattern.split(' ')[0], handler); },
  on(type, handler) { if (type === 'message') listener = handler; },
  defineLevels(levels) { return levels; },
  can() { return false; },
  menu() {},
  registerPage() {},
  storage: {
    get(key) { return storage[key]; },
    set(key, value) { storage[key] = value; changed = true; },
    all() { return storage; },
  },
});

const msg = {
  content: request.text,
  mentioned: request.mentioned,
  isCommand: !!request.command,
  userId: request.user,
  args: request.args ? [request.args] : [],
  async reply(text) {
    if (answer !== undefined) throw new Error('duplicate reply');
    answer = text;
  },
};
if (msg.isCommand) await commands.get(request.command)(msg);
else await listener(msg);
globalThis.result = JSON.stringify({ answer, score: changed ? storage['user:' + msg.userId] : undefined });
