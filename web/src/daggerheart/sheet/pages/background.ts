// The Background page: Experiences, the character description, notes, background questions and connections.
import { signed } from '../../../core/util/format';
import { sharedText } from '../../text-catalog';
import { el } from '../../../core/dom';
import { iconButton } from '../../../icons';
import { displayedPronouns, pronounsText, type SheetCtx } from '../context';
import { card } from '../widgets';
import { sizeBackgroundArea } from '../layout';
import { numberEdit, textEdit } from '../edit-controls';

export function experiences(ctx: SheetCtx): HTMLElement {
  const { c } = ctx;
  const add = iconButton('add', sharedText('sheet.bg.addExperience'), () => {
    if (!ctx.canEdit()) return;
    c.experiences.push({ name: sharedText('sheet.bg.newExperience'), mod: 2 });
    ctx.render();
  });
  return card(sharedText('sheet.bg.experiences'), ctx.canEdit() ? add : null, el('div', { class: 'list' }, ...c.experiences.map((x, i) => {
    if (!ctx.canEdit()) return el('div', { class: 'row exp' }, el('span', { class: 'grow' }, x.name), el('span', { class: 'mod' }, signed(x.mod)));
    const remove = iconButton('delete', `Delete Experience ${i + 1}`, () => {
      if (!ctx.canEdit()) return;
      c.experiences.splice(c.experiences.indexOf(x), 1);
      ctx.render();
    });
    return el('div', { class: 'row exp' }, textEdit(ctx, `Experience ${i + 1} name`, x.name, value => { x.name = value; }),
      numberEdit(ctx, `Experience ${i + 1} bonus`, x.mod, value => { x.mod = value; }), remove);
  })));
}

export function bgPage(ctx: SheetCtx): HTMLElement {
  const { c, opts } = ctx;
  const area = (value: string, set: (v: string) => void, placeholder = '', label = '', commitOnBlur = false) => {
    const t = el('textarea', { class: 'bg-textarea', rows: 1, wrap: 'soft', value, placeholder, ariaLabel: label, readOnly: !ctx.canEdit() });
    let committed = value;
    t.addEventListener('input', () => {
      sizeBackgroundArea(t);
      if (ctx.canEdit() && !commitOnBlur) set(t.value);
    });
    if (commitOnBlur) t.addEventListener('blur', () => {
      if (!ctx.canEdit() || t.value === committed) return;
      set(t.value);
      committed = t.value;
      opts.onChange?.();
    });
    return t;
  };
  const fields = el('div', { class: 'fields' }, ...Object.keys(c.description).map((k) => {
    const i = area(k === 'Pronouns' ? displayedPronouns(c) : c.description[k], value => {
      c.description[k] = value;
      if (k === 'Name') c.name = value;
      if (k === 'Pronouns') {
        c.pronouns = value;
        ctx.state.pronounsDisplay!.textContent = pronounsText(value);
      }
    }, '', k, k === 'Name');
    return el('label', { class: 'field' }, k, i);
  }));
  const qa = (list: string[], prefix: string) => el('div', { class: 'qa' }, ...list.map((v, i) => el('label', { class: 'q' }, `${prefix} ${i + 1}`, area(v, (x) => { list[i] = x; }))));
  return el(
    'div', { class: 'cols' },
    el(
      'div', {},
      experiences(ctx),
      card(sharedText('sheet.bg.description'), null, fields, el('label', { class: 'field', style: 'margin-top:8px' }, sharedText('sheet.bg.otherDetails'), area(c.otherDetails, (v) => { c.otherDetails = v; }))),
      card(sharedText('sheet.bg.notes'), null, area(c.notes, (v) => { c.notes = v; }, sharedText('sheet.bg.notesPlaceholder'), sharedText('sheet.bg.notes'))),
    ),
    el('div', {}, card(sharedText('sheet.bg.questions'), el('span', { class: 'muted' }, sharedText('sheet.bg.questionsSource')), qa(c.backgroundQuestions, sharedText('sheet.bg.question'))), card(sharedText('sheet.bg.connections'), el('span', { class: 'muted' }, sharedText('sheet.bg.connectionsSource')), qa(c.connections, sharedText('sheet.bg.connection')))),
  );
}
