// The "Test it" tab (docs/CATALOG_EDITOR.md "Test it"): 1 · the sample character and the test's
// settings, 2 · what the player sees (the entry's sheet rows, the numbers it changes, a roll with its options, the roll's chat
// buttons, a chat preview) and 3 · the step-by-step list. It always shows the editor's working copy, unsaved changes included,
// and refuses to run while the checks report an error ("Go to the problem"). The sandbox itself is test-run.ts.
//
// The sheet rows, roll option rows and chat buttons are the sheet's own widgets (daggerheart/automation/widgets.ts) filled by the sheet's own
// surfaces; the chat preview is the chat's own renderer (`renderLogEntry`).

import { button, el } from '../core/dom';
import type { ChoiceControl } from '../core/choice';
import { signed } from '../core/util/format';
import { renderLogEntry, type LogEntry } from '../chat';
import { rollOptionRow, rollTriggerButton, sourceRow } from '../daggerheart/automation/widgets';
import type { RollRuleView } from '../daggerheart/automation/surfaces';
import { derivedStats, traitTotal } from '../daggerheart/engine';
import { TRAIT_ORDER, tierOf } from '../daggerheart/data';
import { classEntries } from '../daggerheart/rules';
import type { PostedRoll } from '../daggerheart/sheet/posted-roll';
import type { Check } from './checks';
import { CATEGORY_KIND, SITUATIONS, TEST_WORDS, words, type SituationId } from './editor-words';
import type { EditorHttp } from './host-api';
import type { EntryModel } from './model';
import { afterRollViews, allyRolled, playerView, type RunResult, type TraceEntry } from './test-results';
import { makeRoll, rollSituation, runAction, runAfterRoll, type OptionPick } from './test-run';
import {
  buildSandbox, defaultSettings, loadTestCatalogs, rollerOf, sampleOf, type Sandbox, type TestCatalogs, type TestSettings,
} from './test-sandbox';
import { SAMPLE_CHARACTERS } from './test-samples';
import { focusKey, row, select } from './ui';

export interface TestTabContext {
  model: EntryModel;
  expert: boolean;
  /** The editor's current checks (errors stop the test). */
  checks: () => readonly Check[];
  /** Opens the Automation tab at a behaviour or step. */
  goTo: (check: Check) => void;
  /** Called after every change of the entry that does not redraw the screen. */
  live: Array<() => void>;
}

/** The settings that change the sample character itself: a change rebuilds it and forgets earlier tries. */
const SHEET_SETTINGS = ['sample', 'className', 'level', 'hope', 'stress', 'hp', 'armorMarked', 'weapon'] as const;

/** How many chat entries the preview keeps. */
const CHAT_KEEP = 8;

function findFocus(root: HTMLElement, key: string): HTMLElement | undefined {
  return [...root.querySelectorAll('*')].find(node => (node as HTMLElement).dataset?.focus === key) as HTMLElement | undefined;
}

/** The "Test it" tab of one editor: its settings, sandbox, trace and chat survive redraws of the editor. */
export class TestBench {
  private catalogs?: Promise<TestCatalogs>;
  private settings: TestSettings = defaultSettings();
  private box?: Sandbox;
  private boxKey = '';
  private trace: TraceEntry[] = [];
  private chat: LogEntry[] = [];
  private posted?: PostedRoll;
  /** The entry changed since the last try: the old trace is cleared and this says why. */
  private outdated = false;
  private generation = 0;
  private context?: TestTabContext;
  private readonly root = el('div', { class: 'ee-test' });
  /** Settles once the tab shows the current entry (tests wait for it). */
  ready: Promise<void> = Promise.resolve();

  constructor(private readonly http: EditorHttp) {}

  /** Another entry was opened: forget everything but the chosen sample and settings. */
  forget(): void {
    this.box = undefined;
    this.boxKey = '';
    this.trace = [];
    this.chat = [];
    this.posted = undefined;
    this.outdated = false;
  }

  /** The tab's element for one drawing of the editor; it follows later changes of the entry by itself. */
  element(context: TestTabContext): HTMLElement {
    this.context = context;
    context.live.push(() => this.draw());
    this.draw();
    return this.root;
  }

  private loadCatalogs(): Promise<TestCatalogs> {
    this.catalogs ??= loadTestCatalogs(this.http).catch(error => { this.catalogs = undefined; throw error; });
    return this.catalogs;
  }

