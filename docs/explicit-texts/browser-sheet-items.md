# TX1 audit: browser sheet / roll / chat texts (web/src/daggerheart/*.ts, chat.ts)

Scope: player-visible strings in `web/src/daggerheart/*.ts` (non-test) and `web/src/chat.ts` that name, label or describe automation and game results.
`web/src/automation-v2/*` (surfaces.ts, runtime.ts, widgets.ts) and Java are covered by another auditor. Where a daggerheart file only passes a surfaces.ts/widgets.ts string through, that is marked **PASS-THROUGH**.

Legend
- **host dup**: the same phrase is built in `src/main/java` (path:line). DUP = same wording, DUP~ = same concept with slightly different wording.
- **home**: `rule.texts.<field>` = existing texts.ts field; `NEW <object>.<field>` = new entry field; `texts.json <key>` = shared template file. Placeholders beyond the existing list are marked **+{name}**.
- **flags**: PLURAL, JOIN (comma/or/and list), NUM (number in a sentence), SIGNED (signed number/dice), IDENTITY (code matches on the display text), ENTRY (an entry name or entry-specific rules prose hardcoded in code).

## A. Action buttons, titles and report titles

| id | file:line | code | example | serves | host dup | proposed home | notes |
|---|---|---|---|---|---|---|---|
| B1 | engine.ts:612-615 | `actionButtonText(template, fallback, vars, cost)` -> `${text} (${cost})` | "Use (3 Hope)" | every sheet/chat action button | TextTemplates.java (other auditor) | text: `rule.texts.button` required; suffix: `texts.json action.button.withCost` = "{label} ({cost})" | +{cost}. Fallback param must disappear once `button` is required. |
| B2 | view.ts:298, view.ts:1735 | `actionButtonText(f.automation?.texts?.button, 'Use', {source}, `${f.cost ?? 0} Hope`)` | "Use (3 Hope)" on Ranger "Hold Them Off" Hope feature card | class Hope features (feature `cost`, v1-shaped `Feature`) | - | `NEW feature.texts.button` (or the feature's action rule `texts.button`); cost word from `texts.json cost.hope` = "{amount} Hope" | Literal 'Use' default and "Hope" cost word. |
| B3 | engine.ts:623-637 | `sourceActionLabel(origin, source, action)` joins with " - ", drops duplicates and prefix-extensions (" (", ":", " - ") | "Ranger - Hold Them Off" | every ACTION USED title without `reportTitle` | OnlineSessionServer.java:2621/5000 receive the title | `rule.texts.reportTitle` required (literal) | Hard: dedupe/prefix-merge logic cannot be expressed as a template; TX3 must bake its output. |
| B4 | action-summary.ts:9-15 | `texts?.reportTitle ? formatText(..) : sourceActionLabel(..)` | as B3 | action reports | - | `rule.texts.reportTitle` required | Remove fallback. |
| B5 | action-summary.ts:18-23 | `configuredReportTitle(.., fallback, ..)` | caller-supplied | many action sites | - | `rule.texts.reportTitle` required | Remove `fallback` param. |
| B6 | action-summary.ts:30 | `const HEAD = 'ACTION USED'` | "ACTION USED" | every action report | DUP OnlineSessionServer.java:2446, 2621, 4902, 5000 | `texts.json report.action.head` | IDENTITY: `parseActionReport` (action-summary.ts:44) and host cards match `lines[0] === HEAD`. Recommend keeping it a protocol marker distinct from the shown banner text (`report.action.banner`). |
| B7 | action-summary.ts:36, damage-summary.ts:20, rest-summary.ts:12 | `'• ...'` truncation, `• ${line}` bullets | "• ..." | all report cards | ChatCards.java (parse) | `texts.json report.truncated` = "..." | IDENTITY: parsers strip `^• ?`. Bullet is format, not text. |
| B8 | engine.ts:618-621 | `blockedTitle`: `${formatText(blocked)} ${blocker}`.trim() | "Cannot use: Not enough Hope" | disabled action tooltips | - | `texts.json blocked.withPrefix` = "{prefix} {reason}" | +{prefix} +{reason}. |
| B9 | engine.ts:606-610 | `optionRowParts`: name `?? s.source`, text `?? s.option.label` | "Rage Up" / "+1d6 damage" | v1-shaped roll options and mitigation rows | - | `rule.texts.name`, `rule.texts.option` required | Fallback to source/label removed. |
| B10 | engine.ts:599-603 | `actionTextVars`: `effect: toggleEffect?.name ?? endEffect` | - | placeholder values | - | (no text) | Only placeholder plumbing; note `{effect}` reads an effect *name*. |
| B11 | v2-sheet.ts:241 | `` `Used ${run.rule.label}.` `` | "Used Inspiring Presence." | action rules with `invite` and no other lines | v1 host built it (comment) | `rule.texts.report` (required for invite rules) or `texts.json report.used` = "Used {label}." | Reads `rule.label`, which TX2 may stop using for display. |
| B12 | v2-sheet.ts:554, 574 | claim report `title: rule.texts?.reportTitle ? run.report.title : label` with `label = rule.label ?? meta.name` | "Bolster" | claim rules (chat benefits) | - | `rule.texts.reportTitle` required on claim rules | Also used as the roll-source name (v2-sheet.ts:571). |
| B13 | v2-sheet.ts:409, 469, 488, 529, 610, 641, 680, 734, 1658 | `rule.label ?? source.name` (the `changed`/`label` passed to messages and dialog titles) | "Hold Them Off changed. Try again." | sheet actions, help, rerolls, posted-roll rules | - | `rule.texts.button` (or NEW `rule.texts.title` for dialog titles) | Display identity of a rule; one field should serve all notice titles. |
| B14 | v2-sheet.ts:232 | `'Companion training'` / `'Effect feature'` | hover subtitle "Effect feature" | nested v2 sources' roll-source hover | AutomationBatch.java:1119 (comment only) | `texts.json source.kind.training`, `source.kind.effectFeature` | |
| B15 | roll-source.ts:14 | `source: 'Active effect'` | hover "Active effect" | effect roll sources | - | `texts.json source.kind.effect` | |
| B16 | roll-source.ts:19 | companion roll-source hover text (rules prose) | "Command with a Spellcast Roll. Spend Hope..." | companion rolls | - | ENTRY: Ranger Beastbound companion entry, `NEW companion.text` | Rules prose in code. |
| B17 | roll-source.ts:43 | `` `Armor score ${a.score} - Tier ${a.tier}` `` | "Armor score 4 - Tier 1" | armor roll-source hover | - | `texts.json source.armor` = "Armor score {score} - Tier {tier}" | +{score} +{tier}; NUM. |
| B18 | dice-pool-v2.ts:69 | `text: rule.texts?.button ?? rule.label ?? rule.id`, `title: rule.description ?? rule.label ?? rule.id` | pool die button "Spend" | pool-die effect actions (Rally dice etc.) | - | `rule.texts.button` required; NEW `rule.texts.title` (tooltip) or `rule.description` required | Falls back to the rule id (developer text). |
| B19 | rest-v2.ts:53-56 | `` `${source.name}: ${button ?? label}` `` | "Ritual Moon: Gather Herbs" | rest choices / downtime actions | - | `rule.texts.button` required; `texts.json rest.option` = "{source}: {label}" | |
| B20 | rest-v2.ts:238-240 | `` `${source}: ${label}` `` title + `${title}: ${lines.join(', ') \|\| 'used'}` | "Cooking: Cook a Meal: spent 1 Hope, gained 2 Hope" | rest moves/benefits | - | `rule.texts.reportTitle`; `texts.json rest.line` = "{title}: {effects}", `rest.line.empty` = "used" | JOIN (", "). |
| B21 | view.ts:1027 | `formatActionReport({ title: 'Effect ended', .. })` | "Effect ended" | effect lifecycle reports | DUP OnlineSessionServer.java:4901 | `texts.json report.effectEnded.title` | Host also uses "Death move - Life Ward / Spectral Form" (ENTRY). |
| B22 | view.ts:1994, 2020 | `` `${item.name} - Attach` `` / `- Detach` | "Fishing Net - Attach" | item attachments | - | `texts.json report.attach.title`, `report.detach.title` = "{item} - Attach" | Lines come from attachments.ts (not in scope list). |
| B23 | rollbuttons.ts:178 | `actionButtonText(benefit.texts?.chatButton, benefit.label, { source: <character name>, label, actor }, '')` | "Gain 1 Hope" | claim benefits on chat cards | - | `rule.texts.chatButton` required | Note `{source}` is the claiming character name here, not the source; inconsistent with other sites. |
| B24 | rollbuttons.ts:113, 118 | `` `${m.label ?? 'Roll'} - ${spec.title}` `` | "Attack - Longsword (Agility) - Fate's Call" | `dualityDice repeat` rerolls | - | `texts.json roll.repeat` = "{label} - {source}"; 'Roll' -> `roll.untitled` | `spec.title` comes from surfaces (PASS-THROUGH). |

## R. Roll titles

| id | file:line | code | example | serves | host dup | proposed home | notes |
|---|---|---|---|---|---|---|---|
| R1 | view.ts:1842 | `` `Attack - ${weapon.name}${profile ? ` (${profile}, ${trait})` : ` (${trait})`}` `` | "Attack - Longsword (Agility)" | weapon attack rolls | - | `texts.json roll.attack` / `roll.attack.profile` (+{weapon} +{profile}) or NEW `weapon.texts.roll` | |
| R2 | view.ts:1838 | `` `Attack ${signed(mod)}` `` | "Attack +2" | weapon attack button | - | `texts.json action.attack` = "Attack {amount}" | SIGNED. |
| R3 | view.ts:1848 etc. | `'Damage'` button | "Damage" | weapon damage button | - | `texts.json action.damage` | |
| R4 | view.ts:2155, 2179 | `` `Spellcast (${d.spellcast}) - ${s.name}` `` + button 'Spellcast roll' | "Spellcast (Instinct) - Bolt Beacon" | prose Spellcast rolls of domain cards/spells | - | `texts.json roll.spellcast` = "Spellcast ({trait}) - {source}", `action.spellcast` | |
| R5 | view.ts:1584 | `` `Command - ${pet.name}` `` | "Command - Ash" | companion command roll | - | `texts.json roll.companionCommand` (+{companion}) | |
| R6 | texts.ts:47-49; engine.ts:747; view.ts:681, 935 | `damageRollLabel`: appends " damage" unless `/\bdamage\b/i` | "Longsword damage" | weapon/feature/resource damage roll titles and breakdown | ChatCards.java:961 matches `name + " damage"` | `texts.json roll.damage` = "{label} damage" | IDENTITY (regex on text; host matches the suffix to find the roll source). |
| R7 | view.ts:2802 | `` `${label} (magic)` `` / `` `${label} (${damageType.value})` `` | "Longsword damage (magic)" | magic damage; Otherworldly damage type choice | - | `texts.json roll.damage.magic`, `roll.damage.typed` (+{type}) | Uses the raw value "physical"/"magic". |
| R8 | view.ts:2665-2666 | 'Physical damage' / 'Magic damage' | Otherworldly select | Otherworldly (`damageTypeChoice`) | - | `texts.json damageType.physical/magic` | |
| R9 | view.ts:749; rollbuttons.ts:228 | fallback titles `'Damage'`, `'Spell damage'` | "Spell damage" | requested damage without a source name | - | `rule.texts.roll` required; else `texts.json roll.damage.fallback` | |
| R10 | rollbuttons.ts:517-520 | `` `${actor} · ${trait} Reaction` ``, `` `Roll ${trait} Reaction` ``, `` `Roll a ${trait} Reaction for ${actor}` `` | "Roll Agility Reaction" | GM reaction prompts | DUP AdversaryStatblockWindow.java:343 | `texts.json roll.reaction.prompt`, `.button`, `.title` | |
| R11 | chat.ts:168 | `m.label ?? ('Secret roll' \| 'Duality roll' \| 'Dice roll')` + `' - Reaction roll'` | "Attack - Longsword (Agility) - Reaction roll" | chat roll cards | DUP ChatCards.java:868-869 | `texts.json roll.untitled.secret/duality/dice`, `roll.reactionSuffix` | |
| R12 | chat.ts:212-216 | operation labels `'Roll'`, `'Table'`, `'Changed dice'`, `'Requested roll'` | "Changed dice" | v2 report operations in chat | - | `texts.json report.operation.*` | `operation.label`/`text` is preferred when present. |
| R13 | view.ts:2928 | 'Normal roll' / 'Reaction roll' | mode buttons | roll dialog | - | `texts.json rollDialog.mode.*` | Dialog chrome but game-term. |

## C. Roll dialog and breakdown/contribution labels

| id | file:line | code | example | serves | host dup | proposed home | notes |
|---|---|---|---|---|---|---|---|
| C1 | view.ts:2841-2842 | `{ label: 'Hope die' }`, `{ label: 'Fear die' }` | "Hope die" | every duality roll | DUP PostedRollEdits.java:173-175, DeathMoves.java:320-321, ChatCards.java:146-148; chat.ts:107-108 | `texts.json roll.part.hopeDie/fearDie` | IDENTITY: v2-sheet.ts:1475 `DUALITY_POOLS` maps the label to the pool. Needs a separate machine tag. |
| C2 | view.ts:2843 | `'Advantage'` / `'Disadvantage'` | "Advantage" | advantage dice | DUP ChatCards.java:153; chat.ts:112 | `texts.json roll.part.advantage/disadvantage` | IDENTITY: HelpAllyRules.java:128 adds "Advantage" to the advantage pool labels. |
| C3 | view.ts:2845-2846 | 'Disadvantage ignored'; note impact 'Disadvantage die not rolled' | note label = feature name | ignore-disadvantage options | - | `texts.json roll.part.disadvantageIgnored`, `roll.note.disadvantageNotRolled` | Note label is the source name (should be `rule.texts.applied`). |
| C4 | view.ts:2849 | `` `${'Companion Experience' \| 'Experience'} - ${e.name}${replacement ? ' (Adept: doubled)' : ''}` `` | "Experience - Scholar (Adept: doubled)" | Experience spend; Adept replacement | - | `texts.json roll.part.experience`, `roll.part.companionExperience` (+{experience}); suffix -> NEW `step.texts.applied` on the experience-replacement step of Adept (wizard-school-of-knowledge-foundation.json) | ENTRY ("Adept" in code). |
| C5 | view.ts:2724 | `` `${Experience} (${'1 Hope, or 1 Stress with Adept' \| 'spend 1 Hope'})` `` | "Experience (spend 1 Hope)" | roll dialog Experience picker | - | `texts.json rollDialog.experience`, `.experienceAdept` | ENTRY (Adept). |
| C6 | view.ts:2728-2730 | `` `Advantage (+d${n})` ``, `'Advantage (help)'`, `` `Advantage (help + d${n})` ``, `` `Disadvantage (-d${n})` `` | "Advantage (+d6)" | roll dialog buttons | - | `texts.json rollDialog.advantage*` | +{die}; SIGNED. |
| C7 | view.ts:2738 | `` `Modifier ${signed(..)}${dice ? `; extra dice ${dice.join(', ')}` : ''}` `` | "Modifier +3; extra dice 1d4, 1d6" | roll dialog preview | - | `texts.json rollDialog.preview`, `.previewDice` | SIGNED, JOIN. |
| C8 | view.ts:2896, 2940 | 'Optional bonuses (select all that apply)' | - | roll dialog option list legend | - | `texts.json rollDialog.options` | |
| C9 | v2-sheet.ts:1123-1126 | 'Damage die' label, aria 'Damage die to maximize' | - | `outgoingDamage maximizeDie` options (Versatile Fighter) | - | `texts.json rollDialog.maximizeDie` | |
| C10 | engine.ts:507-513 | contribution label = `s.name`; names `` `${name} ${dice ? signedDice(dice) : '+v'}` `` | "Rally +1d6" | automatic passive roll modifiers (v2 `rollModifier` automatic, `modify` roll) | - | `rule.texts.applied` required (design) | SIGNED. Source name used as breakdown label. |
| C11 | engine.ts:741 | `` `${name} trait` `` | "Agility trait" | trait part of every action roll | - | `texts.json roll.part.trait` (+{trait} exists) | |
| C12 | engine.ts:734-735 | `` `${name}: ${rule.dice} = ${result}` ``; note 'Experience cost', `` `1 ${resource} refunded|spent` `` | "Scholar: 1d6 = 5", "1 Hope refunded" | Experience refund (v2 `experienceRefund`) | - | `texts.json roll.part.experienceRefund`, `roll.note.experienceCost`, `.refunded/.spent` | +{experience}; NUM. |
| C13 | engine.ts:774-775 | `` `${label} (Proficiency ${p})` ``, `` `${label} bonus` `` | "Longsword damage (Proficiency 2)" | weapon damage | - | `texts.json roll.part.damageDice`, `roll.part.damageBonus` (+{proficiency}) | |
| C14 | engine.ts:763-771 | notes 'Base Proficiency' `{n} dice`; 'Attack-linked Proficiency'; `diceCount` "+N die/dice"; 'Each pool: roll X extra; discard Y lowest'; 'Minimum Proficiency'; 'Alternate statistics: t, r, d'; 'Attack option' `d{N} damage dice for this attack` | "+1 die" | weapon damage notes | - | `texts.json roll.note.*` | PLURAL (die/dice), SIGNED, JOIN. |
| C15 | engine.ts:643 | impact 'Double the rolled damage total' (label = option applied label) | - | `outgoingDamage multiplier: 2` | - | `texts.json roll.note.doubled` | Label already `ruleAppliedLabel` (PASS-THROUGH). |
| C16 | engine.ts:753 | extra dice contribution label `weapon.feature?.name ?? weapon.name` | "Rampage" | feature weapon extra dice | - | `rule.texts.applied` | |
| C17 | engine.ts:902 | weaponDamageRules `label: pool.label ?? feature?.name ?? weapon.name` | "Serrated" | host damage rules | host shows it | `rule.texts.applied` | |
| C18 | view.ts:2680 | 'Critical hit (maximum dice)' | - | critical damage | - | `texts.json roll.part.critical` | |
| C19 | view.ts:2695 | note `{ label: 'Versatile Fighter', impact: 'One damage die maximized instead of rolled' }` | as code | Versatile Fighter maximize | - | ENTRY: domain-cards/versatile-fighter.json rule `texts.applied` + NEW `rule.texts.note` | Name hardcoded. |
| C20 | view.ts:930 | `{ label: 'Rage Up', expression: linkedBonus }` | "Rage Up +4" | Rage Up linked bonus | - | ENTRY: domain-cards/rage-up.json `texts.applied` | IDENTITY: rollbuttons.ts:465 keys `'card:Rage Up'`/`'option:card:Copycat/Rage Up:rage1'`. |
| C21 | view.ts:670, 698 | `` `${sourceLabel ?? rollSource?.name ?? request.label} ${expr}` `` | "Arcane Barrage 2d6" | v2 `requestRoll`/`requestDamage` posted rolls | - | `rule.texts.applied` + `texts.json roll.part.requested` = "{label} {dice}" | |
| C22 | view.ts:682 | `` `${request.count} ${request.spent}` `` | "3 Rally dice" | resource rolls (`spent`) | - | `texts.json roll.part.resource` (+{count} +{resource}) | PLURAL depends on `spent` text. |
| C23 | help-ally.ts:39 | fallback `'Help an Ally'` helper die label (effect name) | "Help an Ally" | v2 help dice | - | effect `name` required in catalog | IDENTITY: `advantagePool.labels` sent to host (HelpAllyRules.refreshPool matches labels). |
| C24 | help-ally.ts:55-56 | notes 'Help an Ally' / 'Only the highest advantage die counts' / 'Advantage cancelled or declined; help consumed' | - | help dice | DUP~ HelpAllyRules.java:39 ("Only the highest advantage die counts.") | `texts.json help.note.*` | |
| C25 | (surfaces.ts:1218) via v2-sheet.ts:1500 | `DICE_RESOURCE_NOTE = 'Dice resource'` | note "Dice resource: rally" | `rollModifier.diceResource` | DUP WarriorAutomation.java:17 | **PASS-THROUGH** | IDENTITY (note label used as a machine tag). |
| C26 | v2-sheet.ts:1502 | `detail.label.startsWith('Combo Strike')` | "Combo Strike rolls" | Brawler Combo Strike | DUP AutomationBatch.java:1539, OnlineSessionServer.java:6603/6608, RepostedRolls.java:69 | ENTRY classes/brawler.json `texts.applied` | IDENTITY: browser and host key on the label prefix. |
| C27 | chat.ts:112, 119 | `` `${count}d${sides} dice` ``, 'Modifier' | "2d6 dice" | breakdown rebuilt from expression (older messages) | DUP ChatCards.java:154, 166 | `texts.json roll.part.dice`, `roll.part.modifier` | |
| C28 | chat.ts:163, 185 | 'Combined modifiers[, including bonus dice]', 'Roll breakdown' | - | chat roll card | DUP ChatCards.java:984 ("Roll breakdown") | `texts.json chat.roll.*` | |

## O. Outcomes and chat roll actions

| id | file:line | code | example | serves | host dup | proposed home | notes |
|---|---|---|---|---|---|---|---|
| O1 | data.ts:430 | `OUTCOME_LABEL = { crit: 'Critical success', hope: 'With Hope', fear: 'With Fear' }` | "With Hope" | duality outcomes | DUP ChatCards.java:886-888 | `texts.json outcome.crit/hope/fear` | |
| O2 | chat.ts:176 | `` `${'Success' \| 'Failure'} / Difficulty ${n}` `` | "Success / Difficulty 12" | rolls with difficulty | DUP ChatCards.java:893 | `texts.json outcome.success/failure` (+{difficulty}) | NUM. |
| O3 | rollbuttons.ts:65 | `SECTION_LABEL` 'Roll result', 'Feature effects', 'Other features' | - | after-roll action sections | - | `texts.json chat.section.*` | |
| O4 | rollbuttons.ts:433-435 | `` `Gain ${hope} Hope / Clear ${n} Stress` `` / `` `Gain ${hope} Hope` ``; titles 'Already at maximum Hope with no available reward', 'Claim this roll reward once' | "Gain 2 Hope" | roll rewards (+v2 reward bonuses) | DUP~ OnlineSessionServer.java:4399 | `texts.json reward.button`, `.buttonCrit`, `.blocked`, `.title` | NUM. |
| O5 | rollbuttons.ts:369-375 | 'Already used for this damage.'; default 'Use when this ally is within Close range and you can see the attacker.' | - | `offer: allyDamage` reactions | - | blocked: `texts.json blocked.usedForDamage`; hint: NEW `rule.texts.hint` (entry-specific range rule) | ENTRY-ish (Close range rule). |
| O6 | rollbuttons.ts:228-229, 473 | toasts 'Open this character sheet to roll spell damage.', `${weapon} is no longer equipped.` | - | chat buttons | - | `texts.json notice.*` | |

## K. Blocked / unavailable reasons

| id | file:line | code | example | serves | host dup | proposed home | notes |
|---|---|---|---|---|---|---|---|
| K1 | engine.ts:815-817; rest-v2.ts:431; mitigation-v2.ts:572 | 'No uses left this session' / 'this scene' / 'until a rest' | "No uses left until a rest" | `use` counters (actions, rest, mitigation) | - | `texts.json blocked.noUses.session/scene/rest` | Inlined twice (rest-v2 copy). `longRest`/`shortRest` both say "until a rest". |
| K2 | view.ts:2154, 2178 | 'No uses remaining until rest.' | - | Spellcast counter (RD3) | - | same key as K1 | Different wording from K1 for the same state. |
| K3 | engine.ts:716; rest-v2.ts:450 | 'Not enough Hope' / `` `Not enough free ${'Armor Slots' \| res.toUpperCase()}` `` | "Not enough free STRESS" | roll costs, rest spends | DUP~ DeathMoves.java:224, OnlineSessionServer.java:4458, 4463 | `texts.json blocked.notEnough.hope`, `blocked.notEnoughFree.<track>` | Hard: `toUpperCase()` makes "HP"/"STRESS"; per-track keys needed. |
| K4 | damage.ts:505-508 | 'Not enough free Armor Slots' / 'Not enough Hope' / 'Not enough free Stress slots' / 'Not enough free HP slots' | - | mitigation costs | DUP~ OnlineSessionServer.java:3361 | same keys as K3 | Third wording variant for the same blocker. |
| K5 | v2-sheet.ts:1188-1189; damage.ts:513-514; mitigation-v2.ts:584 | `` `Resource unavailable: ${x}` `` / `` `Not enough ${label}` `` | "Not enough Rally dice" | pool costs | DUP OnlineSessionServer.java:4510, 4619; PassiveStatFold.java:251 | `texts.json blocked.resourceUnavailable` (+{resource}), `blocked.notEnough` (+{resource}) | mitigation-v2 shows the raw pool key. |
| K6 | engine.ts:715; rest-v2.ts:440 | `` `Invalid ${res} cost` `` | "Invalid hope cost" | costs | - | `texts.json blocked.invalidCost` | Raw key in text. |
| K7 | v2-sheet.ts:1198; damage.ts:530 | `` `${source}: not enough uses left` `` | "Rage Up: not enough uses left" | roll/mitigation options sharing a counter | - | `texts.json blocked.notEnoughUses` (+{source}) | |
| K8 | v2-sheet.ts:1207 | `` `${name}: not enough inventory` `` | "Minor Health Potion: not enough inventory" | `consumeItem` options | - | `texts.json blocked.notEnoughItems` (+{item}) | |
| K9 | mitigation-v2.ts:579; rest-v2.ts:626 | 'None left' | - | `consumeItem` | - | `texts.json blocked.noneLeft` | |
| K10 | v2-sheet.ts:1166, 1172, 1175 | `` `${label}: choose a valid option` ``, `` `${label}: choose a whole number from ${min} to ${max}` ``, 'Choose only one cost or bonus from each exclusive group' | - | inline `choose`/`requestAmount`, `exclusiveGroup` | - | `texts.json blocked.choice.*` (+{min} +{max}) | NUM. |
| K11 | rest-v2.ts:410; mitigation-v2.ts:576 | `step.unavailable ?? 'Requirement not met'`; `step.unavailable.replaceAll('{source}', ..)` | "Requirement not met" | `require` steps | - | `require.unavailable` required (already step text); fallback -> remove | Hard: ad-hoc `{source}` replace outside `formatText`. |
| K12 | rest-v2.ts:444 | `` `Not enough gold (${amount} coins needed)` `` | "Not enough gold (5 coins needed)" | gold spend in rest | - | `texts.json blocked.notEnoughGold` | NUM, PLURAL ("1 coins"). |
| K13 | rest-v2.ts:376 | `` `${prompt}: choose ${min === 1 ? 'a character' : `${min} characters`}` `` | - | rest `selectTargets` | - | `texts.json blocked.chooseTargets.one/many` | PLURAL. |
| K14 | rest-v2.ts:369 | 'no other characters available' | - | rest `selectTargets` report line | - | `texts.json rest.noTargets` | |
| K15 | engine.ts:708-709 | 'Select an Experience to use Adept', 'Choose only one Experience cost replacement' | - | Adept | - | ENTRY: Adept rule `texts.blocked`; generic -> `texts.json blocked.oneExperienceReplacement` | |
| K16 | engine.ts:563-564 | `` `Requires ${trait} ${signed(max)} or lower (currently ${signed(v)}).` `` | "Requires Agility +1 or lower (currently +2)." | weapon trait requirements | - | `texts.json blocked.traitMax/traitMin` (+{trait} +{traitValue} +{limit}) | SIGNED. |
| K17 | damage.ts:276, 316 | 'This option is not automated', 'Choose a quantity' | - | mitigation | - | `texts.json mitigation.blocked.*` | |
| K18 | damage.ts:375 | `` `Only on ${list.join(' or ')} damage` `` | "Only on Major or Severe damage" | `damageGate` severity | - | `texts.json mitigation.gate.severity` (+{severities}) | JOIN (" or "). Uses SEVERITY_LABELS (D1). |
| K19 | damage.ts:379, 386, 387, 392, 408, 411, 416-421 | 'No damage is being taken; the effect is already maintained', 'Choose Focus or an Armor Slot, not both', 'Requires marking an Armor Slot', 'Only when marking your last Armor Slot', 'Only when you would mark your last HP', `Requires marking at least ${n} HP`, 'Requires marking at least one HP', 'No HP will be marked; ...', 'Only when taking Severe damage', 'Only when Armor Slots avoid all damage' | - | `damageGate` gates (armorMarked, lastArmor, lastHp, minMarkedHp, markingHp, marksHp, preserveOnHp, preserveOnDamage, finalSevere, avoidsAll, noArmorSlot) | - | `texts.json mitigation.gate.<gate>` or NEW `step.unavailable` on `damageGate` steps | ENTRY: "Focus" (noArmorSlot). NUM. |
| K20 | damage-view.ts:92 | 'No free Armor Slots' | - | damage dialog | - | `texts.json mitigation.blocked.noArmor` | |
| K21 | death.ts:36-37; death-view.ts:62 | 'All Hit Points are permanently marked; ...crossed the veil of death.', 'Requires all HP marked and no pending death recovery', 'A death move requires all HP to be marked and the character to be conscious.' | - | death move button/dialog | - | `texts.json death.blocked.*` | |
| K22 | help-ally.ts:87, 97 | 'You need 1 Hope to help an ally.', 'Choose an active ally.' | - | Help an Ally | - | `texts.json help.blocked.*` | |
| K23 | copycat-view.ts:33 | `` `Requires ${cost} Hope; you have ${hope}.` `` | "Requires 3 Hope; you have 1." | Copycat card picker | - | `texts.json blocked.hopeCost` (+{cost} +{hope}) | NUM. |
| K24 | rest.ts:50, 63-64 | `The party has taken ${N} short rests in a row and must take a long rest next.`, 'already chosen', 'only one long-rest move per short rest' | - | rest dialog | - | `texts.json rest.blocked.*` | NUM. |
| K25 | v2-sheet.ts:466, 485, 562, 564, 609, 636, 673, 675 | 'This sheet is read-only.' | - | all v2 action blockers | - | `texts.json blocked.readOnly` | |
| K26 | v2-sheet.ts:727, 729 | 'Use Help an Ally to choose the ally to help.', 'Use the Death move dialog to resolve this feature and its costs.' | - | help/death-move action rules | - | `texts.json blocked.useHelpDialog/useDeathDialog` | |
| K27 | view.ts:2622, 2626, 2636 | 'Choose only one Combo Strike cost', `${label} cannot be used on a half-Proficiency damage roll.`, 'No available damage dice can be maximized.' | - | roll dialog | - | ENTRY Combo Strike -> brawler.json `texts.blocked`; others `texts.json rollDialog.blocked.*` | ENTRY. |
| K28 | v2-sheet.ts:547 | `` `This benefit cannot be claimed: ${reason}` `` | - | claims | - | `texts.json blocked.claimInvalid` | reason is a validator message (dev). |
| K29 | view.ts:1603; companion.ts:212, 215 | 'Unavailable until the start of your next long rest.', 'Your companion is unavailable until the next long rest.', `${name ?? 'Armored'} requires an available owner Armor Slot.` | - | companion | - | `texts.json companion.*`; ENTRY 'Armored' (ranger-beastbound-foundation.json) | |

## D. Damage and mitigation

| id | file:line | code | example | serves | host dup | proposed home | notes |
|---|---|---|---|---|---|---|---|
| D1 | damage.ts:22 | `SEVERITY_LABELS = ['None','Minor','Major','Severe','Massive']` | "Major" | severity everywhere | DUP~ AdversaryStatblockWindow.java:149 | `texts.json damage.severity.*` | IDENTITY: severity text parsed back by damage-summary STATS regex. |
| D2 | damage.ts:616; damage-view.ts:161 | `r.negated ? 'Negated' : `${a} → ${b}`` | "Severe → Major" | damage report and dialog | DUP ChatCards.java:619; chat.ts:308 | `texts.json damage.negated`, `damage.severityChange` (+{from} +{to}) | IDENTITY: chat.ts:308 and ChatCards.java:619 match `=== 'Negated'` for styling. |
| D3 | damage.ts:613-620 | `` `${label}${qty ? ` x${n}` : ''}${faces ? ` [${faces}]` : ''}` ``, `` `${n} Armor Slot${n===1?'':'s'}${...` (${m} marked)`}` ``, lines `` `Used ${u}` ``, `` `Paid ${cost}` `` | "Used 2 Armor Slots (1 marked)", "Used Unyielding Armor [3, 6]", "Paid 1 Hope" | damage report lines | DUP OnlineSessionServer.java:3282-3285 (regex-rewrites "Unyielding Armor [..]" and "Used N Armor Slots (M marked)") | `texts.json damage.used`, `damage.paid`, `damage.armorUsed.one/many`, `damage.armorMarked` | IDENTITY + PLURAL: the host edits the posted text by regex; ENTRY "Unyielding Armor" in Java. Template change breaks host rewrite. |
| D4 | damage.ts:596; engine.ts:822; rest-v2.ts:247 | `COST_LABELS = { hope:'Hope', stress:'Stress', armor:'Armor Slot', hp:'HP', gold:'gold coins' }`, joined ", " | "1 Hope, 2 Armor Slot" | cost text everywhere | TextTemplates.java (other auditor) | `texts.json cost.<track>` (+ `.many` forms) | PLURAL ("2 Armor Slot"), JOIN. Three copies. |
| D5 | rest-v2.ts:248 | `CLEARED = { hp:'HP', stress:'Stress', armor:'Armor Slots' }` | "cleared 2 Armor Slots" | rest report lines | - | `texts.json track.<track>.plural` | PLURAL ("1 Armor Slots"). |
| D6 | damage.ts:577 | `` `${armoredTraining(c) ?? 'Armored'}: marked one owner Armor Slot instead of companion Stress for ${m.source}.` `` | "Armored: marked one owner Armor Slot instead of companion Stress for Ash." | companion damage intercept | - | ENTRY ranger-beastbound-foundation.json Armored option NEW `texts.report` | |
| D7 | damage.ts:586 | `` `${name}: its end condition could not be checked (${msg}); the effect was kept.` `` | - | effect end on damage | - | `texts.json damage.endCheckFailed` | Contains dev message. |
| D8 | damage-summary.ts:13, 19 | `HEAD = 'DAMAGE TAKEN'`; `` `${input} ${type} damage → ${damage} · ${severity} · ${hp} HP marked` `` | "12 physical damage → 8 · Major · 2 HP marked" | damage report | DUP ChatCards.java:51, 195, 595, 615 | `texts.json report.damage.head`, `report.damage.stats` | IDENTITY: STATS regex in TS and Java parses this line; `type` is the raw key. |
| D9 | damage.ts:619 | `c.name \|\| 'Character'` | "Character" | damage report name | - | `texts.json actor.unnamed` | |
| D10 | damage-view.ts:239-240 | `mitigationLabel`: `texts.option` -> `texts.button` -> `option.label` | "Unyielding Armor" | mitigation rows | - | `rule.texts.option` required | Remove fallbacks. |
| D11 | damage-view.ts:95, 102, 109, 128, 136, 146, 166, 168, 169 | 'Mark Armor Slots' / 'Mark an Armor Slot', `Reduces severity by one per slot (${free}/${slots} free)`, 'Armor Slots', 'Mitigation (select all that apply)', `Rolled ${faces}`, `quantityPrompt ?? 'How many to spend'`, 'Applied automatically', `instead of ${n} HP`, `${input} damage → ${d} · ${sev}`, `Mark ${hp} HP` | "Mark 2 HP" | damage dialog | DUP~ ChatCards.java:615 | `texts.json damageDialog.*`; quantity prompt -> `requestAmount.prompt` required | NUM, JOIN (faces). |
| D12 | damage-view.ts:34, 220-222 | 'Physical'/'Magic', 'Take damage', `Thresholds: Minor < ${major} ≤ Major < ${severe} ≤ Severe; ${2*severe}+ marks 4 HP`, 'Damage taken' | - | damage dialog | - | `texts.json damageDialog.*` | NUM. |
| D13 | damage-view.ts:178 | confirm 'Confirm this is attack damage and you are within Close range of your available companion. ...' | - | companion intercept | - | ENTRY Ranger companion -> NEW `step.texts.confirm` on `companionIntercept` | |
| D14 | damage-view.ts:13-14 | `V1_RECOVERY` 'Not Done Yet (automatic on Severe damage)', 'Gain 1 Hope', 'Clear 1 Stress' | - | v1 Not Done Yet (brawler-juggernaut-mastery.json) | - | ENTRY: that entry's choose step options (v2 already has them) | v1 leftover. |
| D15 | mitigation-v2.ts:497, 501, 505, 514 | `` `${name}: this automation v2 source cannot run, ...` ``, `` `${name}: ${rule.label ?? rule.id} was not applied (${reason}).` ``, 'an optional damage.after rule is not offered' | - | damage.after rule failures | - | `texts.json damage.ruleNotApplied` | Reason is dev text; label falls back to rule id. |
| D16 | mitigation-v2.ts:102, 303 | `label: rule.label ?? rule.id` | "Unyielding Armor" | v2 mitigation option label | - | `rule.texts.name`/`option` required | Falls back to id. |
| D17 | damage.ts:247, 253 | `label: v2.rule?.label ?? source` / `?? v2.rule.id` | - | listed options | - | as D16 | |

## S. Rest and downtime

| id | file:line | code | example | serves | host dup | proposed home | notes |
|---|---|---|---|---|---|---|---|
| S1 | rest.ts:32-46 | move labels 'Tend to Wounds (1d4+Tier HP)', 'Clear Stress (1d4+Tier)', 'Repair Armor (1d4+Tier Armor Slots)', 'Prepare (alone): gain 1 Hope', 'Prepare (with others): gain 2 Hope', 'Tend to All Wounds (clear all HP)', 'Clear All Stress', 'Repair All Armor', 'Work on a Project' | - | core downtime moves | - | `texts.json rest.move.<id>.label` | |
| S2 | rest.ts:251-280 | report lines e.g. `` `Tend to Wounds on an ally: clears ${n} HP (1d4+${tier} = ${text}${bonusText})` `` (self/ally variants for tend, repair, *-all), 'Works on a Project', `` `${'Prepare (alone)'\|'Prepare (with others)'}: gains ${n} Hope` `` | "Clear Stress: clears 3 Stress (1d4+1 = 2+1)" | core moves | - | `texts.json rest.move.<id>.report[.self/.ally]` (+{tier} +{rolled}) | NUM; bonusText JOIN (B below). |
| S3 | rest.ts:248 | `` `, +${bonus} ${bonusNames.join(', ')}` `` | ", +2 Cooking, Gifted Performer" | `rest.move` bonus rules | - | `texts.json rest.bonus` (+{names}) | JOIN, SIGNED. |
| S4 | rest.ts:225-226 | `${source}: the host adds the crafted consumable to your inventory.`, `${source}: the host rolls for your foraged consumable.` | - | downtime craft/forage | - | `texts.json rest.craft`, `rest.forage` | |
| S5 | rest.ts:294; companion.ts:236 | `` `${pet}: clears ${n} Stress with your downtime move.` ``, `` `${pet} returns and clears 1 Stress.` `` | "Ash: clears 1 Stress with your downtime move." | companion | - | `texts.json companion.restClear`, `companion.returns` | NUM. |
| S6 | rest.ts:100-103 | `` `Extra move (${source})` ``, `` `Additional move (${move.label})` `` | "Extra move (Cooking)" | `restConfig.extraMoves`, additional moves | - | `texts.json rest.slot.extra`, `rest.slot.additional` | |
| S7 | rest.ts:330-334 | subtitle `` `${name} · ${n} downtime move${n===1?'':'s'}` ``; 'No downtime moves chosen' | "Mira · 2 downtime moves" | rest report | - | `texts.json rest.subtitle.one/many`, `rest.none` | PLURAL. |
| S8 | rest-summary.ts:9 | `` `${kind.toUpperCase()} REST` `` | "SHORT REST" | rest report head | DUP ChatCards.java:579; IDENTITY OnlineSessionServer.java:4149, 6252 (`startsWith("SHORT REST\n")`) | `texts.json report.rest.head.short/long` | IDENTITY in parser (`HEAD` regex) and host. |
| S9 | rest-v2.ts:292 | `` `spent ${spent.join(', ')}` `` | "spent 1 Hope, 1 Stress" | rest spends | DUP PassiveStatFold.java:713 ("gained "/"spent "); TextTemplates.java:109 keeps "spent" first | `texts.json report.spent` (+{cost}) | JOIN; `applyReportLines` relies on `generated[0] === costLine` (IDENTITY by equality). |
| S10 | rest-v2.ts:484, 498, 502, 507, 525 | `` `${other}: ${'cleared'\|'marked'\|'gained'} ${n} ${'Hope'\|CLEARED}` ``, `gained ${n} Hope`, `marked ${n} ..`, `cleared ${n} ..`, `` `${'gained'\|'spent'} ${n} ${label}` `` | "cleared 2 HP" | rest `change` steps (self/ally) | DUP PassiveStatFold.java:713; OnlineSessionServer.java:2829 rewrites "gained N Hope" by `replace` | `texts.json report.change.<op>` (+{track}) | IDENTITY (host string replace), PLURAL. |
| S11 | rest-v2.ts:561, 590 | `` `${'afflicted by'\|'gained'} ${effect.name}` `` (+ `${other}: ` prefix) | "gained Well Rested" | rest `applyEffect` | - | `texts.json report.effectGained/effectDebuff` | |
| S12 | rest-v2.ts:600 | `` `ended ${step.key}` `` | "ended wild-surge" | rest `removeEffect` | - | `texts.json report.effectEnded` (+{effect}) | Shows an effect KEY (not a name). |
| S13 | rest-v2.ts:619 | `` `refreshed ${n} limited feature use${n===1?'':'s'} as if after a ${through} rest` `` | "refreshed 2 limited feature uses as if after a short rest" | rest `refresh` | - | `texts.json report.refreshed.one/many` (+{period}) | PLURAL; raw `through` key ("short"/"long"). |
| S14 | rest-v2.ts:643 | `` `changed ancestry to ${ancestry} - ${feature}` `` | - | Shapeshifter downtime | - | `texts.json report.ancestryChanged` (+{ancestry} +{feature}) | |
| S15 | rest-v2.ts:672 | `` `rolled ${text} = ${total}${outcome ? `: ${outcome.text}` : ''}` `` | "rolled 1d6 = 4: Find a coin" | rest `roll` | - | `texts.json report.rolled` | |
| S16 | rest-v2.ts:721, 727 | `` `${source}: ${expr} = ${text}; ${count} results` ``, `` `${source}: ${expr} = ${text}: ${outcome}` `` | - | downtime tables | - | `texts.json rest.table.repeat`, `rest.table.result` | PLURAL ("1 results"). |
| S17 | rest-view.ts:88, 124, 144-145 | 'None', 'Self' / 'An ally (chat only)', 'Each character gets 2 downtime moves; ... Long rest: all rest abilities refresh.' (+ short) | - | rest dialog | - | `texts.json restDialog.*` | |
| S18 | view.ts:1215 | 'Short rest'/'Long rest' + titles 'Short rest: refreshes short-rest abilities and ends effects lasting until a rest' | - | sheet rest buttons | - | `texts.json rest.button.*` | |
| S19 | chat.ts:289 | 'Long rest' / 'Short rest' card heading | - | rest chat card | DUP~ ChatCards.java:579 (upper case) | `texts.json report.rest.title.*` | |

## X. Death moves

| id | file:line | code | example | serves | host dup | proposed home | notes |
|---|---|---|---|---|---|---|---|
| X1 | death.ts:24; death-view.ts:9-12 | 'Blaze of Glory', 'Avoid Death', 'Risk It All' | - | core death moves | DUP DeathMoves.java:205-207 | `texts.json death.move.<id>.title` | Two browser copies. |
| X2 | death-view.ts:14-16 | core move descriptions (blaze/avoid/risk) | "Take one final action at the GM's discretion..." | core death moves | DUP~ DeathMoves.java:271, 378 (result texts) | `texts.json death.move.<id>.description` | Long rules prose. |
| X3 | death-view.ts:17-20 | spectral / egg / battleHardened / unbreakable descriptions | "Consume one Cathartoid Egg and record your narrative transformation..." | Spectral Form (blood-hunter-order-of-the-ghost-slayer-mastery.json), Cathartoid Egg (consumables/cathartoid-egg.json), Battle-Hardened, Unbreakable (domain-cards) | DUP titles DeathMoves.java:208-211 | ENTRY: NEW `deathMove.description` (+`title`) on each entry's death-move step | Entry rules prose in code. |
| X4 | death-view.ts:41, 43, 46 | `` `${bonus.label}${bonus ? ` (+${n} Hope)` : ''}${disabled ? ` — ${reason}` : ''}` ``, 'Optional Hope spend (Blessed)', 'Spend one Mask token (+1 Hope)', 'I confirm I am wearing the mask' | - | Blessed (armor/hallowed-heroplate.json), death mask item | DUP~ DeathMoves.java:334 | ENTRY: NEW step texts on those entries; `texts.json death.bonus` | SIGNED. |
| X5 | death-view.ts:79 | `` `${c.name} - Death move` `` | "Mira - Death move" | dialog heading | DUP~ OnlineSessionServer.java:2446 ("Death move - {title}") | `texts.json death.dialogTitle` | |
| X6 | death-view.ts:115, 142-144 | `` `${hp+stress} / ${budget} recovery allocated` ``, "Won't Stay Dead" / 'Risk It All recovery', `Permanently mark one HP (${a} → ${b}). ...`, 'Clear all recoverable marked HP and Stress. Permanent HP remain marked.' | - | Risk It All recovery; Undying ("Won't Stay Dead") | - | `texts.json death.recovery.*`; ENTRY "Won't Stay Dead" -> owning entry | NUM. |
| X7 | death-view.ts:53, 66, 67, 135 | 'Enter a whole Hope spend within your available Hope.', 'Confirm you are wearing the mask before spending a token.', 'Choose whole recovery amounts...' | - | death dialog validation | - | `texts.json death.invalid.*` | |
| X8 | death-view.ts:164-165 | scars dialog prose | - | permanent scars | - | `texts.json scars.*` | Core rules prose. |

## H. Help an Ally

| id | file:line | code | example | serves | host dup | proposed home | notes |
|---|---|---|---|---|---|---|---|
| H1 | help-ally.ts:71-72 | `` `${name}: ${label}${cost ? ` (${cost})` : ' (no Hope cost)'}` ``, 'Standard help (1 Hope)' | "Bolster: Help (2 Hope)" | v2 `helpAlly` choices | - | `rule.texts.option`; `texts.json help.standard`, `help.noCost` | Label from rule label (PASS-THROUGH of surfaces choice). |
| H2 | help-ally.ts:86 | `` `Your ally receives a d${n} advantage die${' for a Spellcast action'\|' for an action roll'}, determined by your features. Help cannot aid reaction rolls. Only the highest ...` `` | - | help dialog | DUP~ HelpAllyRules.java:39 | `texts.json help.guidance.action/spellcast` (+{die}) | |
| H3 | help-ally.ts:75, 82 | 'Choose an ally', 'Help ally' | - | help dialog | - | `texts.json help.*` | |
| H4 | chat.ts:281-283 | `helpAlly.feature ?? 'Standard help'`, `` `${n} Hope spent` `` / 'No Hope spent', 'Spellcast only' | "1 Hope spent" | help chat card | DUP ChatCards.java:442-447 | `texts.json help.card.*` | NUM. |
| H5 | v2-sheet.ts:399, 640, 648 | 'Help an Ally is not available here.', 'This Help feature is no longer available. Reopen Help an Ally.', 'The ally was not helped.' | - | help | - | `texts.json help.notice.*` | |

## E. Effects list, counters, transformations, companion

| id | file:line | code | example | serves | host dup | proposed home | notes |
|---|---|---|---|---|---|---|---|
| E1 | view.ts:1644-1646 | `untilText`: 'Until dismissed', 'Until your next rest', 'Until a short rest', 'Until a long rest', 'Until the end of the scene', 'Until the end of the session', 'Permanent (edit mode removal)', 'Until removed by the DM' | "Until a long rest" | every effect's duration | - | `texts.json effect.until.<period>` | |
| E2 | view.ts:1673 | `` `${'Buff'\|'Debuff'} - ${until}${source ? ` - from ${manual ? 'sheet edit mode' : source}` : ''}` `` | "Buff - Until a long rest - from Rally" | effects list | - | `texts.json effect.line`, `effect.kind.*`, `effect.from` | |
| E3 | view.ts:1677 | `` `${remaining} / ${max} uses remaining` `` | "1 / 2 uses remaining" | DM effects with use counters | - | `texts.json effect.usesRemaining` (+{uses} {usesMax}) | Uses badges for v2 sources ("1/1 per long rest") are in automation-v2/widgets.ts: PASS-THROUGH. |
| E4 | dm-effects.ts:55-71 | tags `` `${stat} ${amount}` ``, `` `${hpSlots\|stressSlots} ${amount}` ``, `` `next ${on} roll ${amount}` `` | "evasion +1", "next attack roll +1+1d4" | DM effects (`modify`, `grant`, `rollModifier`) | DmEffectsDialog.java:28-31 (labels) | `texts.json effect.tag.stat`, `effect.tag.nextRoll` + `stat.<key>` names | SIGNED (signedDice); shows raw stat keys. |
| E5 | view.ts:1668 | `` `${m.stat.replace('trait.', '')} ${signed(m.value)}` `` | "evasion +1" | generated-weapon buff | - | as E4 | SIGNED. |
| E6 | generated-weapon.ts:23-29, 123, 128 | `STAT_LABELS`; `` `${signed} ${statLabel}` `` / `` `${statLabel} modifier` ``; `` `${parts.join(', ')} while ${weapon} is your only active weapon.` `` | "+1 Evasion while Unarmed is your only active weapon." | v2 `generatedWeapon` buff text | - | `texts.json stat.<key>`, `effect.generatedWeapon.text` (+{parts}) or NEW `generatedWeapon.texts.effect` | JOIN, SIGNED. |
| E7 | engine.ts:346-350 | stat breakdown labels 'Base', `${class} base (with level-ups)`, 'Manual override', 'No armor', `Level ${n}`, `Level ${n} x2` | "Level 3" | sheet stat tooltips | - | `texts.json stat.source.*` | Borderline chrome. |
| E8 | engine.ts:407, 431-433 | effect name 'Manual override'; rows `` `${trait} base trait` ``, 'HP slots', 'Stress slots', 'Evasion', 'Proficiency', `Armor slots: ${signed}` | "HP slots: +1" | manual override effect | - | `texts.json effect.manual.*` | IDENTITY: `key: 'Manual override'`. SIGNED. |
| E9 | vitality.ts:23 | `name: 'Vitality', source: 'Vitality'` | - | Vitality card effect | - | ENTRY Vitality card -> effect `name` | v1 path. |
| E10 | view.ts:252 | 'Marked HP locked by Volatile Toxins until your next rest' | - | Volatile Toxins (blood-hunter-order-of-the-mutant-foundation.json) | - | ENTRY: NEW `effect.lockedHpText` (or effect description) | |
| E11 | view.ts:1654-1659 | dismiss titles: 'Only the DM can remove this effect.', `Ends when ${source} is no longer your only active weapon.`, 'Enable edit mode ...', `Enable edit mode to remove ${name} and reverse its benefits.`, "Ends automatically with the granting druid's Earth aura; ...", 'This HP lock ends only when you rest.' | - | effects list | - | `texts.json effect.dismiss.*`; Earth aura -> ENTRY | ENTRY (Earth aura). |
| E12 | engine.ts:36 | `transformation?.label ?? 'Beastform'` | "Beastform" | transformation effect label | - | transformation `label` required | |
| E13 | druid-view.ts:89, 95, 108-109 | `Choose ${n} categories; mark ${s} additional Stress.`, `${trait} +${bonus} \| Evasion +${ev} \| ${range ?? 'Melee'} ${damage} physical`, 'Evolution', 'Evolution: raise one trait by +1', 'Base category' | "Agility +1 \| Evasion +2 \| Melee d8+1 physical" | Beastform/Evolution picker | - | `texts.json beastform.*`; Evolution -> ENTRY | PLURAL, SIGNED. |
| E14 | witch-view.ts:18, 28 | `Enter a whole number from 1 to ${n}.`, heading 'Enchanted Talisman' | - | Enchanted Talisman (witch-hedge-foundation.json) | - | ENTRY heading -> rule `texts.roll`/name; `texts.json amount.invalid` | |
| E15 | companion.ts:204-207, 217, 222, 250 | weapon `` `${pet.name}: ${pet.attack}` ``, feature 'Companion' + text; `${name}: marked one owner Armor Slot instead of companion Stress.`; `` `${pet}: marked 1 Stress.${' Unavailable until the start of the next long rest.'}` ``; rescue line `` `${rescue}: ${pet} rolls ${dice}; marks ${n} Stress. ${'Cleared your last HP; return to the scene.'\|'No rescue.'} Companion unavailable until the next long rest.` `` | "Ash: marked 1 Stress." | Ranger companion | - | ENTRY ranger-beastbound-foundation.json NEW companion texts; generic `texts.json companion.*` | NUM, JOIN (dice). |

## N. Failure notices (player-visible, automation-related)

| id | file:line | code | example | serves | host dup | proposed home | notes |
|---|---|---|---|---|---|---|---|
| N1 | v2-sheet.ts:267-268, 762 | PREFIX_PAID / PREFIX_PAID_PARTIAL, 'The roll was already posted.' | - | run failure notices | - | `texts.json notice.prefixPaid*` | Sentence fragments combined at runtime (hard to template). |
| N2 | v2-sheet.ts:278, 295, 383, 679, 725, 741, 1666, 1829 | `This source changed. Try again.`, `` `${label} changed. Try again.` ``, `` `${text} changed and cannot be used on this roll.` `` | - | stale-source notices | - | `texts.json notice.changed*` | |
| N3 | v2-sheet.ts:785, 868, 883, 1433, 1445, 1449, 1847-1853; view.ts:752, 2868, 2873 | `The roll was sent, but its automation costs could not be applied: ${msg}`, `Could not use ${label}: ${msg}. ${after}`, `${label} was stopped. ${after}`, `... was not applied, but the roll was already sent. Try again with the same result?`, `${view.text} was not applied.` | - | v2 run outcomes | - | `texts.json notice.*` | Embed dev error messages. |
| N4 | v2-sheet.ts:528, 648, 692, 727 | `` `${effect} is ready. Open its effect on your sheet to use its action.` ``, 'The ally was not helped.', 'The die was not rerolled.' | - | claim opens, help, rerolls | - | `texts.json notice.*` | |
| N5 | v2-sheet.ts:1639; view.ts:657-658, 671, 2890 | 'Not connected. The reroll was not sent.', `Not connected. ${paidBefore}`, 'Not connected. Nothing was spent.', 'Not connected. The roll was not sent and no costs were paid.' | - | offline sends | - | `texts.json notice.notConnected.*` | |
| N6 | v2-sheet.ts:1007, 1163 | 'A selected bonus changed. Reopen this roll dialog.', 'Checking automation options...' | - | roll dialog | - | `texts.json rollDialog.*` | |

## Pass-through only (owned by the automation-v2 auditor)

- v2-sheet.ts:22 imports `ruleAppliedLabel`, `ruleChatButtonText`, `ruleRollTitle`, `rollOptionViews`, `rollTriggerViews`, `ruleBlocker`, `ruleCost`, `resourceViews`, `costText`: the sheet/dialog show their strings unchanged (v2-sheet.ts:1096, 1294, 1772).
- `rollOptionRow`/`inlineMessage` (automation-v2/widgets.ts:191, 236): option row name/text/note, uses badges.
- `DICE_RESOURCE_NOTE`, `NESTED_OPTION_TABLE` (surfaces.ts:1218, validate.ts:10) shown at v2-sheet.ts:1344, 1500.
- `applyRest` expiry lines (engine.ts:796 `expireForRest`) come from the runtime.
- `texts.ts` `applyReportLines` keeps `costLine` first by string equality (IDENTITY).

## Skipped categories

Generic UI chrome (Cancel/Apply/Confirm/Remove buttons, aria labels, card menus, Quick Access, inventory/loadout help, trait/Experience editors, edit mode), character creation and level-up validation (rules.ts, companion.ts:114-171, mancer.ts), compendium/guide/demiplane, "Update the host to ..." version-gate messages (view.ts:2629-2639, damage-view.ts:207-208, rest-view.ts:185-228, death-view.ts:85-103), thrown developer/validation errors (`throw new Error` with diagnostics, mitigation-v2.ts/rest-v2.ts step-shape errors), console output. Not scanned (outside the listed files): attachments.ts, brawler.ts, quick-access-tray.ts, sheet-roll-event.ts, chat-action-reports.ts (no in-scope literal found by grep).
