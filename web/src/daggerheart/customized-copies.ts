// Automation v2 task Q2: one-time conversion of the DM's customized copies ("Customize copy" entries, `variantOf`) to v2.
// Contract: docs/AUTOMATION_V2_SCHEMA.md "Stored copies (Q2)".
//
// A customized copy is an entry of the DM's own catalog file, which both runtimes read: the host (HostCatalog, P4) and every
// browser (the compendium). The host has no v1 converter, so the DM compendium (the host's own WebView) converts the copies
// here and the host rewrites them in the file (`POST /api/dm/catalog/<category>/convert`, CatalogFiles.convertCopies), keeping
// a backup of the v1 file. Every client then reloads the compendium (`catalogChanged`), so a copy is v1 on both sides before
// the rewrite and v2 on both sides after it, never one on each. Sheet rows linked to a copy follow it (CatalogSheets).
//
// A copy converts as a whole entry, exactly as the catalog rewrite and the loader's conversion mode convert an entry: within
// its whole file (so the converter's catalog-wide v1 pool identity check sees every other v1 entry), and only when every one of
// its sources converts and no HOLD_BACK_RULES reason holds it. Anything else stays v1, unchanged, with a console diagnostic.

import { automationKind } from '../automation-v2/catalog';
import { holdBackRuleReason } from '../automation-v2/hold-back';
import { isObject, type Diagnostic } from '../automation-v2/diagnostics';
import { loadCompendiumFile } from './catalog-loader';
import type { CatalogObject } from '../catalog-fields';

/** Categories whose compendium rows offer "Customize copy" (CatalogFiles.COPY_CATEGORIES). */
export const COPY_CATEGORIES = ['armor', 'weapons', 'consumables', 'items'] as const;

export interface CopyConversion {
  id: string;
  /** The copy's v1 automation as read; the host refuses the conversion if the file no longer holds exactly this. */
  from: unknown;
  /** Its v2 automation. */
  automation: unknown;
}

export interface CustomizedCopyReport {
  category: string;
  id: string;
  name: string;
  /** `converted`: rewritten as v2; `legacy`: a source cannot convert, the copy stays v1; `held`: converts, but a live path reads only v1. */
  status: 'converted' | 'legacy' | 'held';
  reason?: string;
  diagnostics?: readonly Diagnostic[];
}

/** v1 resource and pool IDs declared anywhere in a v2 block (a v1 copy that declares the same global pool stays v1). */
export function v2PoolIds(value: unknown, out: Set<string>): Set<string> {
  if (Array.isArray(value)) value.forEach(item => v2PoolIds(item, out));
  else if (isObject(value)) {
    if (value.type === 'resource') for (const key of ['id', 'pool'] as const)
      if (typeof value[key] === 'string') out.add((value[key] as string).toLowerCase());
    Object.values(value).forEach(item => v2PoolIds(item, out));
  }
  return out;
}

const nestedSources = (entry: Record<string, unknown>): boolean => (['features', 'spells'] as const).some(key =>
  Array.isArray(entry[key]) && (entry[key] as unknown[]).some(child => isObject(child) && (child.automation !== undefined || nestedSources(child))));

/**
 * The conversions of one catalog file's v1 customized copies, and what happened to each copy. Pure: reads `file` only. Copies
 * that are already v2, have no automation, or are maintained entries (no `variantOf`) are not listed.
 */