  private sheetKey(model: EntryModel): string {
    return JSON.stringify([model.category, model.entry, SHEET_SETTINGS.map(key => this.settings[key])]);
  }

  /** Redraws the whole tab from the current entry and settings. */
  draw(): void {
    this.ready = this.fill().catch(error => {
      this.root.replaceChildren(el('p', { class: 'ee-error', role: 'alert' }, (error as Error).message));
    });
  }

  private async fill(): Promise<void> {
    const context = this.context;
    if (!context) return;
    const mine = ++this.generation;
    const focused = (document.activeElement as HTMLElement | null)?.dataset?.focus;
    const intro = el('p', { class: 'ee-help ee-test-intro' }, TEST_WORDS.intro);
    if (!this.box) this.root.replaceChildren(intro, el('p', { class: 'ee-muted' }, TEST_WORDS.loading));
    const catalogs = await this.loadCatalogs();
    if (mine !== this.generation) return;
    const model = context.model;
    const errors = context.checks().filter(check => check.severity === 'error');
    const key = this.sheetKey(model);
    let buildProblem: string | undefined;
    if (!errors.length && key !== this.boxKey) {
      if (this.box && this.trace.length) this.outdated = true;
      this.trace = [];
      this.chat = [];
      this.posted = undefined;
      try {
        this.box = buildSandbox(catalogs, model.category, model.entry, this.settings);
        this.boxKey = key;
      } catch (error) {
        this.box = undefined;
        this.boxKey = '';
        buildProblem = (error as Error).message;
      }
    }
    if (this.box) this.box.settings = this.settings;
    const setup = this.setupPanel(catalogs, model);
    let player: HTMLElement;
    if (errors.length) player = this.problemPanel(errors[0]);
    else if (buildProblem || !this.box) player = el('section', { class: 'ee-test-panel' }, el('p', { class: 'ee-error' }, buildProblem ?? TEST_WORDS.notLoaded));
    else player = await this.playerPanel(this.box);
    if (mine !== this.generation) return;
    this.root.replaceChildren(intro, el('div', { class: 'ee-test-panels' }, setup, player, this.tracePanel()));
    if (focused) findFocus(this.root, focused)?.focus();
  }

  // ------------------------------------------------------------------------------------------------------- 1 · sample

  private change(key: keyof TestSettings, value: string | number): void {
    (this.settings as unknown as Record<string, string | number>)[key] = value;
    this.draw();
  }

  private numberField(key: 'level' | 'hope' | 'stress' | 'hp' | 'armorMarked' | 'fear', label: string, max: number): HTMLElement {
    const input = focusKey(el('input', { type: 'number', min: '0', max: String(max), step: '1', value: String(this.settings[key]) }), `test#${key}`);
    input.setAttribute('aria-label', label);
    input.classList.add('ee-small');
    input.addEventListener('change', () => {
      const value = Number(input.value);
      if (Number.isFinite(value)) this.change(key, Math.max(0, Math.min(max, Math.round(value))));
    });
    return row(label, input);
  }

