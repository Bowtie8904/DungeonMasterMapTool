# TX1 audit: web/src/automation-v2 player-visible texts (V items)

Flags: PLURAL, JOIN, NUM, SIGNED, IDENTITY (code matches the shown text), RAWKEY (an id/key shown to players).
Counts: maintained catalogs, 1232 entry files, 1369 automation blocks (scripts `count.cjs`, `need.cjs`, outputs `counts.txt`, `need.txt` in this folder).
"tj" = proposed `dmmap-daggerheart/texts.json` key. Placeholders beyond TEXT_PLACEHOLDERS are marked +{x}.

## V-A. Rule-level fallbacks (`rule.label ?? source.name`, `sourceActionLabel`) -> entry fields, made REQUIRED

| id | file:line | code | example | serves / catalog reliance | home | notes |
|---|---|---|---|---|---|---|
| V1 | surfaces.ts:198 | `textVars.label = rule.label ?? source.name` | `{label}` -> "Hold Them Off" | every template using `{label}` | `rule.label` required on every labelled-kind rule (all action/roll-option/after/mitigation/claim rules already set it: 653/653, 320/320, 222/222, 118/120 damage events) | the placeholder itself is a fallback; 2 damage.* rules lack label |
| V2 | surfaces.ts:203 `ruleRollTitle` | `texts.roll ?? rule.label ?? source.name` | "Summon the Dead" | requestRoll/requestChatRoll/requestDamage/repostRoll titles | entry `texts.roll` required when the rule rolls. Missing: action 4 (summoner-necromancy-foundation/specialization `action-roll`, summoner `action-command`), after-roll 45 (centaur/firbolg `trigger-charge`, brawler…`trigger-damage`) | |
| V3 | surfaces.ts:208 `ruleChatButtonText` | `texts.chatButton ?? label ?? source.name` | "Deathrun" | follow-up / chat buttons | entry `texts.chatButton`; missing: action 26 (incl. 2 chat-only ok), after-roll optional 112/222 | |
| V4 | surfaces.ts:619 `actionView` | `buttonText(texts.button, highest ? \`Attack ${signed} (${trait})\` : label)` + ` (${cost})` | "Attack +2 (Agility)", "Rally (1 Hope)" | sheet action buttons; missing button 16/653 | entry `texts.button` required; the "highest" variant -> tj `action.highestAttack` = "Attack {traitValue} ({trait})" (rules with `trait: "highest"` get `texts.button` = that template); cost suffix tj `action.withCost` = "{text} ({cost})" +{text} +{cost} | SIGNED |
| V5 | surfaces.ts:592, 618-621 `blockedTitle` | `${formatText(texts.blocked)} ${blocker}` | "Not enough Hope" | disabled tooltips; `blocked` set by 0 rules | keep optional prefix; join via tj `blocked.withPrefix` = "{prefix} {reason}" +{prefix} +{reason} | DUP engine.ts:618 |
| V6 | surfaces.ts:756-769 `rollRuleView` | `name: texts.name ?? source.name`, `text: texts.option ?? label`, `button: texts.chatButton ?? label` | "Rage Up" / "+1d6 damage" | before-roll option rows: missing name 220/325, option 30; after-roll buttons (V3) | entry `texts.name`, `texts.option` required on optional/required before-roll rules and `damage.*` mitigation rules (missing name 80/120, option 11) | |
| V7 | surfaces.ts:853, 894 `actionReport` | title `texts.reportTitle ?? automation.texts.reportTitle ?? sourceActionLabel(origin, source, label)` | "Ranger - Hold Them Off" | ACTION USED titles. Missing: action 264, after-roll 177, claim 42, event 21, watch 19, before-roll with spend 105 (confirm whether these post a report) | entry `texts.reportTitle` required on every reporting rule (not `noReport`); TX3 bakes the `sourceActionLabel` output (dedupe/prefix merge cannot be templated); drop block-level `texts.reportTitle` (never set) | DUP host OSS:2801 `label.asText(sourceName)` (H3) |
| V8 | surfaces.ts:1223-1226 `ruleAppliedLabel` | `texts.applied ?? sourceActionLabel(...)` | "Rage Up" in breakdown | before-roll rows with rollModifier/outgoingDamage/dualityDice: missing 202 | entry `texts.applied` required | |
| V9 | engine.ts:507-513 (browser table C10) + runtime.ts:3234 / validate.ts:330 | passive roll modifiers and roll-reward rules use the source name; they are DEFINED by having no label/texts | "Rally +1d6" | 52 passive modifier rules, 1 reward rule | entry `texts.applied` on the rule, BUT `isPassiveRollModifier`/`isRollRewardRule` must stop keying on `texts === undefined` (switch to an explicit marker, e.g. `presentation.passive` or activation-based) in TS and Java | HARD: classification by absence of texts |
| V10 | surfaces.ts:1108, 1164 | run `label: options.label ?? rule.label ?? source.name` | "Could not use Rally: …" | run notices | `rule.label` (required) | |
| V11 | surfaces.ts:1417 | damageRules `label: op.label || source.name` | "Brutal" in damage breakdown | 36 damageRules steps | NEW `damageRules.label` required (step) | DUP host damage notes (H-area 4) |
| V12 | runtime.ts:2315, 2352 | transform/summon dialog `prompt: rule.label ?? source.name` | "Beastform" | 3 transform, 1 summon | `rule.label` required, or NEW `step.prompt` | |
| V13 | surfaces.ts:725 | inline amount `ariaLabel` `{sourceAction}` -> `sourceActionLabel(...)` | "Ranger - Rally amount" | inline requestAmount | step `inline.ariaLabel` literal (bake) | a11y only |

