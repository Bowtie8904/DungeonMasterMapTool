const fs=require('fs'),path=require('path');const root=process.argv[2];const files=[];
for(const d of fs.readdirSync(root)){const p=path.join(root,d);if(fs.statSync(p).isDirectory())for(const f of fs.readdirSync(p))if(f.endsWith('.json')&&f!=='_category.json')files.push(path.join(p,f));}
function* walk(s){for(const x of s||[]){if(!x||typeof x!=='object')continue;yield x;if(x.then)yield* walk(x.then);if(x.else)yield* walk(x.else);if(x.type==='forEach')yield* walk(x.steps);if(x.type==='table')for(const o of x.outcomes||[])yield* walk(o.steps);}}
const c={};const inc=k=>c[k]=(c[k]||0)+1;const ent=new Set();
const R=new Set(['requestRoll','requestChatRoll','requestDamage','repostRoll']);
const REP=new Set(['spend','change','changeFear','applyEffect','removeEffect','setMode','summonEntities','roll','editDice','rollOutcome','table','startCountdown','moveCard','grant','restoreUse','refreshUses']);
function need(r,f,file){inc('missing '+f);ent.add(file);}
function visit(n,file){if(Array.isArray(n))return n.forEach(x=>visit(x,file));if(!n||typeof n!=='object')return;
 if(Array.isArray(n.rules)&&n.rules.some(r=>r&&r.trigger))for(const r of n.rules){const t=r.trigger,tx=r.texts||{},st=[...walk(r.steps)];
  const passiveMod=t.type==='roll'&&t.phase==='before'&&t.activation==='automatic'&&!r.label&&!r.texts&&!r.presentation&&st.every(s=>s.type==='rollModifier');
  const reward=t.type==='roll'&&t.phase==='after'&&t.activation==='automatic'&&!r.label&&!r.texts&&st.every(s=>s.type==='rollReward');
  const reports=!r.presentation?.noReport;
  if(t.type==='action'){ if(!r.presentation?.hidden&&t.visibility!=='chat'&&!tx.button)need(r,'action.button',file);
    if(!tx.chatButton)need(r,'action.chatButton',file); if(st.some(s=>R.has(s.type))&&!tx.roll)need(r,'action.roll',file);
    if(reports&&!tx.reportTitle)need(r,'action.reportTitle',file);}
  if(t.type==='roll'&&t.phase==='before'&&!passiveMod){ if(!tx.option)need(r,'before.option',file); if(!tx.name)need(r,'before.name',file);
    if(st.some(s=>['rollModifier','outgoingDamage','dualityDice'].includes(s.type))&&!tx.applied)need(r,'before.applied',file);
    if(st.some(s=>s.type==='spend')&&!tx.reportTitle)need(r,'before.reportTitle(spend report)',file);}
  if(passiveMod)need(r,'passiveMod.applied (needs non-texts marker)',file);
  if(t.type==='roll'&&t.phase==='after'&&!reward){ if(t.activation!=='automatic'&&!tx.chatButton)need(r,'after.chatButton',file); if(reports&&!tx.reportTitle)need(r,'after.reportTitle',file); if(st.some(s=>R.has(s.type))&&!tx.roll)need(r,'after.roll',file);}
  if(t.type==='event'&&String(t.event).startsWith('damage.')){ if(!tx.option)need(r,'mitigation.option',file); if(!tx.name)need(r,'mitigation.name',file);}
  if((t.type==='event'||t.type==='watch'||t.type==='claim')&&!String(t.event||'').startsWith('damage.')&&reports&&st.some(s=>REP.has(s.type))&&!tx.reportTitle)need(r,`${t.type}.reportTitle`,file);
  if(t.type==='claim'&&!tx.chatButton)need(r,'claim.chatButton',file);
  if(st.some(s=>s.type==='use'))inc('rules with use counter (blocked uses text)');
  if(st.some(s=>REP.has(s.type))&&!tx.report&&reports&&!r.presentation?.explicitReport)inc('rules relying on generated report lines');
  for(const s of st){if(s.type==='counter')need(r,'counter.text (step-level)',file);}
 }
 for(const[k,v]of Object.entries(n))visit(v,file);}
for(const f of files)visit(JSON.parse(fs.readFileSync(f,'utf8')),f);
for(const k of Object.keys(c).sort())console.log(k,c[k]);console.log('entries touched',ent.size);
