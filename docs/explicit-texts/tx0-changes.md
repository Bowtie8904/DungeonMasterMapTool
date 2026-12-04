# TX0: visible text quirks fixed (2026-12-03)

User request 2026-12-03: fix plurals, all-caps words inside sentences, differing wordings of the same message and host/browser
punctuation differences before the texts move to `texts.json` (TX2). Every distinct visible change, deduplicated; `N` is any
number other than 1. Browser = `web/src`, host = `src/main/java`.

Shared helpers: `plural`, `countText`, `pluralName`, `trackNoun`, `trackCountText`, `notEnoughTrackText`, `noUsesLeftText` in
`web/src/daggerheart/texts.ts`, mirrored by `TextTemplates.plural/countText/trackNoun/notEnoughTrack/noUsesLeft` on the host
(the three `COST_LABELS`/`TRACK_COST`/`TRACK_LINE`/`CLEARED` tables and the host `TRACK_NAMES` are gone).

Rules applied:
- Count + noun: the singular for exactly 1, the plural otherwise (0 is plural). Core track nouns: Hope, Stress, HP, permanent HP,
  companion Stress (invariant); Armor Slot/Armor Slots; Scar/Scars; gold coin/gold coins. Entity names use regular English plurals
  (`pluralName`: -y after a consonant -> -ies; -s/-x/-z/-ch/-sh -> -es; else -s).
- Resource names keep their normal case inside sentences ("Stress", "HP", "Armor Slots"), never an upper-cased key.
- One wording per message; the browser's main wording wins. No-uses blocker: "No uses left this session", "No uses left this
  scene", "No uses left until a long rest" (long-rest counters), "No uses left until a rest" (rest and short-rest counters).
  Unpayable core track: "Not enough Hope", "Not enough free Stress", "Not enough free HP", "Not enough free Armor Slots",
  "Not enough gold", "Not enough gold (N coins needed)".
- Punctuation: full sentences end with a period; fragments and labels (blocked reasons, tooltips, badges, report bullet lines,
  breakdown labels) do not. Applied where the host and the browser built the same phrase differently.

## Plurals

| Before | After | Where |
|---|---|---|
| `N Armor Slot` (costs: sheet/chat buttons, option rows, "spent …" lines, damage "Paid …") | `N Armor Slots` | surfaces.ts `costText`, operationLine spend; engine.ts `costText`; damage.ts `mitigationCostText`; rest-v2.ts spends |
| `1 gold coins` (costs) | `1 gold coin` | same |
| `N Scar` (cost) | `N Scars` | surfaces.ts |
| `cleared/marked/gained 1 Armor Slots` (report lines) | `… 1 Armor Slot` | surfaces.ts operationLine; rest-v2.ts own and ally track changes |
| host event lines `{source}: marked/cleared N Armor`, `{source}: set Armor to N` | `{source}: marked/cleared 1 Armor Slot` / `N Armor Slots`, `{source}: set Armor Slots to N` | PassiveStatFold.java |
| `Not enough gold (1 coins needed)` | `Not enough gold (1 coin needed)` | surfaces.ts, rest-v2.ts |
| `summoned N {name}s ({label})`, `{label} can hold N more {name}s.` (name + "s") | regular plural (`pluralName`) | surfaces.ts, runtime.ts `summonProblem` (maintained output unchanged: "Fate Spirits") |
| `At least 1 options are required, but only 0 available` | `At least 1 option is required, but only 0 available` | runtime.ts (shown as a blocker) |
| `At least 1 targets are required, …` | `At least 1 target is required, …` | runtime.ts |
| `At least 1 "{kind}" entities are required, …` | `At least 1 "{kind}" entity is required, …` | runtime.ts |
| `Base Proficiency: 1 dice` (weapon damage note) | `1 die` | engine.ts |
| chat breakdown row `1d8 dice` | `1d8 die` | chat.ts, ChatCards.java (JavaFX) |
| downtime table `…; 1 results` | `…; 1 result` | rest-v2.ts |
| Beastform picker `Choose 1 advantages` / `Choose 1 features` / `Choose 1 categories; …` | `Choose 1 advantage` / `1 feature` / `1 category; …` | druid-view.ts |
| companion creation hint `… ; 1 Stress slots.` | `… ; 1 Stress slot.` | mancer.ts |
| Demiplane import `Demiplane records 1 scars. …` | `Demiplane records 1 scar. …` | demiplane.ts |

## All-caps words inside sentences

| Before | After | Where |
|---|---|---|
| `Not enough free STRESS` | `Not enough free Stress` | surfaces.ts `unpayableText`, engine.ts option costs, rest-v2.ts, convert-v1.ts conditioned cost blocker |
| `Not enough free SCARS` / `PERMANENTHP` / `COMPANIONSTRESS` | `Not enough free Scars` / `permanent HP` / `companion Stress` | surfaces.ts |
| host `Not enough HOPE.` | `Not enough Hope` | OnlineSessionServer.applyFeatureCost (Help an Ally feature cost) |
| host `Not enough STRESS.` / `Not enough HP.` / `Not enough ARMOR.` | `Not enough free Stress` / `Not enough free HP` / `Not enough free Armor Slots` | same |