## V-B. Costs, blocked and unavailable reasons -> texts.json (step `unavailable` overrides)

| id | file:line | code | example | serves | home | notes |
|---|---|---|---|---|---|---|
| V20 | surfaces.ts:123-126 `TRACK_COST`, `TRACK_LINE` | Hope/Stress/Armor Slot/HP/Scar/permanent HP/gold coins/companion Stress; line forms "Armor Slots","Scars" | "2 Stress" | every cost text and report line | tj `track.<id>.one`/`.many` (e.g. `track.armor.one`="Armor Slot", `.many`="Armor Slots") | PLURAL: TRACK_COST is singular even for 2 ("2 Armor Slot") — bake today's output; DUP 3 more COST_LABELS copies (damage.ts, engine.ts, rest-v2.ts) and host |
| V21 | surfaces.ts:211-220 `poolLabel` | `resource.label ?? pool id` | "Rally dice" / raw "slayer-dice" | spends of custom pools | `resource.label` required on resource steps (45 resource steps; all have label? count: 0 missing via `step.resource.noLabel`) — remove fallback | RAWKEY |
| V22 | surfaces.ts:497-500 `costText` | parts `${amount} ${label}` joined ", " | "1 Hope, 1 Stress" | all costs | tj `cost.part`="{amount} {resource}", `cost.join`=", " +{resource} | JOIN |
| V23 | surfaces.ts:503-508 `unpayableText` | "Not enough {label}", "Not enough gold", "Not enough gold ({n} coins needed)", "Not enough Hope", "Not enough free Armor Slots", `Not enough free ${track.toUpperCase()}` | "Not enough free STRESS" | every spend (rules with spend: ~550) | tj `blocked.notEnough`="Not enough {resource}", `blocked.notEnoughFree`, `blocked.notEnoughGold`, `blocked.notEnoughGoldCoins` +{resource} +{needed} | DUP host OSS:4458 ("Not enough HOPE."), DM:224 ("Not enough Hope."), convert-v1:1740; uppercase quirk |
| V24 | engine.ts:815 `noUsesLeftText` (called surfaces.ts:551, 585) | "No uses left this session/scene/until a rest" | "No uses left until a rest" | 206 rules with a `use` counter | tj `blocked.noUses.session/.scene/.rest` | DUP rest-v2.ts:431 (same), view.ts:2154 ("No uses remaining until rest."), host DM:222 ("No uses remaining until your next long rest.") — 4 wordings |
| V25 | surfaces.ts:533; runtime.ts:1071 | `require.unavailable.replaceAll('{source}', source.name)` | "Requires a Spellcast trait" | 138 require steps (all set; 1 uses {source}) | step `unavailable` (already required) — bake the 1 `{source}` | ad-hoc `{source}` outside formatText |
| V26 | surfaces.ts:579 | `step.unavailable ?? \`${step.prompt}: not enough available\`` | "Stress to clear: not enough available" | 46 requestAmount (4 non-inline without unavailable) | step `unavailable` required on non-inline requestAmount | |
| V27 | surfaces.ts:623-624, 745 | `` `Unavailable: ${condition.diagnostic.message}` `` | "Unavailable: …" | broken conditions | diagnostic (out of scope) | |
| V28 | runtime.ts:2792 | 'None left' | "None left" | 175+ consumeItem rules / inventory rows | tj `blocked.noneLeft` | DUP mitigation-v2.ts:579, rest-v2.ts:626, convert-v1 |
| V29 | runtime.ts:1558 | `unavailable ?? '{source}: no dice are left to remove'` | | 5 selectDice (all lack unavailable) | step `unavailable` required, or tj `blocked.noDiceToRemove` | |
| V30 | runtime.ts:1843 | `unavailable ?? 'Not enough dice to roll'` | | dice pool roll steps | tj `blocked.notEnoughDice` | |
| V31 | runtime.ts:2350, 3184 | `unavailable ?? 'Your Entity limit is reached'` | | 1 summonEntities (lacks unavailable) | step `unavailable` required | DUP within file |
| V32 | runtime.ts:1665 | `At least ${min} ${what} required, but only ${count} available` | "At least 1 ally required, but only 0 available" | selectTargets/selectEntities | tj `blocked.notEnoughTargets` +{min} +{count} +{what} | NUM PLURAL |
| V33 | runtime.ts:1312 | `Cannot pay ${amount} ${handle.id}: only …` | parsed by regex surfaces.ts:582 | spend | keep diagnostic, pass amount structurally | IDENTITY (regex on message) |
| V34 | runtime.ts:2303-2311, 2580-2586, 2630 | "The class catalog has no {form} {label}.", "No cards in the vault.", "The testing loadout cannot be changed.", "Choose a feature with a spent limited use." | | transform, moveCard, restoreUse | tj `blocked.transform.*`, `blocked.vaultEmpty`, `blocked.loadoutFixed`, `blocked.restoreUse.none` | |
| V35 | surfaces.ts (runSurfaceRule ~1180-1185) | "{label} is not available right now.", "Could not use {label}: {error}" | | every surface run | tj `notice.notAvailableNow`, `notice.couldNotUse` +{error} | |

