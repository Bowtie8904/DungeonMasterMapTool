// Demiplane import: a saved Demiplane build replayed with the local rules over the test catalogs. The fixture names test entries
// (classes, subclasses, ancestries, community, equipment, items) and test-owned level cards; class guidance comes from the
// importer's own CLASS_GUIDES table, which is keyed by class name.
import { describe, expect, it } from 'vitest';
import { recreateDemiplane, DemiplaneAncestryChoiceRequired, DemiplaneCharacter, DemiplaneSelection } from './demiplane';
import { derivedStats } from './engine';
import { stanceCatalog } from './creation-declarations';
import { RulesData, shortSubclass, subclassStageOf } from './rules';
import { CLASS_GUIDES } from './guide';
import { COMMON_BACKGROUND_FIELDS, normalizeSheet, TRAIT_ORDER } from './data';
import type { CompendiumEntry } from './compendium';
import { testCatalog, testEntry, testRulesData } from '../test-support/test-catalogs';

const entry = (category: string, id: string) => testEntry<CompendiumEntry>(category, id);
const slug = (name: string) => name.toLowerCase().replaceAll(' ', '-');

const CLASS = entry('classes', 'test-class');
const FOUNDATION = entry('classes', 'test-class-test-path-foundation');
const SECOND = entry('classes', 'test-second-class');
const SECOND_FOUNDATION = entry('classes', 'test-second-class-second-path-foundation');
const STANCE_CLASS = entry('classes', 'test-stance-class');
const STANCE_FOUNDATION = entry('classes', 'test-stance-class-stance-path-foundation');
const ANCESTRY = entry('ancestries', 'test-ancestry');
const OTHER_ANCESTRY = entry('ancestries', 'test-other-ancestry');
const COMMUNITY = entry('communities', 'test-community');
const PRIMARY = entry('weapons', 'test-blade');
const CARRIED = entry('weapons', 'test-reloading-weapon');
const ARMOR = entry('armor', 'test-armor');
const POTION = entry('consumables', 'test-healing-draught');
const PLAIN_ITEM = entry('items', 'test-plain-item');
const ALIASED = entry('items', 'test-aliased-item');
const APOSTROPHE = entry('items', 'test-apostrophe-item');
/** The multiclass domain: a domain of the second class that the first class lacks. */
const SECOND_DOMAIN = SECOND.domains!.find(domain => !CLASS.domains!.includes(domain))!;

// Test-owned domain cards in the first class's domain: two starting cards, one card per level-up and three extra cards.
const DOMAIN = CLASS.domains![0];
const STARTING = ['Test Import Start A', 'Test Import Start B'];
const regularCard = (level: number) => `Test Import Level ${level}`;
const EXTRA: Record<number, string> = { 2: 'Test Import Extra 2', 5: 'Test Import Extra 5', 8: 'Test Import Extra 8' };
const importCard = (name: string, level: number): CompendiumEntry =>
  ({ id: slug(name), name, domain: DOMAIN, level, cardType: 'Ability', recall: 0, text: '' } as CompendiumEntry);

const base = testRulesData();
const data: RulesData = {
  ...base,
  cards: [...base.cards, ...STARTING.map(name => importCard(name, 1)),
    ...Array.from({ length: 9 }, (_, i) => importCard(regularCard(i + 2), i + 2)),
    ...Object.entries(EXTRA).map(([level, name]) => importCard(name, Number(level)))],
};
const items = testCatalog('items').entries;

/** A guided class of CLASS_GUIDES with suggested traits and at least three background and two connection questions. */
const GUIDE = Object.keys(CLASS_GUIDES).find(name => CLASS_GUIDES[name].traits
  && CLASS_GUIDES[name].background.length >= 3 && CLASS_GUIDES[name].connections.length >= 2)!;
const guide = CLASS_GUIDES[GUIDE];

/** The rules data with the test class renamed (its subclasses follow), and the source's class selection renamed with it. */
function renamed(name: string, source: DemiplaneCharacter, classes = data.classes): RulesData {
  const copy = structuredClone(classes);
  copy.find(e => e.kind === 'class' && e.name === CLASS.name)!.name = name;
  copy.filter(e => e.parent === CLASS.name).forEach(e => { e.parent = name; });
  source.engines.find(e => e.key === 'class')!.args.name = name;
  return { ...data, classes: copy };
}

/** The test class with the given background fields. */
function withFields(fields: string[], classes = data.classes): CompendiumEntry[] {
  const copy = structuredClone(classes);
  copy.find(e => e.kind === 'class' && e.name === CLASS.name)!.backgroundFields = fields;
  return copy;
}

/** The custom option engine name Demiplane saves for a class field: `element-<engine key>_custom-option_<class slug>-<field>_value`. */
const classOption = (field: string, key = 'class', className = CLASS.name) => `element-${key}_custom-option_${slug(className)}-${field}_value`;