  private setupPanel(catalogs: TestCatalogs, model: EntryModel): HTMLElement {
    const settings = this.settings;
    const sample = sampleOf(settings.sample);
    const pick = focusKey(select(SAMPLE_CHARACTERS.map(item => ({ value: item.id,
      label: words(TEST_WORDS.sampleOption, { name: item.name, className: item.className, level: item.level }) })), settings.sample, TEST_WORDS.sample), 'test#sample');
    pick.addEventListener('change', () => {
      const chosen = sampleOf(pick.value);
      this.settings = { ...defaultSettings(chosen), dice: settings.dice, answers: settings.answers, difficulty: settings.difficulty,
        situation: settings.situation, roller: settings.roller };
      this.draw();
    });
    const classes = focusKey(select([{ value: '', label: TEST_WORDS.classAuto },
      ...classEntries(catalogs.data).map(item => ({ value: item.name, label: item.name }))], settings.className, TEST_WORDS.className), 'test#class');
    classes.disabled = model.category === 'classes';
    classes.addEventListener('change', () => this.change('className', classes.value));
    const level = focusKey(select(Array.from({ length: 10 }, (_, i) => ({ value: String(i + 1), label: String(i + 1) })), String(settings.level),
      TEST_WORDS.level), 'test#level');
    level.addEventListener('change', () => this.change('level', Number(level.value)));
    const tier = tierOf(settings.level);
    const weapons = catalogs.data.weapons.filter(item => item.weapon?.slot === 'primary' && (item.tier ?? 1) <= tier)
      .map(item => item.name).sort((a, b) => a.localeCompare(b));
    const weapon = focusKey(select([{ value: '', label: `${TEST_WORDS.weaponAuto} (${sample.weapon})` },
      ...weapons.map(name => ({ value: name, label: name }))], settings.weapon, TEST_WORDS.weapon), 'test#weapon');
    weapon.disabled = model.category === 'weapons';
    weapon.addEventListener('change', () => this.change('weapon', weapon.value));
    const dice = focusKey(el('input', { type: 'text', value: settings.dice, placeholder: '4 6' }), 'test#dice');
    dice.setAttribute('aria-label', TEST_WORDS.dice);
    dice.addEventListener('input', () => { settings.dice = dice.value; });
    const answers = focusKey(select([{ value: 'auto', label: TEST_WORDS.answersAuto }, { value: 'ask', label: TEST_WORDS.answersAsk }],
      settings.answers, TEST_WORDS.answers), 'test#answers');
    answers.addEventListener('change', () => { settings.answers = answers.value === 'ask' ? 'ask' : 'auto'; });
    const difficulty = focusKey(el('input', { type: 'number', min: '1', step: '1', value: settings.difficulty }), 'test#difficulty');
    difficulty.setAttribute('aria-label', TEST_WORDS.difficulty);
    difficulty.classList.add('ee-small');
    difficulty.addEventListener('input', () => { settings.difficulty = difficulty.value; });
    const reset = button(TEST_WORDS.reset, () => { this.boxKey = ''; this.outdated = false; this.draw(); }, { title: TEST_WORDS.resetHelp });
    const panel = el('section', { class: 'ee-test-panel ee-test-setup' }, el('h3', {}, TEST_WORDS.sampleHeading),
      row(TEST_WORDS.sample, pick),
      el('div', { class: 'ee-test-grid' }, row(TEST_WORDS.className, classes), row(TEST_WORDS.level, level),
        this.numberField('hope', TEST_WORDS.hope, 12), this.numberField('stress', TEST_WORDS.stress, 12),
        this.numberField('hp', TEST_WORDS.hp, 12), this.numberField('armorMarked', TEST_WORDS.armorMarked, 12),
        this.numberField('fear', TEST_WORDS.fear, 12)),
      row(TEST_WORDS.weapon, weapon));
    const box = this.box;
    if (box) {
      const c = box.character;
      const traits = TRAIT_ORDER.map(trait => `${trait} ${signed(traitTotal(c, trait))}`).join(' · ');
      const stats = derivedStats(c);
      const lines = [words(TEST_WORDS.summary, { traits, proficiency: stats.proficiency, evasion: stats.evasion })];
      const equipped = c.activeWeapons[0];
      if (equipped) lines.push(words(TEST_WORDS.weaponLine, { name: equipped.name, damage: equipped.damage }));
      lines.push(words(TEST_WORDS.placement, { where: `${CATEGORY_KIND[box.category] ?? box.category} “${box.entry.name}”, ${box.placement}` }));
      if (box.audiences.others)
        lines.push(words(TEST_WORDS.allyLine, { name: box.ally.name, className: box.ally.className, level: box.ally.level }));
      if (box.missing.length) lines.push(words(TEST_WORDS.missing, { names: box.missing.map(name => `“${name}”`).join(', ') }));
      panel.append(el('div', { class: 'ee-test-summary' }, ...lines.map(line => el('div', {}, line))));
    }
    panel.append(row(TEST_WORDS.dice, dice, TEST_WORDS.diceHelp), row(TEST_WORDS.answers, answers),
      row(TEST_WORDS.difficulty, difficulty, TEST_WORDS.difficultyHelp), reset);
    return panel;
  }

  // ------------------------------------------------------------------------------------------------------- 2 · player

  private problemPanel(check: Check): HTMLElement {
    const go = button(TEST_WORDS.goToProblem, () => this.context?.goTo(check), { class: 'primary' });
    return el('section', { class: 'ee-test-panel ee-test-player' }, el('h3', {}, TEST_WORDS.playerHeading),
      el('p', { class: 'ee-error', role: 'alert' }, TEST_WORDS.problemsTitle),
      el('p', {}, el('strong', {}, check.place), ` ${check.message}`), go);
  }

