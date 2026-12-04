// Adding, renaming, moving and removing an entry's features and spells in the Basics tab, for every category that has
// them: the entry still validates after each change, saved features keep the identity characters link them by, removing asks
// first and names the part, the Automation tab's source dropdown follows, and nothing is written while the GM changes nothing.
import { createHash } from 'node:crypto';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { installFakeDom, openDialog, settle, type FakeDom, type FakeElement } from '../test-support/fake-dom';
import { basicsTab } from './basics-tab';
import { entryChecks, validateEntry } from './checks';
import { EntryEditor } from './entry-editor';
import type { EditorHttp } from './host-api';
import { EntryModel } from './model';
import { featureIdentity, followSource, partLists, sourceOwner } from './parts';
import { testCatalogFiles as catalogFiles } from '../test-support/test-catalogs';

type Entry = Record<string, unknown>;
type Part = Record<string, unknown>;

const parts = (entry: Entry, key: string): Part[] => (Array.isArray(entry[key]) ? entry[key] : []) as Part[];
const names = (entry: Entry, key: string) => parts(entry, key).map(part => part.name);

/**
 * Entries of the shapes the test catalogs leave out (a subclass and a transformation with two features), built here so the
 * catalogs' subclass and transformation lists stay as other tests expect them.
 */
const FIXTURES: Array<{ category: string; entry: Entry }> = [
  { category: 'classes', entry: { id: 'test-parts-class-two-steps-foundation', name: 'Test Parts Class: Two Steps', kind: 'subclass',
    domains: ['Valor', 'Blade'], text: 'A subclass with two features.', parent: 'Test Parts Class', stage: 'foundation', spellcastTrait: 'Knowledge',
    features: [{ name: 'Test First Step', text: 'Permanent +1 to Evasion.', type: 'subclass',
      automation: { rules: [{ id: 'modifiers-0', trigger: { type: 'passive' }, steps: [{ type: 'modify', stat: 'evasion', value: 1 }] }] } },
    { name: 'Test Second Step', text: 'A feature without automation.', type: 'subclass' }] } },
  { category: 'transformations', entry: { id: 'test-parts-two-feature-form', name: 'Test Parts Two Feature Form', text: 'A form with two features.',
    features: [{ name: 'Test Form Gift', text: '+1 to action rolls.', automation: { rules: [{ id: 'modifiers-0',
      trigger: { type: 'roll', phase: 'before', on: 'action', activation: 'automatic', scope: 'any' }, steps: [{ type: 'rollModifier', value: 1 }],
      texts: { applied: 'Test Form Gift' } }] } },
    { name: 'Test Form Trait', text: 'A feature without automation.' }] } },
];

/** The first test catalog entry (or fixture) of a category that matches. */
function sample(category: string, test: (entry: Entry) => boolean): Entry {
  const found = [...catalogFiles(), ...FIXTURES].find(file => file.category === category && test(file.entry));
  if (!found) throw new Error(`No ${category} entry for the test`);
  return structuredClone(found.entry);
}

/**
 * The host's feature identity (CatalogFiles.featureId): an explicit `_catalogFeatureId`, otherwise Java's
 * `UUID.nameUUIDFromBytes` (MD5, version 3) of "entryId:features:index:name".
 */