function fixture(level = 10): DemiplaneCharacter {
  const engines: DemiplaneSelection[] = [];
  const add = (name: string, key: string, args: Record<string, unknown> = {}, value?: unknown) => engines.push({ name, key, args, value });
  const field = (name: string, value: unknown, parentEngine?: string) => add(name, name, { parentEngine }, value);
  add('core/character.eng', 'root');
  // The class is named by its engine file only.
  add(`tabula/class/${slug(CLASS.name)}.eng`, 'class', { builderSection: 'class' });
  add(`tabula/subclass/${slug(shortSubclass(FOUNDATION.name))}-foundation.eng`, 'sub', { name: shortSubclass(FOUNDATION.name), sourceRow: 'class-foundation' });
  add(`tabula/ancestry/${slug(ANCESTRY.name)}.eng`, 'ancestry', { name: ANCESTRY.name });
  add(`tabula/community/${slug(COMMUNITY.name)}.eng`, 'community', { name: COMMUNITY.name });
  field('character_name', 'Imported Hero');
  field('character_level', level);
  field('trait-selection-value-2', 'presence');
  field('trait-selection-value-1', 'finesse');
  field('trait-selection-value-1-second', 'instinct');
  field('trait-selection-value-neg-1', 'strength');
  field('character_experience_0_name', 'Performer');
  field('character_experience_1_name', 'Diplomat');
  field('character_experience_2_name', 'Traveler');
  field('character_experience_3_name', 'Loremaster');
  field('character_experience_4_name', 'Hero');
  const card = (name: string, sourceRow: string, parentEngine = 'class', builderSection = 'level-up') =>
    add(`tabula/domain/${slug(name)}.eng`, name, { name, sourceRow, parentEngine, builderSection });
  for (const name of STARTING) card(name, 'class-domain-deck-cards', 'class', 'class');
  const option = (n: number, name: string, suffix = '') => {
    const key = `level-${n}-${name}${suffix}`;
    add('core/selection/level-up/generic-option/index.eng', key, { name, level: n, sourceRow: `level-${n}-level-option` });
    return key;
  };
  const traits = (n: number, a: string, b: string) => {
    const key = option(n, 'Increase Traits');
    for (const t of [a, b]) field(`character_trait_${t}_value--${key}`, 1, key);
    field(`${key}-level-up-option-increase-traits-current`, 2, key);
  };
  for (let n = 2; n <= level; n++) {
    card(regularCard(n), `level-${n}-domain-card`);
    if (n === 2 || n === 7 || n === 10) traits(n, 'presence', 'instinct');
    if (n === 4) traits(n, 'agility', 'strength');
    if (n === 2 || n === 5 || n === 8) {
      const key = option(n, 'Choose Domain Card');
      card(EXTRA[n], `${key}-choose-domain`, key);
    }
    if (n === 3) { option(n, 'Gain HP Slot'); option(n, 'Gain HP Slot', '-second'); }
    if (n === 4 || n === 10) option(n, 'Increase Evasion');
    if (n === 5 || n === 8) option(n, 'Upgrade Subclass');
    if (n === 6 || n === 9) option(n, 'Increase Proficiency');
    if (n === 7) option(n, 'Gain HP Slot');
  }
  for (const [found, key] of [[CARRIED, 'carried'], [PRIMARY, 'primary'], [ARMOR, 'armor'], [POTION, 'potion']] as const) {
    add('core/selection/equipment/starting-class/index.eng', `${key}-wrapper`, { name: found.name });
    add(`tabula/equipment/${slug(found.name)}.eng`, key, { parentEngine: `${key}-wrapper` });
  }
  add('core/selection/equipment/custom/index.eng', 'custom', { customName: PLAIN_ITEM.name });
  field('character_hand_primary_equipped-id', 'primary');
  field('character_hand_secondary_equipped-id', 'na');
  field('character_hand_both_equipped-id', 'na');
  field('armor-is-equipped', 1);
  field('character_health_current', 2);
  field('character_stress_current', 1);
  field('character_hope_current', 3);
  field('character_armor_slots_current', 1);
  field('character_gold_playtest_handfuls_current', 3);
  field('character_gold_playtest_bags_current', 1);
  field('character_gold_playtest_chests_current', 1);
  return { name: 'Imported Hero', level, summary: { class: CLASS.name, subclass: shortSubclass(FOUNDATION.name) }, engines };
}

function mixedFixture(first: string, second: string): DemiplaneCharacter {
  const source = fixture(1);
  source.engines = source.engines.filter(e => e.key !== 'ancestry');
  source.engines.push(
    { name: 'core/selection/ancestry/mixed-ancestry/index.eng', key: 'mixed', args: { sourceRow: 'heritage-ancestry' } },
    { name: 'character_ancestry_mixed-ancestry-name', key: 'custom-name', args: {}, value: 'Custom Heritage Name' },
    ...[first, second].map((name, i) => ({
      name: `tabula/ancestry-feature/${slug(name)}.eng`,
      key: `feature-${i}`, args: { name, parentEngine: 'mixed',
        sourceRow: `heritage-ancestry-features-${i === 0 ? 'top' : 'bottom'}` },
    })),
  );
  return source;
}

/** The multiclass level-up option at level 5 with the second class, its foundation and a domain (the level 5 options removed). */
function multiclassFixture(key: string, extra: Record<string, unknown> = {}): DemiplaneCharacter {
  const source = fixture(5);
  source.engines = source.engines.filter(e => !e.key.startsWith('level-5-') && e.key !== EXTRA[5]);
  const classSlug = slug(SECOND.name);
  source.engines.push(
    { name: 'core/selection/level-up/generic-option/index.eng', key: 'multi', args: { name: 'Multiclass', level: 5 } },
    { name: `tabula/class/${classSlug}.eng`, key, args: { name: SECOND.name, slug: classSlug, parentEngine: 'multi', ...extra } },
    { name: `tabula/subclass/${slug(shortSubclass(SECOND_FOUNDATION.name))}-foundation.eng`, key: 'second-foundation',
      args: { name: shortSubclass(SECOND_FOUNDATION.name), parentEngine: key, sourceRow: `${classSlug}-multiclass-subclass-choice` } },
    { name: 'core/selection/level-up/extra-domain/index.eng', key: 'second-domain',
      args: { name: SECOND_DOMAIN, parentEngine: key, sourceRow: `${classSlug}-multiclass-domain-choice` } },
  );
  return source;
}

