// In-memory variant of Roost's build-index.mjs and search.mjs. No file or vector services.
import { splitDocument } from 'official/knowledge/lib/chunk.mjs';
import { stripMeta } from 'official/knowledge/lib/meta.mjs';
import { termCounts, queryTerms, stripAsk } from 'official/knowledge/lib/tokenize.mjs';
import { rankKeyword } from 'official/knowledge/lib/rank.mjs';
import { diversify } from 'official/knowledge/lib/fuse.mjs';
import { excerptAround } from 'official/knowledge/lib/render.mjs';
import data from 'packet' with { type: 'json' };

const { children: chunks } = splitDocument(data.notes, { rel: 'notes', minChars: 1 });
const postings = Object.create(null);
let total = 0;
for (const c of chunks) {
  c.kind = 'child';
  const words = termCounts(c.heading + '\n' + stripMeta(c.text));
  c.len = 0;
  for (const [word, count] of words) {
    (postings[word] ??= []).push([c.id, count]);
    c.len += count;
  }
  total += c.len || 1;
}
const index = { chunks, postings, avgLen: total / (chunks.length || 1) };
const ranked = rankKeyword(index, data.query, { limit: 9 });
const hits = diversify(ranked.hits, { topN: 3, maxPerParent: 1, index });
const terms = [stripAsk(data.query).trim(), ...queryTerms(data.query).keys()].filter(Boolean);
const answer = hits.map(({ chunk }) => {
  const title = chunk.heading ? '【' + Array.from(chunk.heading).slice(0, 48).join('') + '】\n' : '';
  return title + excerptAround(stripMeta(chunk.text), terms, 320);
}).join('\n\n');
globalThis.result = JSON.stringify({ answer: answer || '本地资料里没有找到相关内容，请换个关键词。' });
