const fs = require('fs'), path = require('path');
const root = process.argv[2];
const files = [];
for (const d of fs.readdirSync(root)) { const p = path.join(root, d); if (fs.statSync(p).isDirectory()) for (const f of fs.readdirSync(p)) if (f.endsWith('.json') && f !== '_category.json') files.push(path.join(p, f)); }
const c = {}; const inc = (k, n = 1) => c[k] = (c[k] || 0) + n;
const ex = {}; const exa = (k, v) => { (ex[k] ??= []); if (ex[k].length < 3) ex[k].push(v); };
function* walk(steps) { for (const s of steps || []) { if (!s || typeof s !== 'object') continue; yield s; if (s.then) yield* walk(s.then); if (s.else) yield* walk(s.else); if (s.type === 'forEach') yield* walk(s.steps); if (s.type === 'table') for (const o of s.outcomes || []) yield* walk(o.steps); if (s.type === 'choose') for (const o of s.options || []) yield* walk(o.steps); } }
const REPORTING = new Set(['spend','change','changeFear','applyEffect','removeEffect','setMode','summonEntities','createEntity','updateEntity','removeEntity','roll','chatRoll','damageRoll','editDice','rollOutcome','table','startCountdown','moveCard','replaceAncestry','restoreUse','refreshUses','grant']);
const ROLLS = new Set(['requestRoll','requestChatRoll','requestDamage','repostRoll']);
let blocks = 0;
function kind(r) {
  const t = r.trigger || {};
  if (t.type === 'action') return `action/${t.timing ?? 'action'}/${t.visibility ?? 'sheet'}`;
  if (t.type === 'roll') {
    if (t.phase === 'before' && t.activation === 'automatic' && r.label === undefined && r.description === undefined && r.texts === undefined && r.presentation === undefined && r.steps?.length && r.steps.every(s => s.type === 'rollModifier')) return 'roll/before/passiveModifier';
    if (t.phase === 'after' && t.activation === 'automatic' && (t.audience ?? 'self') === 'self' && r.label === undefined && r.texts === undefined && r.steps?.length && r.steps.every(s => s.type === 'rollReward' && s.instead === undefined)) return 'roll/after/rewardBonus';
    return `roll/${t.phase}/${t.activation}`;
  }
  if (t.type === 'event') return `event/${t.event}`.replace(/^(event\/[a-z]+)\..*/, '$1.*');
  return t.type;
}
function visit(node, file, where) {
  if (Array.isArray(node)) return node.forEach((n, i) => visit(n, file, where));
  if (!node || typeof node !== 'object') return;
  if (Array.isArray(node.rules) && node.rules.some(r => r && r.trigger)) {
    blocks++;
    if (node.texts) { inc('block.texts'); for (const k of Object.keys(node.texts)) inc('block.texts.' + k); }
    for (const r of node.rules) {
      const k = kind(r); inc(`rules|${k}`);
      const tx = r.texts || {};
      for (const f of ['button','chatButton','roll','reportTitle','report','blocked','name','option','optionNote','applied']) if (tx[f] !== undefined) inc(`set|${k}|${f}`);
      if (r.label !== undefined) inc(`set|${k}|label`);
      const steps = [...walk(r.steps)];
      const rolls = steps.some(s => ROLLS.has(s.type)); if (rolls) { inc(`rolls|${k}`); if (tx.roll !== undefined) inc(`rollsWithRoll|${k}`); else exa(`rollNoRollText|${k}`, file + ':' + r.id); }
      const rep = steps.filter(s => REPORTING.has(s.type));
      if (rep.length && !tx.report && !(r.presentation && r.presentation.explicitReport)) { inc(`genLines|${k}`); for (const s of rep) inc(`genLineStep|${s.type}${s.type==='change'||s.type==='spend' ? '/' + (s.resource?.track ?? (s.resource?.pool ? 'pool' : 'res')) : ''}`); }
      if (r.presentation?.noReport) inc(`noReport|${k}`);
      if (r.presentation?.explicitReport) inc(`explicitReport|${k}`);
      if (steps.some(s => s.type === 'use')) inc(`usesCounter|${k}`);
      if (steps.some(s => s.type === 'spend')) inc(`spends|${k}`);
      if (steps.some(s => s.type === 'consumeItem')) inc(`consumeItem|${k}`);
      if (r.invite) inc(`invite|${k}`);
      for (const s of steps) {
        if (s.type === 'require') { inc('step.require'); if (s.unavailable === undefined) inc('step.require.noUnavailable'); if (String(s.unavailable).includes('{source}')) inc('step.require.sourcePlaceholder'); }
        if (s.type === 'requestAmount') { inc('step.requestAmount'); if (!s.unavailable && !s.inline) inc('step.requestAmount.noUnavailable'); if (!s.prompt) inc('step.requestAmount.noPrompt'); }
        if (s.type === 'summonEntities') { inc('step.summonEntities'); if (!s.unavailable) inc('step.summonEntities.noUnavailable'); }
        if (s.type === 'selectDice' || s.type === 'removeDice') { inc('step.' + s.type); if (!s.unavailable) inc(`step.${s.type}.noUnavailable`); }
        if (s.type === 'rollDice' || s.type === 'dicePool') { inc('step.' + s.type); if (!s.unavailable) inc(`step.${s.type}.noUnavailable`); }
        if (s.type === 'choose') { inc('step.choose'); if (!s.prompt) inc('step.choose.noPrompt'); }
        if (s.type === 'transform') inc('step.transform(prompt=label)');
        if (s.type === 'applyEffect' && s.effect) { inc('step.applyEffect'); if (!s.effect.description && !s.effect.text) inc('step.applyEffect.noDescription'); if (s.effect.kind === 'debuff') inc('step.applyEffect.debuff'); }
        if (s.type === 'report') inc('step.report');
        if (s.type === 'counter') { inc('step.counter'); inc('step.counter.per.' + s.per); if (s.label === undefined) inc('step.counter.noLabel'); }
        if (s.type === 'resource') { inc('step.resource'); if (s.label === undefined) inc('step.resource.noLabel'); }
        if (s.type === 'state') inc('step.state');
        if (s.type === 'rollModifier' && k !== 'roll/before/passiveModifier') inc('step.rollModifier.inLabelledRule');
        if (s.type === 'outgoingDamage' || s.type === 'damageRules') inc('step.' + s.type);
      }
    }
  }
  for (const [key, v] of Object.entries(node)) if (key !== 'rules') visit(v, file, where); else for (const r of v) if (r && r.steps) visit(r.steps, file, where);
}
for (const f of files) { const j = JSON.parse(fs.readFileSync(f, 'utf8')); visit(j, path.relative(root, f).replace(/\\/g, '/'), ''); }
console.log('files', files.length, 'automation blocks', blocks);
for (const k of Object.keys(c).sort()) console.log(k, c[k]);
console.log(JSON.stringify(ex, null, 1));