describe('Demiplane reconstruction', () => {
  it('maps saved pronouns, appearance, notes and ordered question answers into Details and creation choices', () => {
    const source = fixture(3);
    const guided = renamed(GUIDE, source);
    const field = (name: string, value: string) => source.engines.push({ name, key: name, args: {}, value });
    field('character_details_pronoun', 'he/him');
    field('character_details_eyes', 'Emeralds holding a glint of mischief');
    field('character_details_clothes', 'Red cloth and leather tunic');
    field('character_details_body', 'Tall');
    field('character_details_color', 'Chestnut and cream');
    field('character_details_attitude', 'Mischievous');
    field('character_details_description', 'A wandering storyteller.');
    field('character_details_notes', 'Keep this\non two lines.');
    field('character_details_background-question-2--answer', 'The mentor');
    field('character_details_background-question-0--answer', 'The village elders');
    field('character_details_connection-question-1--answer', 'We disagree about magic');
    const { character: c, issues } = recreateDemiplane(source, guided, items);
    expect(c.pronouns).toBe('he/him');
    expect(c.description).toMatchObject({ Pronouns: 'he/him', Eyes: 'Emeralds holding a glint of mischief',
      Attire: 'Red cloth and leather tunic', Physique: 'Tall', 'Skin / Fur': 'Chestnut and cream', Attitude: 'Mischievous' });
    const plain = fixture(3);
    expect(Object.keys(c.description)).toEqual(Object.keys(recreateDemiplane(plain, renamed(GUIDE, plain), items).character.description));
    expect(c.description).not.toHaveProperty('Body');
    expect(c.description).not.toHaveProperty('Color');
    expect(c.otherDetails).toBe('A wandering storyteller.');
    expect(c.notes).toBe('Keep this\non two lines.');
    expect(c.backgroundQuestions).toEqual([
      `${guide.background[0]}\nThe village elders`,
      guide.background[1],
      `${guide.background[2]}\nThe mentor`,
    ]);
    expect(c.connections[1]).toBe(`${guide.connections[1]}\nWe disagree about magic`);
    expect(c.mancer?.choices).toMatchObject({ pronouns: 'he/him', description: 'A wandering storyteller.',
      background: [
        { question: guide.background[0], answer: 'The village elders' },
        { question: guide.background[1], answer: '' },
        { question: guide.background[2], answer: 'The mentor' },
      ] });
    expect(normalizeSheet(JSON.parse(JSON.stringify(c)), c.name)).toMatchObject({
      pronouns: c.pronouns, description: c.description, otherDetails: c.otherDetails,
      backgroundQuestions: c.backgroundQuestions, connections: c.connections, notes: c.notes,
    });
    expect(issues.some(issue => issue.includes('character_details'))).toBe(false);
  });

  it('reports an unavailable public portrait, but not one that was fetched successfully', () => {
    const source = fixture(1);
    source.engines.push({ name: 'character_avatar', key: 'avatar', args: {}, value: '' });
    const unavailable = recreateDemiplane({ ...source, portraitIssue: 'The portrait could not be fetched.' }, data, items);
    expect(unavailable.reportIssues).toContain('The portrait could not be fetched.');
    const available = recreateDemiplane({ ...source, portrait: 'data:image/webp;base64,YQ==' }, data, items);
    expect(available.reportIssues.some(issue => /portrait/i.test(issue))).toBe(false);
    expect(available.issues.some(issue => /portrait/i.test(issue))).toBe(false);
  });

  it('preserves saved question wording and uses numbered labels when no verified guide exists', () => {
    expect(CLASS_GUIDES[CLASS.name]).toBeUndefined();
    const source = fixture(1);
    source.engines.push(
      { name: 'character_details_background-question-2--answer', key: 'answer', args: {}, value: 'Free him from this weapon' },
      { name: 'character_details_connection-question-0--question', key: 'prompt', args: {}, value: 'Who saved you?' },
      { name: 'character_details_connection-question-0--answer', key: 'connection', args: {}, value: 'My friend' },
    );
    const c = recreateDemiplane(source, data, items).character;
    expect(c.backgroundQuestions).toEqual(['Background question 3\nFree him from this weapon']);
    expect(c.connections).toEqual(['Who saved you?\nMy friend']);
    expect(c.mancer?.choices?.background).toEqual([{ question: 'Background question 3', answer: 'Free him from this weapon' }]);
  });

  it('keeps the legacy pronouns field and rejects conflicting or malformed details', () => {
    const source = fixture(1);
    source.engines.push({ name: 'character_pronouns', key: 'pronouns', args: {}, value: 'they/them' });
    expect(recreateDemiplane(source, data, items).character.pronouns).toBe('they/them');
    source.engines.push({ name: 'character_details_pronoun', key: 'detail-pronouns', args: {}, value: 'he/him' });
    expect(() => recreateDemiplane(source, data, items)).toThrow('conflicting values');
    source.engines.pop();
    source.engines.push({ name: 'character_details_background-question-0--answer', key: 'answer', args: {}, value: 42 });
    expect(() => recreateDemiplane(source, data, items)).toThrow('is not text');
    source.engines.pop();
    source.engines.push({ name: 'character_details_background-question-100--answer', key: 'answer', args: {}, value: 'Answer' });
    expect(() => recreateDemiplane(source, data, items)).toThrow('unsupported question index');
  });

  it('imports configured class fields as narrative details without changing mechanics', () => {
    const source = fixture(1);
    const classes = withFields(['Patron', 'Sphere of influence']);
    const baseline = recreateDemiplane(source, { ...data, classes }, items).character;
    source.engines.push(
      { name: classOption('patron'), key: 'patron', args: {}, value: 'A fallen deity' },
      { name: classOption('sphere-of-influence'), key: 'sphere', args: {}, value: 'War' },
    );
    const c = recreateDemiplane(source, { ...data, classes }, items).character;
    expect(c.description).toMatchObject({ Patron: 'A fallen deity', 'Sphere of influence': 'War' });
    expect(c.features).toEqual(baseline.features);
    expect(derivedStats(c)).toEqual(derivedStats(baseline));
    const unconfigured = recreateDemiplane(source, { ...data, classes: withFields([]) }, items).character;
    expect(unconfigured.description).not.toHaveProperty('Patron');
    expect(unconfigured.description).not.toHaveProperty('Sphere of influence');
    expect(unconfigured.otherDetails).not.toContain('fallen deity');
  });

  it('maps appearance aliases, rejects conflicting aliases and never adds unknown detail fields', () => {
    const source = fixture(1);
    for (const [field, value] of [['eyes-like', 'Green'], ['body-thats', 'Tall'], ['the-color-of', 'Brown'],
      ['attitude-like', 'Cheerful'], ['favorite-food', 'Soup']])
      source.engines.push({ name: `character_details_${field}`, key: field, args: {}, value });
    const c = recreateDemiplane(source, data, items).character;
    expect(c.description).toMatchObject({ Eyes: 'Green', Physique: 'Tall', 'Skin / Fur': 'Brown', Attitude: 'Cheerful' });
    expect(c.description).not.toHaveProperty('favorite-food');
    source.engines.push({ name: 'character_details_eyes', key: 'eyes', args: {}, value: 'Blue' });
    expect(() => recreateDemiplane(source, data, items)).toThrow('conflicting values');
  });

  it('matches configured class fields by saved names and explicit labels without adding unconfigured fields', () => {
    const source = fixture(1);
    const classes = withFields(['Instrument', 'Life Motto', 'Stage Name', 'Café Style', "Traveler's Mark", 'Catchphrase', 'Sigil', 'Blank']);
    source.engines.push(
      { name: 'character_details_INSTRUMENT', key: 'instrument', args: {}, value: 'Lute' },
      { name: 'character_details_life-motto', key: 'motto', args: {}, value: 'Make them laugh' },
      { name: 'character_details_custom-1', key: 'stage', args: { name: 'STAGE_name' }, value: 'The Star' },
      { name: 'character_details_custom-2', key: 'style', args: { label: 'Café-Style' }, value: 'Bright' },
      { name: 'character_details_custom-3', key: 'phrase', args: { customName: 'Catchphrase' }, value: 'Encore!' },
      { name: `element-class_custom-option_${slug(CLASS.name).toUpperCase()}-traveler’s-mark_value`, key: 'mark', args: {}, value: 'Compass' },
      { name: classOption('id-123'), key: 'sigil', args: { label: 'Sigil' }, value: 'Star' },
      { name: classOption('instrument'), key: 'instrument-copy', args: {}, value: 'Lute' },
      { name: 'character_details_blank', key: 'blank', args: {} },
      { name: 'character_details_instrument-case', key: 'partial', args: {}, value: 'Not an instrument' },
      { name: 'character_details_favorite-food', key: 'food', args: {}, value: 'Soup' },
      { name: classOption('instrument', 'other'), key: 'other', args: {}, value: 'Not this class' },
      { name: classOption('instrument', 'class', SECOND.name), key: 'wrong-class', args: { label: 'Instrument' }, value: 'Not an option of this class' },
      { name: 'character_details_background-question-5--answer', key: 'question', args: { name: 'Instrument' }, value: 'An answer' },
      { name: 'character_details_background_question_6__answer', key: 'other-question', args: { name: 'Instrument' }, value: 'Another answer' },
    );
    const { character: c, issues, reportIssues } = recreateDemiplane(source, { ...data, classes }, items);
    expect(c.description).toMatchObject({
      Instrument: 'Lute', 'Life Motto': 'Make them laugh', 'Stage Name': 'The Star',
      'Café Style': 'Bright', "Traveler's Mark": 'Compass', Catchphrase: 'Encore!', Sigil: 'Star', Blank: '',
    });
    expect(Object.keys(c.description)).toEqual([
      ...COMMON_BACKGROUND_FIELDS, 'Instrument', 'Life Motto', 'Stage Name', 'Café Style', "Traveler's Mark", 'Catchphrase', 'Sigil', 'Blank',
    ]);
    expect(c.description).not.toHaveProperty('favorite-food');
    expect(c.mancer?.choices?.backgroundDetails).toEqual(c.description);
    expect(normalizeSheet(JSON.parse(JSON.stringify(c)), c.name).description).toEqual(c.description);
    expect(issues.some(issue => issue.includes('character_details_INSTRUMENT'))).toBe(false);
    expect(issues.some(issue => issue.includes(classOption('instrument')))).toBe(false);
    expect(issues.some(issue => issue.includes('character_details_favorite-food'))).toBe(true);
    expect(reportIssues.some(issue => /favorite.food/i.test(issue))).toBe(false);
  });

  it('imports configured fields for a matched multiclass using that class engine, without cross-class guessing', () => {
    const source = multiclassFixture('second');
    source.engines.push(
      { name: classOption('instrument'), key: 'instrument', args: {}, value: 'Lute' },
      { name: classOption('patron', 'second', SECOND.name), key: 'patron', args: {}, value: 'The moon' },
      { name: classOption('sphere-of-influence', 'second', SECOND.name), key: 'sphere', args: {}, value: 'Tides' },
      { name: classOption('instrument', 'second', SECOND.name), key: 'multi-instrument', args: {}, value: 'Lute' },
      { name: 'character_details_shared_name_value', key: 'shared', args: {}, value: 'The Wanderer' },
      { name: classOption('patron'), key: 'other-patron', args: {}, value: 'Wrong class' },
      { name: classOption('unconfigured', 'second', SECOND.name), key: 'unknown', args: {}, value: 'No row' },
    );
    const classes = withFields(['Instrument', 'Shared Name']);
    classes.find(e => e.kind === 'class' && e.name === SECOND.name)!.backgroundFields = ['Patron', 'Sphere of influence', 'instrument'];
    const { character: c, issues } = recreateDemiplane(source, { ...data, classes }, items);
    expect(c.levelUps![3].advancements).toContainEqual({ type: 'multiclass',
      multiclass: { className: SECOND.name, subclass: SECOND_FOUNDATION.name, domain: SECOND_DOMAIN } });
    expect(Object.keys(c.description)).toEqual([...COMMON_BACKGROUND_FIELDS, 'Instrument', 'Shared Name', 'Patron', 'Sphere of influence']);
    expect(c.description).toMatchObject({ Instrument: 'Lute', 'Shared Name': 'The Wanderer',
      Patron: 'The moon', 'Sphere of influence': 'Tides' });
    expect(c.mancer?.choices?.backgroundDetails).toEqual(c.description);
    expect(issues.some(issue => issue.includes(classOption('patron', 'second', SECOND.name)))).toBe(false);
    expect(issues.some(issue => issue.includes(classOption('patron')))).toBe(true);
    expect(c.description).not.toHaveProperty('Unconfigured');

    source.engines.find(e => e.key === 'multi-instrument')!.value = 'Harp';
    expect(() => recreateDemiplane(source, { ...data, classes }, items)).toThrow('conflicting values for "Instrument"');
    source.engines.find(e => e.key === 'multi-instrument')!.value = 'Lute';
    source.engines.find(e => e.key === 'second-domain')!.args.name = 'Not a domain';
    const unresolved = recreateDemiplane(source, { ...data, classes }, items).character;
    expect(unresolved.description).not.toHaveProperty('Patron');
    expect(unresolved.description).not.toHaveProperty('Sphere of influence');
  });

  it('rejects conflicting and ambiguous matching field names instead of choosing a value', () => {
    const source = fixture(1);
    let classes = withFields(['Instrument', 'Motto']);
    source.engines.push(
      { name: 'character_details_instrument', key: 'detail', args: {}, value: 'Lute' },
      { name: classOption('instrument'), key: 'class-detail', args: {}, value: 'Harp' },
    );
    expect(() => recreateDemiplane(source, { ...data, classes }, items)).toThrow(/conflicting values for "Instrument".*Nothing was imported/);
    source.engines.find(e => e.key === 'class-detail')!.value = '';
    expect(() => recreateDemiplane(source, { ...data, classes }, items)).toThrow('conflicting values for "Instrument"');
    source.engines = source.engines.filter(e => e.key !== 'class-detail');
    source.engines.find(e => e.key === 'detail')!.args.label = 'Motto';
    expect(() => recreateDemiplane(source, { ...data, classes }, items)).toThrow(/matches multiple configured fields.*Instrument.*Motto/);

    classes = withFields(['Instrument', 'Instrument Value']);
    source.engines.find(e => e.key === 'detail')!.name = 'character_details_instrument_value';
    source.engines.find(e => e.key === 'detail')!.args = {};
    expect(() => recreateDemiplane(source, { ...data, classes }, items)).toThrow('matches multiple configured fields');

    classes = withFields(['Café', 'Café']);
    source.engines.find(e => e.key === 'detail')!.name = 'character_details_café';
    source.engines.find(e => e.key === 'detail')!.args = {};
    expect(() => recreateDemiplane(source, { ...data, classes }, items)).toThrow('matches multiple configured fields');
  });

  it('preserves configured labels that are also JavaScript object property names', () => {
    const source = fixture(1);
    const classes = withFields(['__proto__', 'constructor']);
    source.engines.push(
      { name: 'character_details___proto__', key: 'proto', args: {}, value: 'A label' },
      { name: 'character_details_constructor', key: 'constructor', args: {}, value: 'Another label' },
    );
    const c = recreateDemiplane(source, { ...data, classes }, items).character;
    expect(Object.getOwnPropertyDescriptor(c.description, '__proto__')?.value).toBe('A label');
    expect(Object.getOwnPropertyDescriptor(c.description, 'constructor')?.value).toBe('Another label');
    expect(Object.getPrototypeOf(c.description)).toBe(Object.prototype);
  });

  it.each([null, 42, false, {}, []])('rejects a matching class-specific value that is not text (%s)', value => {
    const source = fixture(1);
    source.engines.push({ name: classOption('instrument'), key: 'bad', args: {}, value });
    expect(() => recreateDemiplane(source, { ...data, classes: withFields(['Instrument']) }, items)).toThrow(/Instrument.*not text.*Nothing was imported/);
    expect(() => recreateDemiplane(source, { ...data, classes: withFields([]) }, items)).not.toThrow();
  });

  it('reconstructs the linked mixed ancestry from the ordered selected features, not its custom name', () => {
    const [first, second] = [ANCESTRY.features![0].name, OTHER_ANCESTRY.features![1].name];
    const { character: c, issues } = recreateDemiplane(mixedFixture(first, second), data, items);
    expect(c.ancestry).toBe(`${ANCESTRY.name} / ${OTHER_ANCESTRY.name}`);
    expect(c.heritage.filter(f => f.source.startsWith('Ancestry - ')).map(f => f.name)).toEqual([first, second]);
    expect(c.mancer?.choices?.ancestry).toBe(ANCESTRY.name);
    expect(c.mancer?.choices?.ancestry2).toBe(OTHER_ANCESTRY.name);
    expect(issues.some(issue => [/mixed-ancestry/, ...[first, second].map(name => new RegExp(slug(name), 'i'))].some(pattern => pattern.test(issue)))).toBe(false);
  });

  it('requires explicit valid choices for each ambiguous ancestry feature', () => {
    // A second ancestry with the same features makes both features ambiguous.
    const twin = { ...structuredClone(ANCESTRY), id: 'test-twin-ancestry', name: 'Test Twin Ancestry' };
    const twins: RulesData = { ...data, ancestries: [...data.ancestries, twin] };
    const [first, second] = ANCESTRY.features!.map(f => f.name);
    const source = mixedFixture(first, second);
    expect(() => recreateDemiplane(source, twins, items)).toThrow(DemiplaneAncestryChoiceRequired);
    try { recreateDemiplane(source, twins, items); } catch (e) {
      expect(e).toMatchObject({ position: 0, feature: first, candidates: [ANCESTRY.name, twin.name] });
    }
    try { recreateDemiplane(source, twins, items, { 0: twin.name }); } catch (e) {
      expect(e).toMatchObject({ position: 1, feature: second, candidates: [ANCESTRY.name, twin.name] });
    }
    const c = recreateDemiplane(source, twins, items, { 0: twin.name, 1: ANCESTRY.name }).character;
    expect(c.ancestry).toBe(`${twin.name} / ${ANCESTRY.name}`);
    expect(c.heritage.filter(f => f.source.startsWith('Ancestry - ')).map(f => f.name)).toEqual([first, second]);
    expect(() => recreateDemiplane(source, twins, items, { 0: OTHER_ANCESTRY.name })).toThrow('invalid ancestry choice');
  });

  it('rejects missing, unknown, conflicting and duplicate mixed-ancestry selections', () => {
    const first = ANCESTRY.features![0].name;
    const source = mixedFixture(first, OTHER_ANCESTRY.features![1].name);
    source.engines.find(e => e.key === 'feature-0')!.args.parentEngine = 'other';
    expect(() => recreateDemiplane(source, data, items)).toThrow('missing first feature');
    source.engines.find(e => e.key === 'feature-0')!.args.parentEngine = 'mixed';
    source.engines.find(e => e.key === 'feature-0')!.args.name = 'Unknown feature';
    expect(() => recreateDemiplane(source, data, items)).toThrow('no matching local ancestry');
    source.engines.find(e => e.key === 'feature-0')!.args.name = first;
    source.engines.push({ ...source.engines.find(e => e.key === 'feature-0')! });
    expect(() => recreateDemiplane(source, data, items)).toThrow('multiple saved selections');
    source.engines.pop();
    source.engines.push({ name: `tabula/ancestry/${slug(ANCESTRY.name)}.eng`, key: 'standard', args: { name: ANCESTRY.name } });
    expect(() => recreateDemiplane(source, data, items)).toThrow('conflicting standard and mixed');
  });

  it('uses suggested class traits and then replays level-up increases, ignoring inactive manual choices', () => {
    const source = fixture(2);
    const guided = renamed(GUIDE, source);
    source.engines.push({ name: 'use-suggested-traits', key: 'suggested', args: { parentEngine: 'class' }, value: 1 });
    const { character: c, issues } = recreateDemiplane(source, guided, items);
    const suggested = guide.traits!;
    expect(c.mancer?.choices?.traits).toEqual(Object.fromEntries(TRAIT_ORDER.map((trait, i) => [trait, suggested[i]])));
    // Level 2 raises Presence and Instinct.
    expect(c.traits.map(t => t.mod)).toEqual(TRAIT_ORDER.map((trait, i) => suggested[i] + (trait === 'Presence' || trait === 'Instinct' ? 1 : 0)));
    expect(issues.some(issue => issue.includes('use-suggested-traits'))).toBe(false);
    source.engines = source.engines.filter(e => !e.name.startsWith('trait-selection-value'));
    expect(recreateDemiplane(source, guided, items).character.traits).toEqual(c.traits);
    source.engines.find(e => e.key === 'suggested')!.value = 0;
    expect(() => recreateDemiplane(source, guided, items)).toThrow('trait-selection-value-2');
  });

  it('imports a stance subclass with its saved forms', () => {
    const source = fixture(1);
    Object.assign(source.engines.find(e => e.key === 'class')!, { name: `tabula/class/${slug(STANCE_CLASS.name)}.eng` });
    Object.assign(source.engines.find(e => e.key === 'sub')!.args, { name: shortSubclass(STANCE_FOUNDATION.name) });
    const forms = STANCE_FOUNDATION.features!.flatMap(f => stanceCatalog(f.automation)).filter(stance => stance.tier === 1).slice(0, 2).map(stance => stance.name);
    expect(forms).toHaveLength(2);
    for (const name of forms) source.engines.push({
      name: `tabula/unique-element/${slug(name)}.eng`, key: name,
      args: { name, parentEngine: 'sub', sharedSelectionPoolID: 'martial-artist-form' },
    });
    const c = recreateDemiplane(source, data, items).character;
    expect(c.className).toBe(STANCE_CLASS.name);
    expect(c.knownStances).toEqual(forms);
    expect(c.features.some(f => f.automation && Object.hasOwn(f.automation, 'rules') && stanceCatalog(f.automation).length)).toBe(true);
    expect(c.mancer?.done).toBe(true);
    source.engines.find(e => e.key === forms[0])!.args.name = 'Unknown form';
    expect(() => recreateDemiplane(source, data, items)).toThrow('Unknown form');
    source.engines = source.engines.filter(e => e.args.sharedSelectionPoolID !== 'martial-artist-form');
    expect(() => recreateDemiplane(source, data, items)).toThrow('Choose 2');
  });

  it('never substitutes generic suggested traits for an unsupported class', () => {
    const source = fixture(1);
    source.engines.push({ name: 'use-suggested-traits', key: 'suggested', args: {}, value: 1 });
    expect(() => recreateDemiplane(source, data, items)).toThrow(`suggested allocation for "${CLASS.name}"`);
  });

  it('replays the complete level 10 build, named cards, features, equipment and resources', () => {
    const start = recreateDemiplane(fixture(1), data, items).character;
    const { character: c, issues } = recreateDemiplane(fixture(), data, items);
    expect(c.mancer?.done).toBe(true);
    expect(c.testingCharacter).not.toBe(true);
    expect(c.level).toBe(10);
    expect(c.className).toBe(CLASS.name);
    expect(c.subclass).toBe(shortSubclass(FOUNDATION.name));
    expect(subclassStageOf(c)).toBe('mastery');
    expect(c.levelUps).toHaveLength(9);
    expect(c.levelUps![0].advancements).toEqual([{ type: 'traits', traits: ['Presence', 'Instinct'] }, { type: 'card', card: EXTRA[2] }]);
    expect(c.levelUps![1].advancements).toEqual([{ type: 'hp' }, { type: 'hp' }]);
    // Three Hit Point slots from level-ups (two at level 3, one at level 7).
    expect(c.hp.slots).toBe(start.hp.slots + 3);
    expect(c.hp.on).toBe(2);
    expect(c.stress.on).toBe(1);
    expect(c.hope.on).toBe(3);
    // Tier 4 Proficiency plus two increases.
    expect(c.proficiency.on).toBe(6);
    // Presence 2 at creation and raised at levels 2, 7 and 10; Agility raised once at level 4.
    expect(c.traits.find(t => t.name === 'Presence')?.mod).toBe(5);
    expect(c.traits.find(t => t.name === 'Agility')?.mod).toBe(1);
    expect(c.experiences).toHaveLength(5);
    expect(c.features.filter(f => f.source.startsWith('Subclass mastery'))).not.toHaveLength(0);
    expect(c.heritage.some(f => f.source.startsWith(`Community - ${COMMUNITY.name}`))).toBe(true);
    expect([...c.loadout, ...c.vault]).toHaveLength(14);
    expect(c.loadout).toHaveLength(5);
    expect(c.vault.some(card => card.name === regularCard(10))).toBe(true);
    expect(c.activeWeapons.map(w => w.name)).toEqual([PRIMARY.name]);
    expect(c.carriedWeapons.map(w => w.name)).toEqual([CARRIED.name]);
    expect(c.activeArmor?.name).toBe(ARMOR.name);
    expect(c.inventory.find(item => item.name === POTION.name)?.automation).toBeTruthy();
    // 3 handfuls, 1 bag and 1 chest.
    expect(c.gold).toBe(1130);
    // Two Evasion increases (levels 4 and 10).
    expect(c.evasion).toBe(start.evasion + 2);
    expect(issues.filter(issue => /Level \d+:|Not transferred:/.test(issue))).toEqual([]);
    expect(issues.some(issue => issue.includes('loadout'))).toBe(true);
  });

  it('normalizes names but never chooses an ambiguous or missing core identity', () => {
    const source = fixture(1);
    source.engines.find(e => e.key === 'ancestry')!.args.name = `  ${ANCESTRY.name.toUpperCase()} `;
    expect(recreateDemiplane(source, data, items).character.ancestry).toBe(ANCESTRY.name);
    expect(() => recreateDemiplane(source, { ...data, ancestries: [...data.ancestries, ANCESTRY] }, items))
      .toThrow('matches multiple');
    source.engines.find(e => e.key === 'ancestry')!.args.name = 'Homebrew ancestry';
    expect(() => recreateDemiplane(source, data, items)).toThrow('Nothing was imported');
  });

  it('replays Experience increases using saved per-advancement Experience indices', () => {
    const start = recreateDemiplane(fixture(1), data, items).character;
    const source = fixture(3);
    source.engines = source.engines.filter(e => !e.key.startsWith('level-3-Gain HP Slot'));
    source.engines.push({ name: 'core/selection/level-up/generic-option/index.eng', key: 'experiences',
      args: { name: 'Increase Experiences', level: 3 } });
    for (const index of [0, 2]) source.engines.push({
      name: `character_experience_${index}_value--experiences`, key: `experience-${index}`,
      args: { parentEngine: 'experiences' }, value: 1,
    });
    source.engines.push({ name: 'core/selection/level-up/generic-option/index.eng', key: 'stress',
      args: { name: 'Gain Stress Slot', level: 3 } });
    const { character: c, issues } = recreateDemiplane(source, data, items);
    expect(c.experiences.map(e => e.mod)).toEqual([3, 2, 3]);
    expect(c.stress.slots).toBe(start.stress.slots + 1);
    expect(c.levelUps![1].advancements[0]).toEqual({ type: 'experiences', experiences: [0, 2] });
    expect(issues.some(issue => issue.includes('Increase Experiences'))).toBe(false);
  });

  it('matches multiclass class, domain and foundation by name without changing the original class', () => {
    const { character: c, issues } = recreateDemiplane(multiclassFixture('second', { multiclassed: '1' }), data, items);
    expect(c.className).toBe(CLASS.name);
    expect(c.domains).toContain(SECOND_DOMAIN);
    expect(c.levelUps![3].advancements).toEqual([{ type: 'multiclass',
      multiclass: { className: SECOND.name, subclass: SECOND_FOUNDATION.name, domain: SECOND_DOMAIN } }]);
    expect(c.features.some(f => f.source.startsWith(`Multiclass ${SECOND.name} - ${shortSubclass(SECOND_FOUNDATION.name)} foundation`))).toBe(true);
    expect(issues.some(issue => /multiclass/i.test(issue) || (/Not transferred/.test(issue)
      && [slug(SECOND.name), SECOND_DOMAIN.toLowerCase()].some(name => issue.toLowerCase().includes(name))))).toBe(false);
  });

  it('describes unmatched cards/items, unsupported advancements/state and limits without guessing', () => {
    const source = fixture(3);
    source.engines.find(e => e.key === regularCard(3))!.args.name = 'Unknown domain';
    source.engines.find(e => e.key === 'carried-wrapper')!.args.name = 'Custom weapon';
    source.engines.push({ name: 'character_custom_bonus', key: 'bonus', args: {}, value: 7 });
    source.engines.find(e => e.key === 'level-3-Gain HP Slot-second')!.args.name = 'New advancement';
    source.engines.find(e => e.name === 'character_hope_current')!.value = 100;
    const { character: c, issues, reportIssues } = recreateDemiplane(source, data, items);
    expect(c.inventory.some(item => item.name === 'Custom weapon')).toBe(true);
    expect(c.carriedWeapons).toEqual([]);
    expect(c.hope.on).toBe(c.hope.slots);
    expect(issues.join('\n')).toMatch(/Unknown domain/);
    expect(issues.join('\n')).toMatch(/New advancement.*not a supported advancement/);
    expect(issues.join('\n')).toMatch(/character_custom_bonus/);
    expect(issues.join('\n')).toMatch(/saved value 100/);
    expect(reportIssues).toEqual([
      'Feature or card "Unknown domain" was not found in the compendium.',
      'Item quantities could not be verified. Each item was imported as one; review quantities.',
    ]);
  });

  it('fails safely for unreadable creation data and never mutates its inputs or shared catalogs', () => {
    const source = fixture(1);
    const snapshot = JSON.stringify({ source, data });
    recreateDemiplane(source, data, items);
    expect(JSON.stringify({ source, data })).toBe(snapshot);
    source.engines.find(e => e.key === STARTING[0])!.args.name = 'Missing starting card';
    expect(() => recreateDemiplane(source, data, items)).toThrow('Starting domain cards');
    source.engines = source.engines.filter(e => e.name !== 'trait-selection-value-2');
    expect(() => recreateDemiplane(source, data, items)).toThrow('Starting traits');
  });

  it('resolves equipment independently of source order and rejects unsafe currency totals', () => {
    const source = fixture(1);
    source.engines.sort((a, b) => Number(b.key === 'armor') - Number(a.key === 'armor'));
    const result = recreateDemiplane(source, data, items);
    expect(result.character.activeWeapons.map(e => e.name)).toEqual([PRIMARY.name]);
    expect(result.issues.some(issue => issue.includes('could not be matched to imported equipment'))).toBe(false);
    source.engines.find(e => e.name === 'character_gold_playtest_chests_current')!.value = Number.MAX_SAFE_INTEGER;
    expect(() => recreateDemiplane(source, data, items)).toThrow('too large to import safely');
  });

  it('preserves starting gold only when saved gold is absent, including explicit zero and partial saves', () => {
    const source = fixture(1);
    source.engines = source.engines.filter(e => !e.name.startsWith('character_gold_playtest_'));
    expect(recreateDemiplane(source, data, items).character.gold).toBe(10);
    source.engines.push({ name: 'character_gold_playtest_handfuls_current', key: 'gold', args: {}, value: 0 });
    expect(recreateDemiplane(source, data, items).character.gold).toBe(0);
    source.engines[source.engines.length - 1].value = 2;
    expect(recreateDemiplane(source, data, items).character.gold).toBe(20);
    source.engines[source.engines.length - 1].value = -1;
    expect(() => recreateDemiplane(source, data, items)).toThrow('Invalid saved gold');
  });

  it('matches custom items by name, then by the spellings their catalog aliases list, and never guesses an ambiguous name', () => {
    const source = fixture(1);
    const spelling = ALIASED.aliases![0].toUpperCase();
    source.engines.push({ name: 'core/selection/equipment/custom/index.eng', key: 'aliased', args: { customName: spelling } });
    const result = recreateDemiplane(source, data, items);
    expect(result.character.inventory.find(e => e.name === ALIASED.name)).toMatchObject({ qty: 1, type: 'gear', note: ALIASED.text });
    expect(result.issues.some(issue => issue.includes(`Custom item "${spelling}"`))).toBe(false);
    // No alias lists the spelling: it is a custom item.
    const bare = items.map(e => e.id === ALIASED.id ? { ...e, aliases: undefined } : e);
    expect(recreateDemiplane(source, data, bare).issues.join('\n')).toContain(`Custom item "${spelling}"`);
    // Two entries with the alias: no match is guessed.
    const duplicate = [...items, { ...ALIASED, id: 'test-aliased-copy' }];
    expect(recreateDemiplane(source, data, duplicate).issues.join('\n')).toContain('ambiguous catalog name');
    // An entry named exactly as saved wins over an alias.
    const exact = [...items, { id: 'test-exact-spelling', name: ALIASED.aliases![0], text: 'Exact entry' }];
    expect(recreateDemiplane(source, data, exact).character.inventory.find(e => e.name === ALIASED.aliases![0])?.note).toBe('Exact entry');
  });

  it('reads the hard-coded legacy rope spelling until the catalog lists aliases', () => {
    // The importer's one built-in spelling (demiplane.ts itemMatches): "50ft of Rope" reads the item named "50 feet of rope".
    const source = fixture(1);
    source.engines.push({ name: 'core/selection/equipment/custom/index.eng', key: 'rope', args: { customName: '50ft of Rope' } });
    const rope = { id: 'test-legacy-rope', name: '50 feet of rope', text: 'Legacy rope' };
    // The only item of that name (whatever the test items call their rope).
    const result = recreateDemiplane(source, data, [...items.filter(e => e.name.toLowerCase() !== rope.name), rope]);
    expect(result.character.inventory.find(e => e.name === rope.name)).toMatchObject({ qty: 1, type: 'gear', note: rope.text });
    expect(result.character.inventory.some(e => e.name === '50ft of Rope')).toBe(false);
    expect(result.issues.join('\n')).not.toContain('Custom item');
  });

  it('matches item names regardless of typographic apostrophes and case', () => {
    const source = fixture(1);
    const saved = APOSTROPHE.name.replace('’', '\'').toUpperCase();
    expect(saved).not.toBe(APOSTROPHE.name);
    source.engines.push({ name: 'core/selection/equipment/custom/index.eng', key: 'keepsake', args: { customName: saved } });
    const result = recreateDemiplane(source, data, items);
    expect(result.character.inventory.find(e => e.name === APOSTROPHE.name)).toMatchObject({ qty: 1, type: 'gear', note: APOSTROPHE.text });
    expect(result.issues.some(issue => issue.includes('Custom item'))).toBe(false);
  });
});
