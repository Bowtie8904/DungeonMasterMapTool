// The Character Mancer's creation and level-up rules over the test catalogs. "Test Class" and "Test Second Class" are the
// plain classes (the second one for multiclassing), "Test Guided Class" carries a creation guide,
// "Test Stance Class" grants a generated unarmed weapon, the items flagged
// `startingKit: true` are the starting kit and the ancestries "Test Ancestry" / "Test Guarded Ancestry" grant at creation.
import { describe, expect, it } from 'vitest';
import { testEntry, testRulesData } from '../test-support/test-catalogs';
import { emptyCharacter, LevelUpRecord, multiclassesOf, normalizeSheet, TRAIT_ORDER } from './data';
import { plain } from './rich';
import { derivedStats, statBreakdown } from './engine';
import { genericGuide } from './guide';
import { additionalBackgroundFields, backgroundFields, syncBackgroundDetails } from './background';
import { updateCharacterAutomation } from './persist';
import { COMMON_BACKGROUND_FIELDS } from './data';
import { stanceCatalog } from './creation-declarations';
import { sharedText } from './text-catalog';
import {
  advancementLeft, applyLevelUp, buildCharacter, classEntries, creationProblems, emptyChoices, guideFor, levelUpCards, levelUpProblems, RulesData,
  startingCards, subclassesOf, suggestedTraits, setTransformation, starterGear, startingKitItems, startingPotion, tier1, creationAllowances,
  creationCompanionRules, creationUnarmedWeapon, elementChoices, subclassCard,
} from './rules';

const data = testRulesData();
const CLASS = 'Test Class';
const SECOND_CLASS = 'Test Second Class';
const STANCE_CLASS = 'Test Stance Class';
const GUIDED_CLASS = 'Test Guided Class';
const ANCESTRY = 'Test Other Ancestry';

const classOf = (d: RulesData, name: string) => d.classes.find(e => e.kind === 'class' && e.name === name)!;

function choicesFor(className: string, d: RulesData = data) {
  const g = guideFor(d, className);
  const ch = emptyChoices();
  ch.className = className;
  ch.subclass = subclassesOf(d, className)[0];
  const foundation = subclassCard(d, ch.subclass, 'foundation')?.features ?? [];
  ch.element = foundation.flatMap(f => elementChoices(f.automation))[0];
  const stances = foundation.flatMap(f => stanceCatalog(f.automation)).filter(s => s.tier <= 1).slice(0, 2).map(s => s.name);
  if (stances.length) ch.stances = stances;
  if (creationCompanionRules(d, ch)) ch.companion = { name: 'Ash', animal: 'Wolf', attack: 'Bite', damageType: 'phys', experiences: ['Scout', 'Loyal'] };
  ch.ancestry = ANCESTRY;
  ch.community = d.communities[0].name;
  ch.traits = suggestedTraits(g);
  ch.primary = g.primary || starterGear(d.weapons).find(e => e.weapon?.slot === 'primary' && e.weapon.burden === 'One-Handed')!.name;
  ch.secondary = g.secondary;
  ch.armor = g.armor || starterGear(d.armor)[0].name;
  ch.experiences = ['Tavern brawler', 'Bookworm'];
  ch.cards = startingCards(d, ch).slice(0, creationAllowances(d, ch).domainCards).map((e) => e.name);
  ch.name = 'Test';
  return ch;
}

