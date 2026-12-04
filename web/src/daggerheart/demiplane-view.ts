import { getDemiplaneCharacter } from '../api';
import { noticeDialog } from '../dialogs';
import { el } from '../core/dom';
import { fetchCompendiumCategory } from './compendium';
import { CharacterSheet } from './data';
import { DemiplaneAncestryChoiceRequired, recreateDemiplane } from './demiplane';
import { loadRulesData } from './rules';
import { sharedJoin, sharedText } from './text-catalog';

export function openDemiplaneImport(actorId: string, canImport: () => boolean,
                                    save: (character: CharacterSheet, portrait?: string) => Promise<string | void>): void {
  const previous = document.activeElement;
  const dialog = el('dialog', { class: 'app-message-dialog demiplane-dialog', ariaLabel: sharedText('demiplane.dialog.title') });
  const input = el('input', { type: 'url', required: true, ariaLabel: sharedText('demiplane.dialog.linkAria'),
    placeholder: sharedText('demiplane.dialog.linkPlaceholder') });
  const error = el('p', { class: 'error', role: 'alert' });
  const status = el('p', { class: 'muted', role: 'status', ariaLive: 'polite' });
  const choiceArea = el('div', {});
  const cancel = el('button', { type: 'button' }, sharedText('dialog.cancel'));
  const submit = el('button', { type: 'submit', class: 'primary' }, sharedText('demiplane.dialog.import'));
  const form = el('form', {},
    el('h3', {}, sharedText('demiplane.dialog.title')),
    el('p', {}, sharedText('demiplane.dialog.intro')),
    el('label', { class: 'dh-roll-field' }, sharedText('demiplane.dialog.linkLabel'), input), choiceArea, status, error,
    el('div', { class: 'acts' }, cancel, submit));
  let busy = false;
  let choice: { position: 0 | 1; select: HTMLSelectElement } | undefined;
  let choices: Partial<Record<0 | 1, string>> = {};
  let pending: [Awaited<ReturnType<typeof getDemiplaneCharacter>>, Awaited<ReturnType<typeof loadRulesData>>,
    Awaited<ReturnType<typeof fetchCompendiumCategory>>] | undefined;
  input.addEventListener('input', () => {
    pending = undefined;
    choices = {};
    choice = undefined;
    choiceArea.replaceChildren();
    error.textContent = '';
  });
  cancel.addEventListener('click', () => dialog.close());
  dialog.addEventListener('cancel', event => { if (busy) event.preventDefault(); });
  dialog.addEventListener('close', () => {
    dialog.remove();
    if (previous instanceof HTMLElement && previous.isConnected) previous.focus();
  }, { once: true });
  form.addEventListener('submit', event => {
    event.preventDefault();
    if (busy) return;
    void (async () => {
      busy = true;
      input.disabled = submit.disabled = cancel.disabled = true;
      dialog.setAttribute('aria-busy', 'true');
      error.textContent = '';
      status.textContent = sharedText('demiplane.dialog.reading');
      try {
        if (!canImport()) throw new Error(sharedText('demiplane.dialog.readOnly'));
        if (choice) {
          if (!choice.select.value) throw new Error(sharedText('demiplane.dialog.chooseAncestryFirst'));
          choices[choice.position] = choice.select.value;
          choice = undefined;
          choiceArea.replaceChildren();
        }
        const [source, rules, items] = pending ?? await Promise.all([
          getDemiplaneCharacter(actorId, input.value.trim()), loadRulesData(), fetchCompendiumCategory('items'),
        ]);
        pending = [source, rules, items];
        const result = recreateDemiplane(source, rules, items.entries, choices);
        if (!canImport()) throw new Error(sharedText('demiplane.dialog.actorChanged'));
        status.textContent = sharedText('demiplane.dialog.saving');
        const portraitWarning = source.portrait
          ? await save(result.character, source.portrait)
          : await save(result.character);
        const reportIssues = [...result.reportIssues, ...(portraitWarning ? [portraitWarning] : [])];
        dialog.close();
        await noticeDialog(
          [sharedText('demiplane.dialog.imported', { name: result.character.name, level: result.character.level }),
            ...reportIssues.map(issue => sharedText('demiplane.dialog.issue', { issue }))].join(sharedJoin('demiplane.dialog.issuesJoin')),
          sharedText(reportIssues.length ? 'demiplane.dialog.reviewTitle' : 'demiplane.dialog.importedTitle'));
      } catch (e) {
        status.textContent = '';
        if (e instanceof DemiplaneAncestryChoiceRequired) {
          const select = el('select', { required: true, ariaLabel: sharedText('demiplane.dialog.ancestryAria', { feature: e.feature }) },
            el('option', { value: '' }, sharedText('demiplane.dialog.chooseAncestry')),
            ...e.candidates.map(name => el('option', { value: name }, name)));
          choice = { position: e.position, select };
          choiceArea.replaceChildren(el('label', { class: 'dh-roll-field' },
            sharedText(e.position === 0 ? 'demiplane.dialog.firstFeature' : 'demiplane.dialog.secondFeature', { feature: e.feature }), select));
          error.textContent = e.message;
        } else error.textContent = (e as Error).message;
      } finally {
        busy = false;
        input.disabled = submit.disabled = cancel.disabled = false;
        dialog.removeAttribute('aria-busy');
        if (dialog.isConnected) (choice?.select ?? input).focus();
      }
    })();
  });
  dialog.append(form);
  document.body.append(dialog);
  dialog.showModal();
  input.focus();
}
