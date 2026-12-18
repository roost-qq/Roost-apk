import params from 'packet' with { type: 'json' };
import { call } from 'node:process';
import 'official/demo-ext/server.mjs';

const response = await call(params);
const part = response.result?.content?.[0];
if (response.id !== 1 || part?.type !== 'text' || response.result.isError) throw new Error('tool failed');
globalThis.result = JSON.stringify({ answer: part.text });