describe('character mancer rules', () => {
  it('uses shared plus configured background fields for creation and optional multiclass answers', () => {
    const d = structuredClone(data);
    classOf(d, CLASS).backgroundFields = ['Instrument', 'Attire', 'instrument'];
    classOf(d, SECOND_CLASS).backgroundFields = ['Instrument', 'Patron', 'Sphere of influence', ' name '];
    const ch = { ...choicesFor(CLASS, d), backgroundDetails: { Physique: 'Tall', Instrument: 'Lute', Unknown: 'Not a field' } };
    const c = buildCharacter(d, ch);
    expect(Object.keys(c.description)).toEqual([...COMMON_BACKGROUND_FIELDS, 'Instrument']);
    expect(c.description).toMatchObject({ Physique: 'Tall', Instrument: 'Lute' });
    expect(additionalBackgroundFields(d.classes, c, [SECOND_CLASS])).toEqual(['Patron', 'Sphere of influence']);
    const rec: LevelUpRecord = { level: 5, advancements: [
      { type: 'multiclass', multiclass: { className: SECOND_CLASS, domain: classOf(d, SECOND_CLASS).domains![0], subclass: subclassesOf(d, SECOND_CLASS)[0] } },
    ], backgroundDetails: { Patron: 'The moon', Instrument: '', Unknown: 'Ignored' } };
    applyLevelUp(d, c, rec);
    expect(Object.keys(c.description)).toEqual([...COMMON_BACKGROUND_FIELDS, 'Instrument', 'Patron', 'Sphere of influence']);
    expect(c.description).toMatchObject({ Instrument: '', Patron: 'The moon', 'Sphere of influence': '' });
    expect(c.levelUps?.[0].backgroundDetails).toEqual(rec.backgroundDetails);
    syncBackgroundDetails(d.classes, c);
    expect(c.description.Patron).toBe('The moon');
  });

  it('refreshes configured fields and migrates legacy labels without losing obsolete answers', () => {
    const classes = structuredClone(data.classes);
    classOf({ ...data, classes }, SECOND_CLASS).backgroundFields = ['Patron'];
    const c = emptyCharacter('Hero');
    c.className = SECOND_CLASS;
    c.description = { Name: 'Hero', Skin: 'Brown', Body: 'Tall', Color: 'Cream', Patron: 'The sun', Custom: 'Legacy answer' };
    c.otherDetails = 'Existing prose';
    updateCharacterAutomation(c, [{ format: '', version: 1, category: 'classes', label: '', entries: classes }]);
    expect(c.description).toMatchObject({ 'Skin / Fur': 'Brown', Physique: 'Tall', Patron: 'The sun' });
    expect(c.description).not.toHaveProperty('Custom');
    expect(c.otherDetails).toBe('Existing prose\nColor: Cream\nCustom: Legacy answer');
    classOf({ ...data, classes }, SECOND_CLASS).backgroundFields = ['New field'];
    syncBackgroundDetails(classes, c);
    expect(c.description).toHaveProperty('New field', '');
    expect(c.otherDetails).toContain('Patron: The sun');
    const once = c.otherDetails;
    syncBackgroundDetails(classes, c);
    expect(c.otherDetails).toBe(once);
  });

  it('allows classes without extra fields and rejects malformed configuration explicitly', () => {
    expect(backgroundFields([{ id: 'old', name: 'Old', kind: 'class' }], ['Old'])).toEqual(COMMON_BACKGROUND_FIELDS);
    expect(() => backgroundFields([{ id: 'bad', name: 'Bad', kind: 'class', backgroundFields: [''] }], ['Bad']))
      .toThrow('backgroundFields must be a list');
  });

  it('grants every starting-kit item once with its catalog text, and a keepsake that names an item as that item', () => {
    const kit = startingKitItems(data);
    expect(kit.length).toBeGreaterThan(0);
    const keepsake = testEntry('items', 'test-plain-item');
    const c = buildCharacter(data, { ...choicesFor(CLASS), classItem: keepsake.name });
    for (const entry of [...kit, keepsake]) {
      expect(c.inventory.filter(i => i.name === entry.name), entry.name).toHaveLength(1);
      expect(c.inventory.find(i => i.name === entry.name)).toMatchObject({ name: entry.name, qty: 1, type: 'gear', note: entry.text });
    }
    expect(c.gold).toBe(10);
  });

  it('grants the consumable flagged as the chosen starting potion', () => {
    const potions = [testEntry('consumables', 'starting-potion-health'), testEntry('consumables', 'starting-potion-stamina')];
    for (const [choice, potion] of [['health', potions[0]], ['stamina', potions[1]]] as const) {
      expect(startingPotion(data, choice)).toMatchObject({ id: potion.id });
      const c = buildCharacter(data, { ...choicesFor(CLASS), potion: choice });
      expect(c.inventory.filter(i => i.name === potion.name), choice).toHaveLength(1);
      expect(c.inventory.some(i => i.name === potions[choice === 'health' ? 1 : 0].name), choice).toBe(false);
    }
  });

  it('reads the starting kit only from the flagged items', () => {
    const kit = startingKitItems(data);
    const [first] = kit;
    const renamed = { ...structuredClone(first), name: 'Test Renamed Kit Item' };
    const lookalike = { ...structuredClone(first), id: 'test-unflagged-lookalike', startingKit: undefined, text: 'Not in the kit' };
    const items = [...data.items.filter(e => e !== first), renamed];
    const c = buildCharacter({ ...data, items: [...items, lookalike] }, choicesFor(CLASS));
    expect(c.inventory.filter(i => i.name === renamed.name)).toHaveLength(1);
    expect(c.inventory.find(i => i.note === lookalike.text)).toBeUndefined();
    expect(c.inventory.some(i => i.name === first.name)).toBe(false);

    const noKit = { ...data, items: data.items.map(e => ({ ...e, startingKit: undefined })) };
    const ch = choicesFor(CLASS);
    expect(() => buildCharacter(noKit, ch)).toThrow(sharedText('mancer.problem.noStartingKit'));
    expect(creationProblems(noKit, ch)).toContain(sharedText('mancer.problem.noStartingKit'));
    expect(creationProblems(data, ch)).toEqual([]);
  });

  it('reads a class guide from its entry with gear by name, and falls back to the generic guide of texts.json', () => {
    const guide = classOf(data, GUIDED_CLASS).guide!;
    expect(guideFor(data, GUIDED_CLASS)).toEqual({
      traits: TRAIT_ORDER.map(name => guide.traits![name]),
      primary: testEntry('weapons', guide.primary!).name,
      secondary: testEntry('weapons', guide.secondary!).name,
      armor: testEntry('armor', guide.armor!).name,
      classItems: guide.classItems, background: guide.background, connections: guide.connections,
    });
    expect(guideFor(data, CLASS)).toEqual(genericGuide());
    expect(genericGuide()).toMatchObject({
      primary: '', armor: '', classItems: [sharedText('guide.classItem')],
      background: [1, 2, 3].map(n => sharedText(`guide.background.${n}`)),
      connections: [1, 2, 3].map(n => sharedText(`guide.connection.${n}`)),
    });
    expect(suggestedTraits(genericGuide())).toEqual(emptyChoices().traits);
  });

  it('suggests the class\'s generated weapon for primaryGranted and takes what a guide leaves out from the generic guide', () => {
    const d = structuredClone(data);
    classOf(d, STANCE_CLASS).guide = { primaryGranted: true, armor: 'no-such-armor', background: ['Only question?'] };
    const generic = genericGuide();
    expect(guideFor(d, STANCE_CLASS)).toEqual({
      ...generic, primary: creationUnarmedWeapon(d, { ...emptyChoices(), className: STANCE_CLASS })!.name, background: ['Only question?'],
    });
    classOf(d, CLASS).guide = { primaryGranted: true, classItems: [] };
    expect(guideFor(d, CLASS)).toEqual(generic);
  });

  it('matches a typed keepsake to its item regardless of case and apostrophes', () => {
    const item = testEntry('items', 'test-apostrophe-item');
    const typed = buildCharacter(data, { ...choicesFor(CLASS), classItem: item.name.toUpperCase().replace(/’/g, "'") });
    expect(typed.inventory.find(i => i.name === item.name)).toMatchObject({ type: 'gear', qty: 1, note: item.text });
  });

  it('applies the chosen traits and creates the chosen catalog equipment with its automation', () => {
    const primary = testEntry('weapons', 'test-restricted-weapon');
    const secondary = testEntry('weapons', 'test-linked-lantern');
    const armor = testEntry('armor', 'test-evasion-modifier-armor');
    const ch = { ...choicesFor(CLASS), primary: primary.name, secondary: secondary.name, armor: armor.name };
    expect(creationProblems(data, ch)).toEqual([]);
    const c = buildCharacter(data, ch);
    expect(c.traits.map(t => t.mod)).toEqual(TRAIT_ORDER.map(t => ch.traits[t]));
    expect(c.activeWeapons.map(w => w.name)).toEqual([primary.name, secondary.name]);
    expect(c.activeWeapons[0].automation).toEqual(primary.automation);
    expect(c.activeWeapons[1].automation).toEqual(secondary.automation);
    expect(c.activeArmor?.name).toBe(armor.name);
    expect(c.activeArmor?.automation).toEqual(armor.automation);
  });

  it('creates the generated unarmed weapon only for its class and without a secondary weapon', () => {
    const unarmed = creationUnarmedWeapon(data, choicesFor(STANCE_CLASS))!;
    const step = (classOf(data, STANCE_CLASS).features ?? []).flatMap(f => (f.automation as { rules: Array<{ steps: Array<Record<string, unknown>> }> } | undefined)?.rules ?? [])
      .flatMap(r => r.steps).find(s => s.type === 'generatedWeapon')!;
    expect(unarmed.name).toBe(step.name);
    const fists = { ...choicesFor(STANCE_CLASS), primary: unarmed.name };
    expect(creationProblems(data, fists)).toEqual([]);
    const c = buildCharacter(data, fists);
    expect(c.activeWeapons).toHaveLength(1);
    expect(c.activeWeapons[0]).toMatchObject({ name: step.name, generated: expect.any(String), trait: step.trait, range: step.range, damage: step.damage, damageType: step.damageType });

    const secondary = testEntry('weapons', 'test-starter-shield').name;
    expect(creationProblems(data, { ...fists, secondary })).toContain(`${unarmed.name} requires no other active weapons.`);
    expect(() => buildCharacter(data, { ...fists, secondary })).toThrow('requires no other active weapons');
    expect(creationProblems(data, { ...choicesFor(CLASS), primary: unarmed.name })).toContain('Choose a primary weapon.');
    const ordinary = { ...choicesFor(STANCE_CLASS), secondary };
    expect(creationProblems(data, ordinary)).toEqual([]);
    expect(buildCharacter(data, ordinary).activeWeapons.map(w => w.name)).toEqual([ordinary.primary, secondary]);
  });

  it('uses edited catalog descriptions and isolated automation, but preserves custom keepsakes', () => {
    const items = structuredClone(data.items);
    const kitItem = startingKitItems({ ...data, items })[0];
    kitItem.text = 'Host-customized kit item';
    kitItem.automation = { rules: [{ id: 'limits', trigger: { type: 'passive' }, steps: [{ type: 'counter', id: 'source', max: 2, per: 'session' }] }] };
    /** The kit item's use limit (its source counter). */
    const limit = (automation: unknown) => (automation as { rules: Array<{ steps: Array<{ max: number }> }> }).rules[0].steps[0];
    const ch = { ...choicesFor(CLASS), classItem: 'My handmade keepsake' };
    const first = buildCharacter({ ...data, items }, ch);
    const second = buildCharacter({ ...data, items }, ch);
    const granted = first.inventory.find(i => i.name === kitItem.name)!;
    expect(granted.note).toBe(kitItem.text);
    expect(granted.automation).toEqual(kitItem.automation);
    limit(granted.automation).max = 9;
    expect(limit(kitItem.automation).max).toBe(2);
    expect(limit(second.inventory.find(i => i.name === kitItem.name)!.automation).max).toBe(2);
    // Built rows carry their automation-state instance IDs (synced before the derived values).
    expect(first.inventory.find(i => i.name === ch.classItem)).toEqual({ name: ch.classItem, type: 'class item', qty: 1, instanceId: expect.any(String) });
  });

  it('builds valid level 1 characters of every test class with a subclass and every test ancestry, with v2 sources folded at creation', () => {
    let v2 = 0;
    const classes = classEntries(data).filter(cls => subclassesOf(data, cls.name).length);
    expect(classes.length).toBeGreaterThan(1);
    for (const cls of classes) for (const ancestry of data.ancestries) {
      const name = cls.name;
      const ch = { ...choicesFor(name), ancestry: ancestry.name };
      expect(creationProblems(data, ch), `${name} ${ancestry.name}`).toEqual([]);
      const c = buildCharacter(data, ch);
      for (const rows of Object.values(statBreakdown(c))) for (const row of rows) expect(row.problem, `${name} ${row.label}`).toBeUndefined();
      expect(c.level).toBe(1);
      expect(c.mancer?.done).toBe(true);
      expect(c.loadout).toHaveLength(creationAllowances(data, ch).domainCards);
      expect(c.hp.slots).toBeGreaterThan(0);
      expect(c.activeArmor).toBeTruthy();
      expect(c.traits.map((t) => t.mod).sort()).toEqual([-1, 0, 0, 1, 1, 2]);
      expect(derivedStats(c).evasion).toBeGreaterThan(0);
      v2 += [...c.features, ...c.heritage, ...c.loadout, ...c.activeWeapons, ...c.inventory]
        .filter(row => row.automation && Object.hasOwn(row.automation, 'rules')).length;
    }
    expect(v2).toBeGreaterThan(0);
  });

  it('applies ancestry creation bonuses', () => {
    const base = buildCharacter(data, choicesFor(CLASS));
    expect(buildCharacter(data, { ...choicesFor(CLASS), ancestry: 'Test Ancestry' }).hp.slots).toBe(base.hp.slots + 1);
    expect(derivedStats(buildCharacter(data, { ...choicesFor(CLASS), ancestry: 'Test Guarded Ancestry' })).evasion).toBe(derivedStats(base).evasion + 1);
  });

  it('gives at most one transformation, as heritage and not as a domain card', () => {
    const [form, other] = [testEntry('transformations', 'test-transformation'), testEntry('transformations', 'test-form-roll-trigger-transformation')];
    const ch = choicesFor(CLASS);
    ch.transformation = form.name;
    const c = buildCharacter(data, ch);
    expect(c.transformation).toBe(form.name);
    expect(c.heritage.filter((f) => f.source === `Transformation - ${form.name}`)).toHaveLength(form.features!.length);
    expect(c.loadout).toHaveLength(creationAllowances(data, ch).domainCards);
    setTransformation(data, c, other.name);
    expect(c.heritage.some((f) => f.source.includes(form.name))).toBe(false);
    expect(c.heritage.filter((f) => f.source.startsWith('Transformation - '))).toHaveLength(other.features!.length);
    expect(c.mancer?.choices?.transformation).toBe(other.name);
    setTransformation(data, c, '');
    expect(c.transformation).toBeUndefined();
    expect(c.heritage.some((f) => f.source.startsWith('Transformation - '))).toBe(false);
  });

  it('keeps the player notes when rebuilding', () => {
    const prev = emptyCharacter('x');
    prev.notes = 'keep me';
    expect(buildCharacter(data, choicesFor(CLASS), prev).notes).toBe('keep me');
  });

  it('rejects incomplete choices', () => {
    const ch = choicesFor(CLASS);
    ch.traits = { ...ch.traits, Agility: 2, Strength: 2 };
    expect(creationProblems(data, ch)).not.toEqual([]);
  });

  it('offers only the class domains at creation and tier 1 gear', () => {
    const cls = classEntries(data).find((e) => e.name === SECOND_CLASS)!;
    const cards = startingCards(data, SECOND_CLASS);
    expect(cards.length).toBeGreaterThan(0);
    expect(cards.every((e) => cls.domains!.includes(e.domain!) && e.level === 1)).toBe(true);
    expect(tier1(data.weapons)).toEqual(data.weapons.filter((e) => (e.tier ?? 1) === 1));
    expect(tier1(data.weapons).length).toBeLessThan(data.weapons.length);
  });

  it('offers only the flagged basic gear, or tier 1 gear when nothing is flagged', () => {
    expect(starterGear(data.armor)).toEqual(data.armor.filter((e) => e.starter));
    const weapons = starterGear(data.weapons);
    expect(weapons).toEqual(data.weapons.filter((e) => e.starter));
    expect(weapons.length).toBeLessThan(tier1(data.weapons).length);
    const unflagged = data.weapons.map(e => ({ ...e, starter: undefined }));
    expect(starterGear(unflagged)).toEqual(tier1(unflagged));
  });

  it('lists the sources of derived stats', () => {
    const c = buildCharacter(data, choicesFor(CLASS));
    const s = statBreakdown(c);
    expect(s.major.length).toBeGreaterThan(0);
    expect(s.armor.length).toBeGreaterThan(0);
  });

  it('strips the light markdown of the compendium', () => {
    expect(plain('**Bold** and _it_')).toBe('Bold and it');
  });

  it('normalizes stored sheets', () => {
    expect(normalizeSheet({ name: 'Old' }, 'Old').mancer?.done).toBe(true);
    expect(TRAIT_ORDER).toHaveLength(6);
  });
});