## One wording per message

| Before | After | Where |
|---|---|---|
| `No uses left until a rest` for a long-rest counter | `No uses left until a long rest` | surfaces.ts, mitigation-v2.ts, rest-v2.ts (via `noUsesLeftText`) |
| `No uses remaining until rest.` (Spellcast button tooltip) | the counter's `noUsesLeftText` wording | view.ts (dispatch.ts `spellcastCounterBlocker`) |
| host `No uses remaining until your next long rest.` / `… next rest.` (death move option) | `No uses left until a long rest` / the counter's wording | DeathMoves.java |
| host `This feature has no uses remaining.` | the counter's wording (`No uses left this session`, …) | OnlineSessionServer.useFeatureLimit |
| `Not enough free Stress slots` / `Not enough free HP slots` (damage dialog) | `Not enough free Stress` / `Not enough free HP` | damage.ts |
| host `Already at maximum Hope with no Stress to clear.` | `Already at maximum Hope with no available reward` (browser tooltip) | OnlineSessionServer roll reward |
| host `{weapon} is unloaded. Mark a Stress to reload it before attacking.` | `{weapon} is unloaded. Reload it first (Effects or the weapon's Reload button).` | OnlineSessionServer attack refusal |
| host Blaze of Glory result `… It critically succeeds, then cross through the veil of death.` | `… then you cross through the veil of death.` | DeathMoves.java |
| host Help an Ally message line `Helper: both characters gain +N Evasion until the end of the scene.` | `Helper armor: +N Evasion to both characters` | OnlineSessionServer standard help |

## Punctuation (host vs browser)

| Before | After | Where |
|---|---|---|
| host `Not enough Hope.` | `Not enough Hope` | DeathMoves.java (death bonus) |
| host `Not enough {resource}.` | `Not enough {resource}` | OnlineSessionServer.applyFeatureCost |
| JavaFX `Helper armor: +N Evasion to both characters.` | `Helper armor: +N Evasion to both characters` | ChatCards.java (DM) |

## Left for a decision or for later

- Headings, all upper case. Browser: written in normal case and upper-cased by CSS (`.action-banner` "Action used"/"Death
  move", `.rest-banner` "Long rest"/"Short rest", `.damage-banner`, `.damage-severity`, `.help-ally-banner` "Help an Ally"; its
  die badge "d6 advantage" is not upper-cased). DM JavaFX `ui/ChatCards.java`: literal caps "ACTION USED", "DEATH MOVE",
  "HELP AN ALLY", "d6 ADVANTAGE", "LONG REST"/"SHORT REST", "DAMAGE TAKEN", "HP MARKED", "NEW SESSION", "SCENE ENDED", severity
  via `toUpperCase`. Message-text markers (literal caps, parsed as protocol): "ACTION USED", "SHORT REST"/"LONG REST"
  (rest-summary.ts `toUpperCase`), "DAMAGE TAKEN", "NEW SESSION", "SCENE ENDED". Unchanged.
- Period on `literalTrackLine` / `ArmorFeatureRules.literalTrackLine` ("Overflowing: cleared 2 Armor Slots.") versus host event
  lines without one: browser and host already agree, and the line mirrors the catalogs' own report steps, which end with a
  period. Unchanged.
- Host `Roll total: a -> b.` (posted-roll edit) versus the browser's `changed the dice; new total N` (the rule's own roll):
  different events; unchanged. DmCustomEffects `This effect has no uses remaining.` counts the effect's own uses (no period);
  unchanged.
- Catalog texts with these quirks (not edited): `"unavailable": "Not enough hope"` (9 rules) and `"Not enough stress"` (5) in
  armor-stitcher, arcane-reflection, blink-out, book-of-illiat, confusing-aura, conjured-steeds, damnation, darkfire,
  falling-sky, forest-sprites, invigoration; `"Not enough fane"` (fane-of-the-wilds) and `"Not enough chaos"` (unleash-chaos)
  show raw resource ids; gamblers-fallacy `"spent": "handfuls of gold"` gives "1 handfuls of gold". convert-v1.ts still emits
  `Not enough hope` for these (it regenerates them). Fixed in TX0b, below.

## TX0b: maintained catalog texts

Generated by convert-v1.ts (regenerated with `npm run automation:rewrite-catalogs`) unless marked "v1 source" (edited in the
archive `catalog-v1-sources.json`, then regenerated). Count-dependent nouns use a report value (`n == 1 ? "token" : "tokens"`).