export function customizedCopyConversions(file: unknown, category: string): { conversions: CopyConversion[]; reports: CustomizedCopyReport[] } {
  const conversions: CopyConversion[] = [];
  const reports: CustomizedCopyReport[] = [];
  const entries = isObject(file) && Array.isArray(file.entries) ? file.entries : [];
  const copies = entries.flatMap((entry, index) => isObject(entry) && typeof entry.variantOf === 'string' && entry.variantOf.trim()
    && typeof entry.id === 'string' && entry.automation !== undefined && automationKind(entry.automation) === 'v1' ? [{ entry, index }] : []);
  if (!copies.length) return { conversions, reports };
  const load = loadCompendiumFile(file, category, { convert: true });
  const v2Pools = new Set<string>();
  entries.forEach(entry => { if (isObject(entry) && entry.automation !== undefined && automationKind(entry.automation) === 'v2') v2PoolIds(entry.automation, v2Pools); });
  for (const { entry, index } of copies) {
    const report = (status: CustomizedCopyReport['status'], reason?: string, diagnostics?: readonly Diagnostic[]) => {
      reports.push({ category, id: entry.id as string, name: String(entry.name), status, ...reason !== undefined && { reason },
        ...diagnostics !== undefined && { diagnostics } });
    };
    const prefix = `/entries/${index}`;
    const sources = load.sources.filter(source => source.path === `${prefix}/automation` || source.path.startsWith(`${prefix}/`));
    const blocked = sources.filter(source => source.status !== 'converted' && source.status !== 'v2');
    const held = holdBackRuleReason({ name: entry.name, automation: entry.automation });
    const pools = isObject(entry.automation) && Array.isArray(entry.automation.resources)
      ? entry.automation.resources.flatMap(resource => isObject(resource) && typeof resource.id === 'string' ? [resource.id.toLowerCase()] : [])
      : [];
    if (nestedSources(entry)) report('legacy', 'nested automation sources: a customized copy converts only as a whole entry');
    else if (blocked.length) {
      const legacy = load.legacy.filter(source => sources.some(item => item.path === source.path));
      const owners = [...new Set(legacy.flatMap(source => source.owners))].sort();
      const diagnostics = [...legacy.flatMap(source => source.diagnostics),
        ...load.problems.filter(problem => sources.some(item => item.path === problem.path)).flatMap(problem => problem.diagnostics)];
      report('legacy', `${blocked.length} of ${sources.length} automation source(s) cannot convert${owners.length ? ` (owning tasks: ${owners.join(', ')})` : ''}`, diagnostics);
    } else if (held) report('held', held);
    else if (pools.some(id => v2Pools.has(id)))
      report('legacy', 'declares a v1 character pool that a v2 entry of the file also declares; choose an explicit shared-source binding');
    else {
      const converted = (load.file.entries[index] as unknown as Record<string, unknown>).automation;
      conversions.push({ id: entry.id as string, from: structuredClone(entry.automation), automation: structuredClone(converted) });
      report('converted');
    }
  }
  return { conversions, reports };
}

type Request = (url: string, data?: CatalogObject, method?: string) => Promise<Response>;

/** Copies already diagnosed as staying v1, by category, ID and content, so each warns once per page. */
const warned = new Set<string>();

/**
 * Converts the DM's v1 customized copies in every copyable catalog (DM compendium only: `request` carries the DM token). Each
 * file is rewritten at most once per call, only when one of its copies converts; a file that changed meanwhile is skipped and
 * retried on the next call. Returns the reports of every v1 copy found.
 */
export async function convertCustomizedCopies(request: Request): Promise<CustomizedCopyReport[]> {
  const out: CustomizedCopyReport[] = [];
  for (const category of COPY_CATEGORIES) {
    let document: { file: unknown; revision: string };
    try { document = await (await request(`/api/dm/catalog/${category}`)).json() as typeof document; }
    catch { continue; }
    const { conversions, reports } = customizedCopyConversions(document.file, category);
    out.push(...reports);
    for (const report of reports) {
      if (report.status === 'converted') continue;
      const key = `${category}\u0000${report.id}\u0000${report.reason}`;
      if (warned.has(key)) continue;
      warned.add(key);
      console.warn(`Customized copy "${report.name}" (${category}.json) stays v1: ${report.reason}${report.diagnostics?.length
        ? `\n${report.diagnostics.slice(0, 5).map(d => `${d.path}: ${d.message}`).join('\n')}` : ''}`);
    }
    if (!conversions.length) continue;
    try {
      const response = await request(`/api/dm/catalog/${category}/convert`, { revision: document.revision, conversions } as unknown as CatalogObject);
      // The host refuses, alone, a copy that changed since it was read; it stays v1 and is retried on the next catalog change.
      const result = await response.json().catch(() => ({})) as { refused?: unknown };
      const refused = new Set(Array.isArray(result.refused) ? result.refused : []);
      for (const report of reports) if (report.status === 'converted' && refused.has(report.id)) {
        report.status = 'legacy';
        report.reason = 'changed since the conversion was prepared';
      }
    } catch (error) {
      console.warn(`Could not convert the customized copies of ${category}.json: ${(error as Error).message}`);
      for (const report of reports) if (report.status === 'converted') { report.status = 'legacy'; report.reason = (error as Error).message; }
    }
  }
  return out;
}
