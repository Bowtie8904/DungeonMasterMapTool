import type { Armor, CharacterSheet, InventoryItem, Weapon } from './data';
import type { AttachmentDef, Automation } from '../automation-v2/v1-types';
import type { Automation as V2Automation, Step } from '../automation-v2/schema';

type Gear = Weapon | Armor;

const isWeapon = (gear: Gear): gear is Weapon => 'slot' in gear;

/** Task Z4: whether an automation block is v2 (`rules`), as the mixed loader tells them apart. */
const isV2 = (automation: unknown): automation is V2Automation =>
  typeof automation === 'object' && automation !== null && Object.hasOwn(automation, 'rules');

/**
 * The attachment an item carries (task Z4): the `attach` step of a v2 item's passive rule, whose `automation` is the v2 block its
 * gear gains. A v1 item runs nowhere (task M2) and attaches nothing.
 */
export function attachmentDef(item: InventoryItem): AttachmentDef | undefined {
  if (item.custom) return undefined;
  const automation: unknown = item.automation;
  if (!isV2(automation)) return undefined;
  for (const rule of automation.rules) {
    if (rule.trigger.type !== 'passive') continue;
    const step = rule.steps.find((candidate): candidate is Extract<Step, { type: 'attach' }> => candidate.type === 'attach');
    if (!step) continue;
    const { type: _type, ...definition } = step;
    return definition as unknown as AttachmentDef;
  }
  return undefined;
}

/**
 * Task Z4: a v1 block that says nothing (`{}`, or only empty lists): it behaves as no automation, so a v2 attachment may join it
 * (the merge then yields the attachment's v2 block). No maintained gear has one; edited or imported gear may.
 */
function isEmptyV1(automation: unknown): boolean {
  return typeof automation === 'object' && automation !== null && !isV2(automation)
    && Object.values(automation).every(value => value === undefined || Array.isArray(value) && value.length === 0);
}

/** Task Z4: a v2 rule ID the gear's automation and the attachments already on it share with `def`'s automation, if any. */
function clashingRule(gear: Gear, def: AttachmentDef): string | undefined {
  const extra: unknown = def.automation;
  if (!isV2(extra)) return undefined;
  const held = new Set([gear.attachmentBase?.automation ?? (gear.attachments?.length ? undefined : gear.automation),
    ...(gear.attachments ?? []).map(attachment => attachmentDef(attachment.item)?.automation)]
    .flatMap(automation => isV2(automation) ? automation.rules.map(rule => rule.id) : []));
  return extra.rules.find(rule => held.has(rule.id))?.id;
}

/** Why `gear` cannot receive `item`, or null when it can. */
export function attachBlocker(gear: Gear, def: AttachmentDef): string | null {
  if ((def.to === 'weapon') !== isWeapon(gear)) return `Attach this to ${def.to === 'weapon' ? 'a weapon' : 'armor'}.`;
  if (isWeapon(gear) && gear.generated) return 'Generated weapons cannot hold attachments.';
  const requires = def.requires ?? {};
  if (requires.noFeature && gear.feature) return `${gear.name} already has a feature.`;
  if (isWeapon(gear)) {
    if (requires.range && gear.range.toLowerCase() !== requires.range.toLowerCase()) return `Requires a ${requires.range} weapon.`;
    if (requires.damageType && gear.damageType !== requires.damageType) return `Requires a ${requires.damageType === 'phys' ? 'physical' : 'magic'} weapon.`;
    if (def.trait && gear.attachments?.some(a => attachmentDef(a.item)?.trait)) return `${gear.name} already has an attack-trait attachment.`;
  }
  if (requires.nameIncludes?.length && !requires.nameIncludes.some(part => gear.name.toLowerCase().includes(part.toLowerCase())))
    return `Requires a ${requires.nameIncludes.join(' or ')}.`;
  // Task Z4: v1 merges an attachment's automation into its gear's. A v1 block and a v2 block cannot be merged into one source, and
  // two v2 rules of one ID would be one rule, so such an attachment is refused instead of losing either behaviour.
  const base = gear.attachments?.length ? gear.attachmentBase?.automation : gear.automation;
  const kinds = new Set([base, ...(gear.attachments ?? []).map(a => attachmentDef(a.item)?.automation), def.automation]
    .filter(automation => automation !== undefined && !isEmptyV1(automation)).map(automation => isV2(automation)));
  if (kinds.size > 1) return `${gear.name}'s automation and this attachment's use different automation formats.`;
  const clash = clashingRule(gear, def);
  if (clash) return `${gear.name} already has the automation rule "${clash}" this attachment adds.`;
  return null;
}