| Before | After | Where |
|---|---|---|
| `Not enough hope` / `Not enough stress` | `Not enough Hope` / `Not enough free Stress` | amount and Hope-dice blockers (armor-stitcher, arcane-reflection, blink-out, book-of-illiat, confusing-aura, conjured-steeds, damnation, darkfire, falling-sky, forest-sprites, invigoration) |
| `Not enough fane` / `Not enough chaos` | `Not enough Fane of the Wilds tokens` / `Not enough Unleash Chaos tokens` | fane-of-the-wilds, unleash-chaos |
| `1 handfuls of gold` (roll breakdown) | `1 handful of gold` (`2 handfuls of gold` unchanged) | gamblers-fallacy (new `requestChatRoll.spentOne`) |
| `Selected 2 hope.` / `stress` / `hp` | `Selected 2 Hope.` / `Stress` / `HP` | conjured-steeds, forest-sprites, invigoration (roll card), confusing-aura, siphon-essence |
| `Selected 1 fane.` | `Selected 1 Fane of the Wilds token.` / `Selected 2 Fane of the Wilds tokens.` | fane-of-the-wilds |
| `… with 1 tokens.` | `… with 1 token.` | witch-hedge-foundation (Enchanted Talisman) |
| `1 results of 4+: cleared 1 HP.` | `1 result of 4+: cleared 1 HP.` | warlock-pact-of-the-endless-foundation |
| `{source}: gained 1 Never Upstaged tokens.` | `{source}: gained 1 Never Upstaged token.` | never-upstaged |
| `Gained 1 Feed tokens (3/6).` | `Gained 1 Feed token (3/6).` | vampire |
| `Never Upstaged: spend ALL tokens` | `Never Upstaged: spend all tokens` | never-upstaged (v1 source) |
| `Sigil: roll ALL d8s` | `Sigil: roll all d8s` | sigil-of-retribution (v1 source) |
| `Use after failing a Agility Reaction Roll.` | `Use after failing an Agility Reaction Roll.` | failsafe-brigandine (v1 source) |
| `Clear 2 HP on each of up to 1 allies within Close range.` | `Clear 2 HP each on a number of allies within Close range equal to 1.` | druid-warden-of-renewal-specialization (v1 source) |

Left as is: card rules text (`text` of entries), lower-case "armor" naming the armor item ("Stitch armor"), "gold" (the
game's own lower-case currency), and test-local labels in d2c2-option-parity.test.ts.

## TX2c: browser wording for host duplicates (2026-12-04)

User decision 2026-12-04: where the browser and the host word the same message differently, the browser's wording wins. With
TX2c both read the same `texts.json` key. Every visible change:

| Before | After | Where |
|---|---|---|
| host event line for a Hope decrease: `{source}: spent N Hope` | `{source}: cleared N Hope` (`report.clear`, the browser's line of a `change clear` step) | PassiveStatFold host events (`session.started`/`scene.ended` rules) |
| host event line for a shared pool change: `{source}: {label} 3 to 0` | `{source}: spent 3 {label}` / `{source}: gained N {label}` / `{source}: set {label} to N` (`report.spend`/`report.gain`/`report.set`) | PassiveStatFold host events |

Everything else the host and the browser both build already read the same (TX0); those messages now come from one key each
(for example `track.*`, `blocked.notEnough*`, `blocked.noUses.*`, `report.gain`, `report.literal.*`, `damage.used`,
`damage.armorMarked`, `help.helperArmor`, `help.effect.*`, `death.title.*`, `death.blocked.crossed`, `roll.breakdown.*`,
`chat.reactionPrompt`, `report.effectEndedTitle`). No maintained golden or snapshot changed.

## TX3c: refusals on crafted-request paths and old tabs (2026-12-04)

Entry wording moved into the entries' data. Where a message named an entry the request does not have, or an old browser tab
sends a request without the new label, the wording changed. None of these is reachable from the current sheet and dialogs;
no maintained golden or snapshot changed for them.

| Before | After | Where |
|---|---|---|
| `Won't Stay Dead is not available for this roll.` when the character has no Won't Stay Dead source | `death.refuse.unavailable` ("This death move is not available on the character."); with a source, its declaration's `unavailable` text as before | DeathMoves.recover |
| `Won't Stay Dead; Applied recovery: ...` when the source disappears between the conversion and the recovery | `Applied recovery: ...` (no prefix: the source's `applied` text is gone) | DeathMoves.recover |
| `The Mask is not carried.` | `death.refuse.bonusUnavailable` ("This death-move bonus is not available on the character.") | DeathMoves.take, mask without a source |
| `Blessed is not available on equipped armor.` / `Blessed only applies to Risk It All.` without a Hope-spend source | `death.refuse.bonusUnavailable` | DeathMoves.take |
| an Exacting / Deadly Raptor note on a damage roll from a tab older than TX3c | no note (the request names no label) | OnlineSessionServer damage notes |
| `Brutal` / `Recursive` as the extra-dice label of a request without a weapon rule label (an old tab) | `damage.note.weaponFeature` ("Weapon feature") | OnlineSessionServer damage notes |

One maintained snapshot changed because its old value was a code literal unrelated to the test input: the three
`D2-c1 maximizeDie parity` cases in d2c1-sheet-parity.test.ts.snap now label the maximized-die note with the option's shown
name (the fixture's "Ward") instead of the fixed "Versatile Fighter". The maintained Versatile Fighter card still shows
"Versatile Fighter" (its `texts.name`).