  /** Runs one try and shows its result. */
  private async show(run: Promise<RunResult>): Promise<void> {
    let result: RunResult;
    try {
      result = await run;
    } catch (error) {
      result = { status: 'failed', trace: [{ text: words(TEST_WORDS.stopped, { reason: TEST_WORDS.fail.other }), tone: 'stop',
        technical: (error as Error).message }], chat: [] };
    }
    this.outdated = false;
    this.trace = result.trace;
    const update = result.rollUpdate;
    // An after-roll change of the roll in chat (its new Hope or Fear) shows on that roll's own card.
    const chat = update ? this.chat.map(entry => entry.kind === 'roll' && entry.m.id === update.id ? { ...entry, m: update } : entry) : this.chat;
    this.chat = [...chat, ...result.chat].slice(-CHAT_KEEP);
    if (result.posted) this.posted = result.posted;
    this.draw();
    await this.ready;
  }

  private async playerPanel(box: Sandbox): Promise<HTMLElement> {
    const expert = this.context?.expert ?? false;
    const panel = el('section', { class: 'ee-test-panel ee-test-player' }, el('h3', {}, TEST_WORDS.playerHeading));
    for (const problem of box.problems)
      panel.append(el('p', { class: 'ee-error' }, problem.text, ...expert ? [el('small', { class: 'ee-technical' }, problem.technical)] : []));
    const view = await playerView(box);
    const rows = el('div', { class: 'ee-test-rows' });
    for (const item of view.rows) {
      if (item.problem) {
        rows.append(el('p', { class: 'ee-error' }, item.problem.text, ...expert ? [el('small', { class: 'ee-technical' }, item.problem.technical)] : []));
        continue;
      }
      const filled = item.view && sourceRow(item.view, item.label, action => this.show(runAction(box, item.own, action.rule)));
      if (!filled) continue;
      const blocked = item.view!.actions.filter(action => action.blocker)
        .map(action => el('small', { class: 'ee-help' }, words(TEST_WORDS.actionBlocked, { name: action.text, reason: action.blocker! })));
      rows.append(el('div', { class: 'ee-test-row' }, el('strong', {}, item.label), filled, ...blocked));
    }
    if (!rows.childElementCount) rows.append(el('p', { class: 'ee-muted' }, TEST_WORDS.rowsNone));
    panel.append(rows, el('h4', {}, TEST_WORDS.passiveHeading),
      view.passive.length ? el('ul', { class: 'ee-test-passive' }, ...view.passive.map(change => el('li', {},
        words(TEST_WORDS.passiveRow, { label: change.label, before: change.before, after: change.after }))))
        : el('p', { class: 'ee-muted' }, TEST_WORDS.passiveNone));
    panel.append(await this.rollBox(box));
    if (view.notes.length) {
      panel.append(el('h4', {}, TEST_WORDS.notesHeading), el('ul', { class: 'ee-test-notes' }, ...view.notes.map(note => el('li', {}, note.text, ' ',
        button(TEST_WORDS.goToBehaviour, () => this.goToPlace(note.place), { class: 'link' })))));
    }
    const chat = el('div', { class: 'ee-test-chat', role: 'log' });
    chat.setAttribute('aria-label', TEST_WORDS.chatHeading);
    if (this.chat.length) for (const entry of this.chat) chat.append(renderLogEntry(entry, 'sample'));
    else chat.append(el('p', { class: 'ee-muted' }, TEST_WORDS.chatEmpty));
    panel.append(el('h4', {}, TEST_WORDS.chatHeading), chat);
    return panel;
  }