/** Equipped and carried gear that can receive this attachable item. */
export function attachTargets(c: CharacterSheet, def: AttachmentDef): Gear[] {
  const gear: Gear[] = def.to === 'weapon' ? [...c.activeWeapons, ...c.carriedWeapons]
    : [...(c.activeArmor ? [c.activeArmor] : []), ...c.carriedArmor];
  return gear.filter(g => !attachBlocker(g, def));
}

/**
 * v1 merges an attachment's automation into its gear's: list fields are appended and other fields kept from the gear. Task Z4: a v2
 * block merges the same way (its `rules` and `notes` appended, `texts` and `presentation` fields kept from the gear); the blocker
 * refuses mixing a v1 and a v2 block, or two rules of one ID.
 */
function mergeAutomation(base: Automation | undefined, extra: Automation | undefined): Automation | undefined {
  if (!extra) return base && structuredClone(base);
  // An empty v1 block joins a v2 attachment as no automation, so the result is a v2 block, never a hybrid.
  if (isV2(extra) && isEmptyV1(base)) base = undefined;
  const out = structuredClone(base ?? {}) as Record<string, unknown>;
  for (const [key, value] of Object.entries(structuredClone(extra))) {
    const current = out[key];
    if (Array.isArray(value)) out[key] = Array.isArray(current) ? [...current, ...value] : value;
    else if (current === undefined) out[key] = value;
    else if (isV2(extra) && (key === 'texts' || key === 'presentation') && typeof current === 'object' && typeof value === 'object')
      out[key] = { ...value as object, ...current as object };
  }
  return out as Automation;
}

function recompute(gear: Gear): void {
  const base = gear.attachmentBase ?? {};
  const defs = (gear.attachments ?? []).map(a => attachmentDef(a.item)).filter((d): d is AttachmentDef => !!d);
  const feature = [...defs].reverse().find(d => d.feature)?.feature ?? base.feature;
  if (feature) gear.feature = structuredClone(feature); else delete gear.feature;
  const automation = defs.reduce<Automation | undefined>((auto, d) => mergeAutomation(auto, d.automation), base.automation);
  if (automation) gear.automation = automation; else delete gear.automation;
  if (isWeapon(gear)) {
    const trait = [...defs].reverse().find(d => d.trait)?.trait ?? (base as Weapon['attachmentBase'])?.trait;
    if (trait) gear.trait = trait;
  }
}

/** Moves one unit of `item` onto `gear`, which gains the item's feature/automation/trait. Returns report lines. */
export function attachItem(c: CharacterSheet, item: InventoryItem, gear: Gear): string[] {
  const def = attachmentDef(item);
  if (!def) throw new Error(`${item.name} cannot be attached.`);
  if (!c.inventory.includes(item) || item.qty < 1) throw new Error(`No ${item.name} left to attach.`);
  const blocker = attachBlocker(gear, def);
  if (blocker) throw new Error(blocker);
  if (!gear.attachments?.length) {
    gear.attachmentBase = {
      ...(gear.feature ? { feature: structuredClone(gear.feature) } : {}),
      ...(gear.automation ? { automation: structuredClone(gear.automation) } : {}),
      ...(isWeapon(gear) ? { trait: gear.trait } : {}),
    };
  }
  gear.attachments = [...gear.attachments ?? [], { item: { ...structuredClone(item), qty: 1 } }];
  item.qty--;
  if (item.qty <= 0) c.inventory = c.inventory.filter(i => i !== item);
  recompute(gear);
  return [`Attached ${item.name} to ${gear.name}.`,
    ...(def.feature ? [`${gear.name} gains ${def.feature.name}.`] : []),
    ...(def.trait ? [`${gear.name} attacks use ${def.trait}.`] : [])];
}

/** Removes the attachment at `index` from `gear`, restoring the baseline when none remain, and returns the item. */
export function detachItem(c: CharacterSheet, gear: Gear, index: number): string[] {
  const attachment = gear.attachments?.[index];
  if (!attachment) throw new Error('That attachment is no longer on this gear.');
  gear.attachments = gear.attachments!.filter((_, i) => i !== index);
  if (!gear.attachments.length) {
    const base = gear.attachmentBase ?? {};
    if (base.feature) gear.feature = structuredClone(base.feature); else delete gear.feature;
    if (base.automation) gear.automation = structuredClone(base.automation); else delete gear.automation;
    if (isWeapon(gear) && (base as Weapon['attachmentBase'])?.trait) gear.trait = (base as Weapon['attachmentBase'])!.trait!;
    delete gear.attachments;
    delete gear.attachmentBase;
  } else recompute(gear);
  const stack = c.inventory.find(i => !i.custom && i.name === attachment.item.name && i.type === attachment.item.type);
  if (stack) stack.qty++;
  else c.inventory.push({ ...attachment.item, qty: 1 });
  return [`Detached ${attachment.item.name} from ${gear.name}.`];
}

