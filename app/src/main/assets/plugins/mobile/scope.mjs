// Roost selects the targeted card, then the extension renders a static system prompt.
// The only identifier available here is a one-way, account- and conversation-specific key.
import { cardsForUser, pickCard } from 'official/persona-scope/lib/card.js';
import { buildVars, renderPersonaText } from 'official/persona-scope-ext/lib/template.mjs';
import data from 'packet' with { type: 'json' };
const allowed = cardsForUser([data.card], { userId: data.thread });
const selected = pickCard(allowed, data.card.id);
if (!selected || selected.id !== data.card.id) throw new Error('wrong conversation');
const vars = buildVars({ char: selected.label, userId: data.thread.slice(0, 8) });
const rendered = renderPersonaText(selected.prompt, vars);
globalThis.result = JSON.stringify({ answer: rendered.text });
