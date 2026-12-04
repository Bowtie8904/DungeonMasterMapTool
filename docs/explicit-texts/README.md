# TX1 inventory (index)

Item tables:
- automation-v2-items.md: V1-V75 (web/src/automation-v2: surfaces.ts, runtime.ts, lifecycle.ts, widgets.ts)
- browser-sheet-items.md: B1-B170 (web/src/daggerheart/*, chat.ts, roll dialog)
- host-items.md: H1-H167 (src/main/java)
- counts.txt / need.txt: catalog reliance counts (count.cjs, need.cjs; run `node count.cjs <repo>/dmmap-daggerheart`)

## Required text fields per trigger kind (proposed for TX2), with maintained rules missing them today

| trigger kind | rules | required fields | missing now |
|---|---|---|---|
| action (sheet, timing action) | 653 | label, button, reportTitle (unless presentation.noReport), roll (when a step rolls), chatButton (when it posts a roll card / follow-up) | button 16, chatButton 26, reportTitle 264, roll 4 |
| action (chat-only) | 2 | label, chatButton, roll when rolling | 0 |
| action (downtime / rest timing) | 24 | label, button, reportTitle | reportTitle 5 |
| roll before, optional / required | 323 | label, name, option, applied (when it adds rollModifier/outgoingDamage/dualityDice), reportTitle if it spends and reports | name 220, option 30, applied 202, (reportTitle 105 to confirm) |
| roll before, automatic passive modifier | 52 (+2 other automatic) | applied (needs explicit passive marker, see risks) | 52 |
| roll after, optional | 222 | label, chatButton, reportTitle (unless noReport), roll when rolling | chatButton 112, reportTitle ~177 (all after kinds), roll 45 |
| roll after, automatic | 12 (+1 reward bonus) | label, reportTitle unless noReport; reward bonus: NEW `texts.applied` (button bonus label) or none if shown only as a number | see above |
| event damage.* (mitigation) | 120 | label, name, option, (optionNote) | label 2, name 80, option 11 |
| event rest.*/armor.*/effect.*/session.*/entities.* | 25 | label, reportTitle when it reports | ~21 |
| watch | 19 | label, reportTitle | 19 |
| claim | 42 | label, reportTitle | 42 |
| passive | 628 | none (declarations); resources: `label` (all set) | 0 |

Step-level texts: require.unavailable (required already, 138 set); requestAmount.unavailable when not inline (4 missing); selectDice.unavailable (5 missing); summonEntities.unavailable (1 missing); dice-pool roll steps `unavailable`; transform/summon `prompt` (or rule.label); damageRules.label (36 steps, fallback source name); bindPool.label when displayed; applyEffect effect.name (set) and description (35 effects without one; descriptions shown in effects list); counter steps: no per-entry text, shared template (182).

Totals: about 1,470 rule-level field fills (1,365 without the 105 to-confirm before-roll report titles; claim chatButton 42 included) plus ~10 step fields, across ~572 of 1232 entry files.