describe('level up rules', () => {
  const rec = (level: number, advancements: LevelUpRecord['advancements'], extra: Partial<LevelUpRecord> = {}): LevelUpRecord => ({
    level, advancements, ...extra,
  });

  it('levels 1 to 10 with remembered choices', () => {
    const subclass = subclassesOf(data, CLASS).find(s => subclassCard(data, s, 'specialization'))!;
    const c = buildCharacter(data, { ...choicesFor(CLASS), subclass });
    const card = (lvl: number) => levelUpCards(data, c, lvl)[0]?.name;
    const step = (level: number, adv: LevelUpRecord['advancements'], extra: Partial<LevelUpRecord> = {}) => {
      const r = rec(level, adv, { card: card(level), ...extra });
      expect(levelUpProblems(data, c, r), `level ${level}`).toEqual([]);
      applyLevelUp(data, c, r);
    };
    step(2, [{ type: 'hp' }, { type: 'evasion' }], { experience: 'Second wind' });
    expect(c.level).toBe(2);
    expect(c.experiences).toHaveLength(3);
    expect(c.proficiency.on).toBe(2);
    expect(c.hp.slots).toBe(buildCharacter(data, choicesFor(CLASS)).hp.slots + 1);
    step(3, [{ type: 'traits', traits: ['Agility', 'Strength'] }, { type: 'stress' }]);
    expect(c.traits.find((t) => t.name === 'Agility')!.marked).toBe(true);
    step(4, [{ type: 'experiences', experiences: [0, 1] }, { type: 'card', card: levelUpCards(data, c, 4)[1].name }]);
    step(5, [{ type: 'subclass' }, { type: 'hp' }], { experience: 'Veteran' });
    expect(c.traits.every((t) => !t.marked)).toBe(true);
    expect(c.proficiency.on).toBe(3);
    expect(c.levelUps).toHaveLength(4);
    expect(c.features.some((f) => f.source.startsWith('Subclass specialization'))).toBe(true);
  });

  it('rejects wrong point totals and used-up options', () => {
    const c = buildCharacter(data, choicesFor(SECOND_CLASS));
    expect(levelUpProblems(data, c, rec(2, [{ type: 'hp' }]))).toContain('Choose advancements worth two points.');
    expect(advancementLeft(c, 'proficiency', 2)).toBe(0);
    expect(advancementLeft(c, 'multiclass', 4)).toBe(0);
    expect(advancementLeft(c, 'multiclass', 5)).toBe(1);
  });

  it('supports multiclassing', () => {
    const c = buildCharacter(data, choicesFor(CLASS));
    c.level = 4;
    c.experiences.push({ name: 'a', mod: 2 });
    const sub = subclassesOf(data, SECOND_CLASS)[0];
    const domain = classOf(data, SECOND_CLASS).domains![0];
    const r = rec(5, [{ type: 'multiclass', multiclass: { className: SECOND_CLASS, domain, subclass: sub } }], { experience: 'x', card: levelUpCards(data, c, 5)[0].name });
    expect(levelUpProblems(data, c, r)).toEqual([]);
    applyLevelUp(data, c, r);
    expect(c.domains).toContain(domain);
    expect(multiclassesOf(c).map((m) => m.className)).toEqual([SECOND_CLASS]);
  });
});