  private async rollBox(box: Sandbox): Promise<HTMLElement> {
    const id = this.settings.situation;
    const situationSelect = focusKey(select((Object.keys(SITUATIONS) as SituationId[]).map(value => ({ value, label: SITUATIONS[value] })), id,
      TEST_WORDS.situation), 'test#situation');
    situationSelect.addEventListener('change', () => { this.settings.situation = situationSelect.value as SituationId; this.draw(); });
    const part = el('div', { class: 'ee-test-roll' }, el('h4', {}, TEST_WORDS.rollHeading), row(TEST_WORDS.situation, situationSelect));
    const names = { name: box.character.name, ally: box.ally.name };
    if (box.audiences.others && box.audiences.own) {
      // The entry reacts to both: the GM picks who rolls.
      const roller = focusKey(select([{ value: 'self', label: words(TEST_WORDS.rollerSelf, names) },
        { value: 'ally', label: words(TEST_WORDS.rollerAlly, { name: box.ally.name }) }], rollerOf(box), TEST_WORDS.roller), 'test#roller');
      roller.addEventListener('change', () => { this.settings.roller = roller.value === 'ally' ? 'ally' : 'self'; this.draw(); });
      part.append(row(TEST_WORDS.roller, roller, TEST_WORDS.rollerHelp));
    } else if (box.audiences.others) part.append(el('p', { class: 'ee-help' }, words(TEST_WORDS.rollerAllyOnly, names)));
    const situation = await rollSituation(box, id);
    const controls: Array<{ view: RollRuleView; input: HTMLInputElement; amount?: HTMLInputElement; choices: Map<string, ChoiceControl> }> = [];
    const options = el('div', { class: 'ee-test-options' });
    for (const view of situation.views) {
      if (view.hidden) { controls.push({ view, input: el('input', { type: 'checkbox', checked: true }), choices: new Map() }); continue; }
      const made = rollOptionRow(view);
      focusKey(made.input, `test#option#${view.source.key}#${view.rule.id}`);
      controls.push({ view, input: made.input, ...made.amount && { amount: made.amount }, choices: made.choices });
      options.append(made.row);
    }
    if (!options.childElementCount) options.append(el('p', { class: 'ee-muted' }, situation.roller === 'ally' ? TEST_WORDS.allyOptions : TEST_WORDS.optionsNone));
    part.append(options);
    if (situation.passive.length) part.append(el('p', { class: 'ee-help' }, TEST_WORDS.passiveOnRoll, ' ',
      situation.passive.map(item => `${item.label} ${item.expression}`).join(', ')));
    const roll = button(TEST_WORDS.rollButton, () => {
      const picks: OptionPick[] = controls.map(control => ({ view: control.view, checked: control.input.checked,
        ...control.amount && Number.isFinite(Number(control.amount.value)) && { amount: Number(control.amount.value) },
        choices: Object.fromEntries([...control.choices].map(([binding, chosen]) => [binding, chosen.value])) }));
      return this.show(makeRoll(box, situation, picks, id));
    }, { class: 'primary' });
    part.append(focusKey(roll, 'test#roll'));
    if (this.posted) {
      const after = el('div', { class: 'ee-test-after' }, el('h4', {}, TEST_WORDS.afterHeading));
      const posted = this.posted;
      const views = (await afterRollViews(box, posted)).filter(view => view.activation !== 'automatic');
      if (views.length) {
        after.append(...views.map(view => rollTriggerButton(view, async () => this.show(runAfterRoll(box, posted, view)))));
        if (allyRolled(posted)) after.append(el('p', { class: 'ee-help' }, words(TEST_WORDS.afterOnAlly, names)));
      } else after.append(el('p', { class: 'ee-muted' }, TEST_WORDS.afterNone));
      part.append(after);
    }
    return part;
  }

  // ------------------------------------------------------------------------------------------------------- 3 · trace

  private goToPlace(place: NonNullable<TraceEntry['place']>): void {
    this.context?.goTo({ severity: 'warning', pointer: place.step ?? place.rule ?? place.source, place: '', message: '',
      source: place.source, ...place.rule && { rule: place.rule }, ...place.step && { step: place.step } });
  }

  private tracePanel(): HTMLElement {
    const expert = this.context?.expert ?? false;
    const panel = el('section', { class: 'ee-test-panel ee-test-trace' }, el('h3', {}, TEST_WORDS.traceHeading));
    if (this.outdated) panel.append(el('p', { class: 'ee-help' }, TEST_WORDS.outdated));
    if (!this.trace.length) { panel.append(el('p', { class: 'ee-muted' }, TEST_WORDS.traceEmpty)); return panel; }
    const list = el('ol', { class: 'ee-test-steps' });
    for (const entry of this.trace) {
      const item = el('li', { class: `ee-trace ${entry.tone}` }, entry.text);
      if (expert && entry.technical) item.append(el('small', { class: 'ee-technical' }, entry.technical));
      if (entry.place) {
        const place = entry.place;
        item.append(' ', button(place.step ? TEST_WORDS.goToStep : TEST_WORDS.goToBehaviour, () => this.goToPlace(place), { class: 'link' }));
      }
      list.append(item);
    }
    panel.append(list);
    return panel;
  }
}