## V-C. Option-row notes and counters

| id | file:line | code | example | serves | home | notes |
|---|---|---|---|---|---|---|
| V40 | surfaces.ts:750-751 | optionNote ?? 'required' / 'applied automatically' | "applied automatically" | required/automatic before-roll rows (5 rules) + optionNote set by 22 | tj `option.note.required`, `option.note.automatic` | |
| V41 | surfaces.ts:755 | `uses up 1 ${source.name} (${quantity} left)` joined "; " | "uses up 1 Health Potion (2 left)" | 14 before-roll consumeItem rules | tj `option.note.consumes`="uses up 1 {item} ({qty} left)" | NUM JOIN |
| V42 | surfaces.ts:763 | detail `(${left}/${max} left)` + `sentence()` | "(1/1 left)" | 15 before-roll with use | tj `option.usesLeft`="({uses}/{usesMax} left)" | |
| V43 | surfaces.ts:149, 452 `counterView` | `${left}/${max} per ${perText(per)}` (perText lowercases camelCase) | "1/1 per long rest" | 182 counter steps (longRest 69, rest 75, scene 18, session 18, shortRest 2); counters have no label | tj `counter.text`="{uses}/{usesMax} per {period}", `period.longRest`="long rest" … +{period} | DUP host H-area 8 (period names); NEW optional `counter.label` not needed |
| V44 | surfaces.ts:402-410 `effectCounterViews` | 'Inactive', `${value} / d${max}` | "3 / d6" | presentation.effectCounters | tj `effectCounter.inactive`, `effectCounter.value` | |
| V45 | surfaces.ts:418-425 `modeLabel` | effect name ?? mode id | | setMode groups | effect `name` (required already) | RAWKEY fallback |
| V46 | surfaces.ts:275 | bindPool view `label ?? pool` | raw pool key | bindPool display | step `label` required when `display` | RAWKEY |
| V47 | surfaces.ts:335-349 | "{label}: enter a whole number.", "{label} cannot be read.", "Could not adjust {label}: …" | | resource field edits | tj `field.*` (UI-ish, low priority) | |
| V48 | runtime.ts:1559, 2537, 2619 | chooser option labels "Die {n}: {face}", "{card} (level {level}, {domain})", "{actor}: {name} ({used}/{max} used, {per})" | "Mira: Rally (1/1 used, longRest)" | selectDice, moveCard, restoreUse | tj `choice.die`, `choice.card`, `choice.spentUse` | RAWKEY (`per` shown raw) |
| V49 | widgets.ts:107,126,271-283,337,370-421 | "Choose your {label}", "Select {n} dice.", "Summon", "Summoning {sum} of up to {perAction} this action; holding {held} of {total} in total.", "Choose at least one Entity to summon.", default submit "Continue" | | state fields, choose/dice/summon/amount dialogs | tj `dialog.*`; generic buttons (Cancel/Apply/Continue) = chrome, out of scope | PLURAL NUM |

## V-D. Generated report lines (`operationLine`, surfaces.ts:905-1004) -> texts.json templates; 906 rules rely on them (no `texts.report`)

Placeholders needed: +{who} (actor prefix), +{resource}, +{before}, +{after}, +{name}, +{count}, +{stats}, +{text}, +{card}, +{take}, +{ancestry}, +{feature}, +{through}, +{start}, +{outcome}, +{damageType}.

