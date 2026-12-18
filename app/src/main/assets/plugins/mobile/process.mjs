// Only a single in-memory MCP request. No actual streams, process, env, fetch or host token.
let read;
let finish;
export function call(params) {
  if (!['echo', 'now', 'dice'].includes(params.name) || !read || finish) throw new Error('unexpected tool');
  return new Promise((resolve) => {
    finish = resolve;
    read(JSON.stringify({ jsonrpc: '2.0', id: 1, method: 'tools/call', params }) + '\n');
  });
}

globalThis.Buffer = {
  byteLength(text) {
    let bytes = 0;
    for (const ch of text) {
      const n = ch.codePointAt(0);
      bytes += n < 0x80 ? 1 : n < 0x800 ? 2 : n < 0x10000 ? 3 : 4;
    }
    return bytes;
  },
};

export default {
  env: {}, argv: [],
  stdin: { setEncoding() {}, on(type, fn) { if (type === 'data') read = fn; } },
  stdout: { on() {}, write(line) { finish(JSON.parse(line)); } },
  stderr: { write() {} },
};
