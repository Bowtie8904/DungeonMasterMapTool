// Task CE7: the "When" part reads as a sentence with dropdowns in it, one per kind of behaviour; every trigger field stays
// reachable (in the sentence or under "More settings"), and changing a dropdown in the sentence writes the trigger.
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { installFakeDom, type FakeElement } from '../automation-v2/test-dom';
import { automationTab } from './automation-tab';
import { TRIGGERS } from './descriptors';
import { EntryModel } from './model';

type Json = Record<string, unknown>;

function draw(trigger: Json, expert = false) {
  const entry = { id: 'test-card', name: 'Test Card', automation: { rules: [{ id: 'r1', label: 'Test', trigger, steps: [] }] } };
  const model = new EntryModel('domain-cards', 'test-card', 'rev', entry);
  const redraw = () => automationTab({ model, expert, setExpert: () => {}, expanded: new Set(['/automation/rules/0']) as never,
    source: '/automation', setSource: () => {}, live: [], refresh: () => {} }) as unknown as FakeElement;
  return { model, redraw };
}

const sentence = (root: FakeElement) => root.querySelector('.ee-when-sentence')!;
const control = (root: FakeElement, key: string) => root.all().find(node => node.dataset.focus === `/automation/rules/0/trigger/${key}`);
const inMoreSettings = (node: FakeElement) => { for (let at: FakeElement | null = node; at; at = at.parent) if (at.tag === 'details') return true; return false; };
/** The sentence's text with each dropdown read as its chosen option. */
function read(node: FakeElement): string {
  if (node.tag === 'select') return `[${node.all().find(item => item.tag === 'option' && item.value === node.value)?.text() ?? ''}]`;
  if (node.tag === 'input' && node.type === 'checkbox') return node.checked ? '[x]' : '[ ]';
  return node.children.map(child => typeof child === 'string' ? child : read(child)).join('');
}

describe('CE7 "When" sentence', () => {
  beforeEach(() => { installFakeDom(); });
  afterEach(() => { vi.unstubAllGlobals(); });

  it('reads each kind of behaviour as a sentence', () => {
    const cases: Array<[Json, string]> = [
      [{ type: 'passive' }, 'It is always on while the character has this.'],
      [{ type: 'action', timing: 'downtime', visibility: 'sheet' }, 'The player presses its button [as a downtime move], [on the character sheet].'],
      [{ type: 'roll', phase: 'before', on: 'damage', activation: 'optional', defaultOn: true, scope: 'sourceWeapon' },
        '[Before] [you make] [a damage roll] [with this weapon], it is [a choice the player may take] ([x]ticked at first).'],
      [{ type: 'roll', phase: 'after', on: 'attack', activation: 'automatic', audience: 'ally' },
        '[After] [an ally makes] [an attack roll] [with or without a weapon], it is [something that always happens].'],
      [{ type: 'event', event: 'damage.before', activation: 'optional' },
        'It happens [when you are about to take damage], and it is [a choice the player may take] ([ ]ticked at first).'],
      [{ type: 'event', event: 'session.started' }, 'It happens [when a session starts].'],
      [{ type: 'claim', exclusive: true }, 'Another character claims it from a chat report this entry posted. [x]Only one character can claim it. [ ]Only the character who posted the report can claim it.'],
    ];
    for (const [trigger, words] of cases) expect(read(sentence(draw(trigger).redraw())), String(trigger.type)).toBe(words);
    const watch = sentence(draw({ type: 'watch', condition: { expr: 'actor.level >= 5' }, edge: 'exit' }).redraw());
    expect(read(watch)).toMatch(/^It happens as soon as .*your level is at least 5.* \[stops being true\]\.$/);
  });

  it('keeps every trigger field reachable: in the sentence or under "More settings"', () => {
    const full: Record<string, Json> = {
      action: { type: 'action', timing: 'action', visibility: 'both', offer: true },
      roll: { type: 'roll', phase: 'after', on: 'any', activation: 'optional', audience: 'self', scope: 'any', defaultOn: false, section: 'result',
        repeatable: true, group: 'g', groupScope: 'source' },
      event: { type: 'event', event: 'session.started', activation: 'automatic', defaultOn: true },
      watch: { type: 'watch', condition: { expr: 'true' }, edge: 'enter', given: { expr: 'true' } },
      claim: { type: 'claim', exclusive: true, sourceOnly: true, invitedBy: 'card:Test', opens: { effect: 'e', feature: 0, rule: 'r' } },
    };
    for (const [type, trigger] of Object.entries(full)) {
      const root = draw(trigger).redraw();
      for (const key of Object.keys(TRIGGERS[type as keyof typeof TRIGGERS].fields)) {
        const where = `${type}.${key}`;
        const found = control(root, key) ?? root.all().find(node => node.dataset.field === key
          || node.dataset.focus?.startsWith(`/automation/rules/0/trigger/${key}/`));
        // Formulas and groups have no single control of their own in the normal view; their row is named instead.
        const named = root.querySelectorAll('.ee-field-name').some(node => node.text() === TRIGGERS[type as keyof typeof TRIGGERS].fields[key].name);
        expect(found !== undefined || named, where).toBe(true);
      }
    }
    // Rare settings wait under "More settings"; the main ones are in the sentence.
    const roll = draw(full.roll).redraw();
    expect(inMoreSettings(control(roll, 'group')!)).toBe(true);
    expect(inMoreSettings(control(roll, 'phase')!)).toBe(false);
    // "Ticked at first" does not apply after a roll, but a value the entry has stays reachable.
    expect(control(roll, 'defaultOn')).toBeDefined();
    // The player is asked only for rest choices and incoming damage: elsewhere "Who decides" is under "More settings".
    expect(inMoreSettings(control(draw({ type: 'event', event: 'session.started' }).redraw(), 'activation')!)).toBe(true);
    expect(inMoreSettings(control(draw({ type: 'event', event: 'rest.move' }).redraw(), 'activation')!)).toBe(false);
    // A value the entry sets is shown where it is read, even where it is rare.
    expect(inMoreSettings(control(draw(full.event).redraw(), 'activation')!)).toBe(false);
  });

  it('writes the trigger when a dropdown or tick box in the sentence changes', async () => {
    const { model, redraw } = draw({ type: 'roll', phase: 'before', on: 'any', activation: 'optional' });
    let root = redraw();
    const phase = control(root, 'phase')!;
    phase.value = 'string:after';
    await phase.dispatch('change');
    expect(model.get('/automation/rules/0/trigger/phase')).toBe('after');
    root = redraw();
    expect(sentence(root).all().some(node => node.dataset.focus?.endsWith('/defaultOn'))).toBe(false);
    model.set('/automation/rules/0/trigger/phase', 'before');
    root = redraw();
    const box = control(root, 'defaultOn')!;
    box.checked = true;
    await box.dispatch('change');
    expect(model.get('/automation/rules/0/trigger/defaultOn')).toBe(true);
    expect(model.get('/automation/rules/0/trigger')).toEqual({ type: 'roll', phase: 'before', on: 'any', activation: 'optional', defaultOn: true });
  });
});
