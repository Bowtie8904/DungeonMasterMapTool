import { CompendiumPanel } from './compendium';
import { el } from './login';
import { openVariantDialog } from './variant-dialog';
import type { CatalogObject } from './catalog-fields';
import { convertCustomizedCopies } from './daggerheart/customized-copies';
import { installHostTexts } from './daggerheart/text-catalog';
import { EntryEditor } from './entry-editor/entry-editor';
import { EDITOR_WORDS } from './entry-editor/editor-words';
import { bearerHttp } from './entry-editor/host-api';

/** Standalone content for the host's JavaFX WebView, not a player login or browser pop-out. */
export function startDmCompendium(root: HTMLElement): void {
  const token = location.hash.slice(1);
  history.replaceState(null, '', location.pathname + location.search);
  const status = el('div', { class: 'tool-popout-status', role: 'status' });
  const body = el('div', { class: 'tool-popout' }, status);
  root.replaceChildren(body);
  document.title = 'Compendium';
  let actors: Array<{ id: string; name: string }> = [];
  const request = async (url: string, data?: CatalogObject, method?: string): Promise<Response> => {
    const response = await fetch(url, {
      method: method ?? (data ? 'POST' : 'GET'),
      credentials: 'omit',
      headers: { Authorization: `Bearer ${token}`, ...(data ? { 'Content-Type': 'application/json' } : {}) },
      ...(data ? { body: JSON.stringify(data) } : {}),
    });
    if (!response.ok) {
      const error = await response.json() as { error?: string };
      throw new Error(error.error ?? `Compendium unavailable (${response.status}).`);
    }
    return response;
  };
  const panel = new CompendiumPanel({
    request,
    actors: () => actors,
    toast: text => { status.textContent = text; },
    add: async (actorId, category, entry) => {
      const result = await (await request('/api/dm/compendium/add', { actorId, category, entryId: entry.id })).json() as { target: string };
      return result.target;
    },
    link: async (category, entry) => {
      await request('/api/dm/compendium/link', { category, entryId: entry.id });
      status.textContent = `${entry.name} linked in chat.`;
    },
    customize: (category, entry) => {
      void openVariantDialog(request, category, entry.id, async name => {
        await panel.reload();
        status.textContent = `${name} was added to the compendium.`;
      });
    },
  });
  body.append(panel.element);
  // Task CE4: the entry editor, in the same window: "Edit entries" switches to it, "Back to the compendium" returns.
  let editor: EntryEditor | undefined;
  const toggle = el('button', { type: 'button', class: 'ee-open', title: EDITOR_WORDS.openHelp }, EDITOR_WORDS.open);
  const toolbar = el('div', { class: 'ee-toolbar' }, toggle);
  body.insertBefore(toolbar, panel.element);
  toggle.addEventListener('click', async () => {
    if (editor?.element.isConnected) {
      if (!await editor.mayLeave()) return;
      editor.dropChanges();
      editor.element.remove();
      body.append(panel.element);
      toggle.textContent = EDITOR_WORDS.open;
      await panel.reload();
      return;
    }
    if (!editor) {
      editor = new EntryEditor(bearerHttp(token));
      void editor.start();
    }
    panel.element.remove();
    body.append(editor.element);
    toggle.textContent = EDITOR_WORDS.back;
  });
  let revision = '';
  let refreshing = false;
  // Task Q2: the DM's v1 customized copies convert to v2 once, here (the host has no v1 converter); rechecked when the catalog
  // changes. Copies that cannot convert stay v1 with a console diagnostic.
  const convertCopies = async () => {
    const reports = await convertCustomizedCopies(request);
    const converted = reports.filter(report => report.status === 'converted').length;
    if (converted) status.textContent = `Converted ${converted} customized ${converted === 1 ? 'copy' : 'copies'} to the new automation format.`;
  };
  const refresh = async () => {
    if (refreshing) return;
    refreshing = true;
    try {
      // Task TX2c: the shared texts (generated rule texts of converted copies, previews) are loaded once, before anything else.
      await installHostTexts(path => request(path));
      const hadActors = actors.length > 0;
      actors = await (await request('/api/dm/compendium/actors')).json() as typeof actors;
      if (hadActors !== (actors.length > 0)) panel.refreshActors();
      const index = await (await request('/api/compendium')).json() as { revision?: string };
      if (index.revision !== revision) await convertCopies();
      if (revision && index.revision !== revision) await panel.reload();
      else await panel.open();
      revision = index.revision ?? '';
    } catch (error) {
      status.textContent = (error as Error).message;
    } finally { refreshing = false; }
  };
  void refresh();
  const timer = window.setInterval(() => { void refresh(); }, 3000);
  window.addEventListener('pagehide', () => clearInterval(timer), { once: true });
}