| id | line | phrase | example | catalog steps relying (rules without texts.report) | tj key | notes |
|---|---|---|---|---|---|---|
| V60 | 868-880, 892 | leading spends merged: "spent {cost}" (kept first, `applyReportLines` matches by equality) | "spent 1 Hope, 1 Stress" | spend hope 203, stress 233, res 69, armor 19, hp 15, gold 2 | `report.spent`="spent {cost}" | DUP rest-v2.ts:292, host PSF:713, TextTemplates; IDENTITY (equality) |
| V61 | 918 | prefix "{actor}: " for other actors | "Ash: gained Bless" | targeted steps | `report.otherActor`="{who}: {line}" | |
| V62 | 919-926 | "spent/set … to/gained/healed/gained N scar(s)/permanently lost N HP slot(s)/cleared/marked {n} {label}" | "marked 2 Stress" | change: stress 71, hp 54, hope 41, armor 15, res 65, scars 2, permanentHp 1 | `report.change.{gain,mark,clear,set,spend}`, `report.scars.{gain,clear}`, `report.permanentHp.lose` | PLURAL (scar/scars, slot/slots; TRACK_LINE plural only); DUP runtime.ts:403 `literalTrackLine` == host ArmorFeatureRules.java:77-84 (H11/H12) and PSF:713, rest-v2.ts:484-525 |
| V63 | 928-931 | "set Fear to {n}", "gained {n} Fear", "cleared {n} Fear" | | changeFear 8 | `report.fear.{set,gain,clear}` | |
| V64 | 933-944 | "gained {effect}" / "afflicted by {effect}" / "ended {effect}" / "left {effect}" / "entered {mode}" | "gained Rage" | applyEffect 260, removeEffect 99, setMode | `report.effect.{gained,afflicted,ended,left,entered}` +{effect} exists | RAWKEY fallback `ended <key>`; DUP host OSS:4901 "Effect ended", view.ts:1027 |
| V65 | 947-953 | "summoned {n} {name}(s) ({label})", "added {name} ({stats})", "updated {name}: {stats}", "removed {name}"; `statText` "hp 3, stress 1" | | summonEntities 1, entity steps | `report.entity.*` | PLURAL by appending "s"; RAWKEY stat keys; JOIN |
| V66 | 954-960 | "rolled {label} = {total}", "{label}: {total}", "rolled {type} damage = {total}", "changed the dice; new total {total}" | | roll 34, editDice 6 | `report.roll.*` | DUP host AB:1891 `summarizeRoll`, AB:1545 "Roll total: a -> b." |
| V67 | 962 | "changed the outcome to With Hope/Fear" | | rollOutcome 7 | `report.rollOutcome` +{outcome} | DUP outcome labels data.ts:430 / ChatCards |
| V68 | 963-965 | "added {parts} to the roll" | | after-roll rollModifier | `report.rollModifier` | JOIN |
| V69 | 967-980 | "rolled {n}d{s}{+b} = {result}: {text}", "rolled {result}: {text}" | | table 6 | `report.table.*` | |
| V70 | 984-1003 | "started the countdown {name} ({start})", "replaced {card} with {take} without Recall cost", "moved {card} to the vault[ permanently]", "changed ancestry to {a} - {f}", "{actor}: restored one use of {name}", "refreshed {n} limited feature use(s) as if after a {through} rest", "permanently gained {n} Hit Point/Stress slot(s)" | | startCountdown 1, moveCard 5, restoreUse 1, refreshUses 1, grant 4 | `report.countdown`, `report.card.*`, `report.ancestry`, `report.restoreUse`, `report.refreshUses`, `report.grantSlots` | PLURAL; RAWKEY {through} |
| V71 | 897 | fallback line 'used' | "• used" | rules whose run changed nothing visible | `report.used` | DUP v2-sheet.ts:241 "Used {label}." differs |
| V72 | runtime.ts:403-409 `literalTrackLine` | "{label}: set {noun} to {n}." / "{label}: {verb} {n} {noun}." | "Overflowing: cleared 2 Armor Slots." | armor.cleared literal change (event/armor 1 + Z4 armor rules) | same keys as host `report.track.*` | DUP host ArmorFeatureRules.java:77-84 (must share key) |
| V73 | lifecycle.ts:290-298 | "{armor}: its Armor-clear rule did not run ({problem})." | | armor.cleared | diagnostic in chat; tj `report.armorRuleFailed` | |
| V74 | surfaces.ts:1240-1330 cannotApply/cannotChange/adjustDamageBlocker | "{label} changes this roll in a way the roll dialog cannot apply yet ({what}). The roll was not sent." etc. | | engine limits | developer-style; out of scope (keep code) | |
| V75 | surfaces.ts:119 `DICE_RESOURCE_NOTE` 'Dice resource' | breakdown note label | | rollModifier.diceResource | IDENTITY: read back by host WarriorAutomation.java:17 — keep as protocol tag, not text | |