function hostFeatureId(entry: Entry, feature: Part, index: number): string {
  const id = typeof feature._catalogFeatureId === 'string' ? feature._catalogFeatureId : '';
  if (id.trim()) return id;
  const bytes = createHash('md5').update(`${String(entry.id ?? '')}:features:${index}:${String(feature.name ?? '')}`, 'utf8').digest();
  bytes[6] = bytes[6] & 0x0f | 0x30;
  bytes[8] = bytes[8] & 0x3f | 0x80;
  const hex = bytes.toString('hex');
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

const atLeast = (key: string, n: number) => (entry: Entry) => parts(entry, key).length >= n;
const CASES: Array<{ label: string; category: string; key: 'features' | 'spells'; entry: () => Entry }> = [
  { label: 'a class', category: 'classes', key: 'features', entry: () => sample('classes', e => e.kind === 'class' && atLeast('features', 2)(e)) },
  { label: 'a subclass', category: 'classes', key: 'features', entry: () => sample('classes', e => e.kind === 'subclass' && atLeast('features', 2)(e)) },
  { label: 'an ancestry', category: 'ancestries', key: 'features', entry: () => sample('ancestries', atLeast('features', 2)) },
  { label: 'a community', category: 'communities', key: 'features', entry: () => sample('communities', atLeast('features', 1)) },
  { label: 'a transformation', category: 'transformations', key: 'features', entry: () => sample('transformations', atLeast('features', 2)) },
  { label: 'a grimoire', category: 'domain-cards', key: 'spells', entry: () => sample('domain-cards', atLeast('spells', 2)) },
];

describe('entry parts in Basics', () => {
  let dom: FakeDom;
  beforeEach(() => { dom = installFakeDom(); });
  afterEach(() => { vi.unstubAllGlobals(); });

  const draw = (model: EntryModel) => basicsTab({ model, live: [] }) as unknown as FakeElement;
  const body = () => dom.body as unknown as FakeElement;
  const byFocus = (root: FakeElement, key: string) => root.all().find(node => node.dataset.focus === key);
  async function type(node: FakeElement, value: string): Promise<void> { node.value = value; await node.dispatch('input'); }
  const errors = (model: EntryModel) => entryChecks(model.category, model.entry).filter(check => check.severity === 'error');

  it('computes the identity characters link a feature by, as the host does', () => {
    let checked = 0;
    for (const file of catalogFiles()) {
      parts(file.entry, 'features').forEach((feature, i) => {
        expect(featureIdentity(file.entry.id, feature, i)).toBe(hostFeatureId(file.entry, feature, i));
        checked++;
      });
    }
    expect(checked).toBeGreaterThan(0);
    const odd = { id: 'ü-1', name: 'x' };
    const feature = { name: 'Größe “quoted” 🎲' };
    expect(featureIdentity(odd.id, feature, 3)).toBe(hostFeatureId(odd, feature, 3));
    expect(featureIdentity('a', { name: 'n', _catalogFeatureId: 'kept' }, 0)).toBe('kept');
  });

  it('offers features and spells only where the category has them', () => {
    expect(partLists('classes', {})).toEqual(['features']);
    expect(partLists('ancestries', {})).toEqual(['features']);
    expect(partLists('communities', {})).toEqual(['features']);
    expect(partLists('transformations', {})).toEqual(['features']);
    expect(partLists('domain-cards', { cardType: 'Grimoire' })).toEqual(['spells']);
    expect(partLists('domain-cards', { cardType: 'Ability' })).toEqual([]);
    for (const category of ['armor', 'weapons', 'items', 'consumables']) expect(partLists(category, {})).toEqual([]);
    const card = new EntryModel('domain-cards', 'c', 'r', sample('domain-cards', e => e.cardType === 'Ability'));
    expect(draw(card).buttons('+ Add a spell')).toEqual([]);
    expect(draw(card).buttons('+ Add a feature')).toEqual([]);
  });

  for (const { label, category, key, entry } of CASES) {
    it(`adds, renames, moves and removes the ${key} of ${label}`, async () => {
      const loaded = entry();
      const model = new EntryModel(category, String(loaded.id), 'r', loaded);
      const before = names(loaded, key);
      const identities = parts(loaded, key).map((part, i) => featureIdentity(loaded.id, part, i));
      expect(validateEntry(category, model.entry)).toEqual([]);

      // Add: an empty name and text the GM must write; Save is blocked until then.
      const word = key === 'features' ? 'feature' : 'spell';
      await draw(model).buttons(`+ Add a ${word}`)[0].click();
      const n = before.length;
      const added = parts(model.entry, key)[n];
      expect(added.name).toBe('');
      expect(added.text).toBe('');
      if (key === 'features') expect(typeof added._catalogFeatureId).toBe('string');
      if (category === 'classes') expect(added.type).toBe(loaded.kind === 'subclass' ? 'subclass' : 'class');
      expect(errors(model).map(check => [check.pointer, check.message])).toEqual([
        [`/${key}/${n}/name`, 'Write the name players see.'], [`/${key}/${n}/text`, 'Write the text players see.']]);
      let root = draw(model);
      await type(byFocus(root, `/${key}/${n}/name`)!, 'Fresh Part');
      await type(byFocus(root, `/${key}/${n}/text`)!, 'Does something new.');
      expect(errors(model)).toEqual([]);
      expect(validateEntry(category, model.entry)).toEqual([]);

      // Move the new part to the top, one step at a time.
      for (let i = n; i > 0; i--) {
        root = draw(model);
        const up = byFocus(root, `/${key}/${i}#up`)!;
        expect(up.ariaLabel).toBe('Move “Fresh Part” up');
        await up.click();
        expect(validateEntry(category, model.entry)).toEqual([]);
      }
      expect(names(model.entry, key)).toEqual(['Fresh Part', ...before]);
      // Every saved feature still has the identity characters know it by.
      if (key === 'features') parts(model.entry, key).slice(1).forEach((part, i) =>
        expect(featureIdentity(model.entry.id, part, i + 1)).toBe(identities[i]));

      // Rename a saved one: it keeps its identity too.
      root = draw(model);
      await type(byFocus(root, `/${key}/1/name`)!, 'Renamed Part');
      expect(names(model.entry, key)[1]).toBe('Renamed Part');
      if (key === 'features') expect(featureIdentity(model.entry.id, parts(model.entry, key)[1], 1)).toBe(identities[0]);
      expect(validateEntry(category, model.entry)).toEqual([]);

      // Move it back down and the new part to the end again.
      root = draw(model);
      await byFocus(root, `/${key}/0#down`)!.click();
      expect(names(model.entry, key)[0]).toBe('Renamed Part');
      if (key === 'features') parts(model.entry, key).filter(part => part.name !== 'Fresh Part').forEach(part =>
        expect(identities).toContain(featureIdentity(model.entry.id, part, parts(model.entry, key).indexOf(part))));

      // Remove the new part: it asks first and names it.
      root = draw(model);
      const index = names(model.entry, key).indexOf('Fresh Part');
      await byFocus(root, `/${key}/${index}#remove`)!.click();
      await settle();
      const dialog = openDialog(body(), 'Remove “Fresh Part”?')!;
      expect(dialog.text()).toContain(key === 'features' ? 'no character has it yet' : 'lose the spell from their card');
      await dialog.buttons('Remove it')[0].click();
      await settle();
      expect(names(model.entry, key)).not.toContain('Fresh Part');
      expect(names(model.entry, key)).toHaveLength(n);
      expect(validateEntry(category, model.entry)).toEqual([]);
      expect(errors(model)).toEqual([]);

      // Saved parts can be removed too, after a confirmation that names them and, for a feature, says what characters lose.
      root = draw(model);
      const first = String(names(model.entry, key)[0]);
      await byFocus(root, `/${key}/0#remove`)!.click();
      await settle();
      const confirm = openDialog(body(), `Remove “${first}”?`)!;
      if (key === 'features') {
        expect(confirm.text()).toContain(`Characters who have “${first}” lose it the next time their sheet loads`);
        expect(confirm.text()).toContain('its uses and anything else saved for it');
      } else expect(confirm.text()).toContain('lose the spell from their card');
      await confirm.buttons('Keep it')[0].click();
      await settle();
      expect(names(model.entry, key)).toContain(first);
      const kept = parts(model.entry, key).slice(1).map((part, i) => featureIdentity(model.entry.id, part, i + 1));
      await byFocus(draw(model), `/${key}/0#remove`)!.click();
      await settle();
      await openDialog(body(), `Remove “${first}”?`)!.buttons('Remove it')[0].click();
      await settle();
      expect(names(model.entry, key)).not.toContain(first);
      expect(names(model.entry, key)).toHaveLength(n - 1);
      expect(validateEntry(category, model.entry)).toEqual([]);
      expect(errors(model)).toEqual([]);
      // The saved features after it keep the identity characters link them by.
      if (key === 'features') parts(model.entry, key).forEach((part, i) => expect(featureIdentity(model.entry.id, part, i)).toBe(kept[i]));
    });
  }

  it('warns about characters once a feature added has been saved', async () => {
    const loaded = sample('ancestries', atLeast('features', 2));
    const model = new EntryModel('ancestries', String(loaded.id), 'r', loaded);
    await draw(model).buttons('+ Add a feature')[0].click();
    model.set('/features/2/name', 'New');
    model.set('/features/2/text', 'Text.');
    const consequence = async () => {
      await byFocus(draw(model), '/features/2#remove')!.click();
      await settle();
      const dialog = openDialog(body(), 'Remove “New”?')!;
      const text = dialog.text();
      await dialog.buttons('Keep it')[0].click();
      await settle();
      return text;
    };
    expect(await consequence()).toContain('no character has it yet');
    model.saved(model.toSave(), 'r2');
    expect(await consequence()).toContain('Characters who have “New” lose it the next time their sheet loads');
    expect(names(model.entry, 'features')).toContain('New');
  });

  it('gives a new subclass or class feature its kind, and a class feature a Hope or class choice', async () => {
    const loaded = sample('classes', e => e.kind === 'class' && atLeast('features', 2)(e));
    const model = new EntryModel('classes', String(loaded.id), 'r', loaded);
    const root = draw(model);
    const kind = byFocus(root, '/features/0/type')!;
    expect(kind.value).toBe(parts(loaded, 'features')[0].type);
    kind.value = 'hope';
    await kind.dispatch('change');
    expect(model.get('/features/0/type')).toBe('hope');
    const subclass = new EntryModel('classes', 's', 'r', sample('classes', e => e.kind === 'subclass'));
    expect(byFocus(draw(subclass), '/features/0/type')).toBeUndefined();
  });

  for (const category of ['armor', 'weapons']) {
    it(`adds and removes the feature of ${category}`, async () => {
      const bare = sample(category, e => e.feature === undefined);
      const model = new EntryModel(category, String(bare.id), 'r', bare);
      await draw(model).buttons('+ Add a feature')[0].click();
      expect(model.get('/feature')).toEqual({ name: '', text: '' });
      expect(errors(model).map(check => check.pointer)).toEqual(['/feature/name', '/feature/text']);
      let root = draw(model);
      await type(byFocus(root, '/feature/name')!, 'Sturdy');
      await type(byFocus(root, '/feature/text')!, '+1 to Armor Score.');
      expect(errors(model)).toEqual([]);
      expect(validateEntry(category, model.entry)).toEqual([]);

      const featured = sample(category, e => typeof e.feature === 'object');
      const other = new EntryModel(category, String(featured.id), 'r', featured);
      const name = String((featured.feature as Part).name);
      root = draw(other);
      await byFocus(root, '/feature#remove')!.click();
      await settle();
      const dialog = openDialog(body(), `Remove “${name}”?`)!;
      expect(dialog.text()).toContain(`Characters who carry this ${category === 'armor' ? 'armor' : 'weapon'}`);
      await dialog.buttons('Remove it')[0].click();
      await settle();
      expect(other.get('/feature')).toBeUndefined();
      expect(validateEntry(category, other.entry)).toEqual([]);
      expect(draw(other).buttons('+ Add a feature')).toHaveLength(1);
    });
  }

  it('writes nothing while the GM changes nothing', () => {
    for (const file of catalogFiles()) {
      if (!['classes', 'ancestries', 'communities', 'transformations', 'domain-cards', 'armor', 'weapons'].includes(file.category)) continue;
      const model = new EntryModel(file.category, String(file.entry.id), 'r', structuredClone(file.entry));
      let writes = 0;
      model.onChange(() => writes++);
      draw(model);
      expect(writes).toBe(0);
      expect(model.dirty()).toBe(false);
      expect(errors(model)).toEqual([]);
    }
  });

  it('keeps the chosen automation on its feature or spell', () => {
    const loaded = sample('ancestries', e => parts(e, 'features').filter(part => part.automation).length >= 2);
    const model = new EntryModel('ancestries', String(loaded.id), 'r', loaded);
    const entry = model.entry;
    const owner = sourceOwner(entry, '/features/1/automation');
    model.move('/features', 1, 0);
    expect(followSource(model.entry, '/features/1/automation', owner, true)).toBe('/features/0/automation');
    model.remove('/features/0');
    expect(followSource(model.entry, '/features/0/automation', owner, true)).toBe('/features/0/automation');
    const replaced = structuredClone(model.entry);
    expect(followSource(replaced, '/features/0/automation', owner, false)).toBe('/features/0/automation');
  });
});

describe('the Automation tab follows the Basics tab', () => {
  let dom: FakeDom;
  beforeEach(() => { dom = installFakeDom(); });
  afterEach(() => { vi.unstubAllGlobals(); });

  it('updates the source dropdown as features are added, moved and removed', async () => {
    const stored = sample('ancestries', e => parts(e, 'features').length === 2 && parts(e, 'features').every(part => part.automation));
    const id = String(stored.id);
    const http: EditorHttp = async (method, url) => {
      if (url === '/api/compendium') return { status: 200, body: { categories: [{ category: 'ancestries', label: 'Ancestries', count: 1 }] } };
      if (url === '/api/compendium/ancestries') return { status: 200, body: { entries: [{ id, name: stored.name }] } };
      if (method === 'GET' && url === `/api/dm/catalog/ancestries/entries/${id}`) return { status: 200, body: { id, revision: 'r', entry: stored } };
      return { status: 404, body: { error: 'Not found' } };
    };
    const editor = new EntryEditor(http);
    await editor.start();
    const root = editor.element as unknown as FakeElement;
    dom.body.append(root);
    await editor.openEntry('ancestries', id);
    const [first, second] = names(stored, 'features').map(String);
    const tab = async (name: string) => { await root.all().find(node => node.dataset.tab === name)!.click(); };
    const dropdown = () => root.all().find(node => node.dataset.focus === '#source')!;
    const options = () => dropdown().querySelectorAll('option').map(option => option.text());

    // Pick the second feature's behaviours.
    await tab('automation');
    const pick = dropdown();
    pick.value = '/features/1/automation';
    await pick.dispatch('change');
    expect(dropdown().value).toBe('/features/1/automation');

    // Move it up in Basics: the dropdown still shows it, now first.
    await tab('basics');
    await root.all().find(node => node.dataset.focus === '/features/1#up')!.click();
    await tab('automation');
    expect(dropdown().value).toBe('/features/0/automation');
    expect(options()[0]).toContain(second);
    expect(options()[1]).toContain(first);

    // Add a feature: it appears in the dropdown; the choice stays.
    await tab('basics');
    await root.buttons('+ Add a feature')[0].click();
    await tab('automation');
    expect(options()).toHaveLength(3);
    expect(options()[2]).toContain('(no name)');
    expect(dropdown().value).toBe('/features/0/automation');

    // Pick the new one, then remove it: the dropdown goes back to the first source.
    const now = dropdown();
    now.value = '/features/2/automation';
    await now.dispatch('change');
    await tab('basics');
    await root.all().find(node => node.dataset.focus === '/features/2#remove')!.click();
    await settle();
    await openDialog(dom.body as unknown as FakeElement)!.buttons('Remove it')[0].click();
    await settle();
    await tab('automation');
    expect(options()).toHaveLength(2);
    expect(dropdown().value).toBe('/features/0/automation');
  });
});
