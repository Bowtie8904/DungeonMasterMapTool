export const CATALOG_FORMAT = 'dmmap-daggerheart';
export const CATALOG_VERSION = 2;
export const CATEGORIES = ['ancestries', 'armor', 'classes', 'communities', 'consumables',
  'domain-cards', 'items', 'transformations', 'weapons'] as const;
export const TRAITS = ['Agility', 'Strength', 'Finesse', 'Instinct', 'Presence', 'Knowledge'] as const;

export type Category = typeof CATEGORIES[number];
export type Trait = typeof TRAITS[number];
export type Track = 'hp' | 'stress' | 'hope' | 'armor';
export type Duration = 'manual' | 'rest' | 'shortRest' | 'longRest' | 'scene' | 'session';
export type Reset = Exclude<Duration, 'manual'>;
export type Expression = { expr: string };
export type NumberValue = number | Expression;
export type BooleanValue = boolean | Expression;
export type Value = string | number | boolean | Expression | Value[] | { [key: string]: Value };
export type ValueType = 'number' | 'boolean' | 'string' | 'actor' | 'roll' | 'entity' | 'effect' | 'resource'
  | { array: ValueType; maxItems: number }
  | { object: Record<string, ValueType> };
export type ResourceRef = { track: Track } | { resource: string } | Expression;
export type Stat = 'evasion' | 'armorScore' | 'majorThreshold' | 'severeThreshold' | 'thresholds'
  | 'proficiency' | 'loadoutMax' | 'traits' | `trait.${Trait}`;
export type RollTarget = 'any' | 'duality' | 'trait' | 'action' | 'reaction' | 'attack' | 'damage'
  | 'spellcast' | `trait:${Trait}` | `source:${string}`;

export interface Texts {
  button?: string;
  blocked?: string;
  chatButton?: string;
  roll?: string;
  reportTitle?: string;
  report?: string[];
  name?: string;
  option?: string;
  optionNote?: string;
  applied?: string;
}

export type Trigger =
  | { type: 'passive' }
  | { type: 'action'; timing?: 'action' | 'downtime' | 'rest'; visibility?: 'sheet' | 'chat' | 'both' }
  | { type: 'roll'; phase: 'before' | 'after'; on: RollTarget;
      activation: 'automatic' | 'optional' | 'required'; audience?: 'self' | 'ally' | 'any';
      scope?: 'any' | 'sourceWeapon' | 'primaryWeapon' | 'secondaryWeapon' | 'anyWeapon';
      defaultOn?: boolean; section?: 'result' | 'feature' | 'other' }
  | { type: 'event'; event: 'source.acquired' | 'source.removed' | 'character.created' | 'character.leveled'
      | 'rest.completed' | 'scene.ended' | 'session.started' | 'damage.before' | 'damage.after' };

export interface Rule {
  id: string;
  trigger: Trigger;
  condition?: BooleanValue;
  label?: string;
  description?: string;
  texts?: Texts;
  steps: Step[];
}

export interface Dice {
  count: NumberValue;
  sides: NumberValue;
  bonus?: NumberValue;
}

export interface Effect {
  key: string;
  name: string;
  kind: 'buff' | 'debuff';
  duration: Duration;
  stacking: 'stack' | 'replaceSource' | 'replaceKey';
  text?: string;
  bindings?: Record<string, Value>;
  automation?: Automation;
}

export type Step =
  | { type: 'resource'; id: string; label: string; initial: NumberValue; max?: NumberValue }
  | { type: 'counter'; id: string; max: NumberValue; per: Reset }
  | { type: 'modify'; stat: Stat; value: NumberValue }
  | { type: 'grant'; stat: 'hp' | 'stress' | 'hope' | 'armor' | Stat; amount: NumberValue;
      lifetime: 'source' | 'permanent' }
  | { type: 'spend'; resource: ResourceRef; amount: NumberValue }
  | { type: 'change'; resource: ResourceRef; operation: 'gain' | 'clear' | 'mark' | 'set';
      amount: NumberValue | 'all'; target?: Expression; as?: string }
  | { type: 'use'; counter: string }
  | { type: 'consumeItem'; amount: NumberValue }
  | { type: 'roll'; dice: Dice; label?: string; as: string }
  | { type: 'rollModifier'; value?: NumberValue; dice?: Dice }
  | { type: 'rollOutcome'; outcome: 'hope' | 'fear' }
  | { type: 'editDice'; roll: Expression; operation: 'reroll' | 'double' | 'set' | 'remove';
      where: BooleanValue; value?: NumberValue; as?: string }
  | { type: 'choose'; prompt: string; options: { id: string; label: string; condition?: BooleanValue }[];
      min: number; max: number; as: string }
  | { type: 'selectTargets'; prompt: string; from: 'connectedParty' | 'allActors'; includeSelf: boolean;
      min: number; max: number; filter?: BooleanValue; as: string }
  | { type: 'let'; value: Value; as: string }
  | { type: 'branch'; condition: BooleanValue; then: Step[]; else?: Step[] }
  | { type: 'forEach'; collection: Expression; item: string; maxIterations: number; steps: Step[] }
  | { type: 'call'; template: string; args: Record<string, Value>; as?: string }
  | { type: 'handler'; handler: string; args: Record<string, Value>; as?: string }
  | { type: 'applyEffect'; effect: Effect; target?: Expression; as?: string }
  | { type: 'removeEffect'; key: string; target?: Expression }
  | { type: 'createEntity'; kind: string; name: string; stats: Record<string, NumberValue>; as: string }
  | { type: 'setMode'; group: string; mode: string; effect: Effect }
  | { type: 'report'; text: string; values?: Record<string, Value> };

export interface Automation {
  rules: Rule[];
  notes?: string[];
  texts?: Texts;
}

export interface Signature {
  parameters: Record<string, ValueType>;
  output?: ValueType;
}

export interface Template {
  id: string;
  parameters: Record<string, ValueType>;
  steps: Step[];
  returns?: { type: ValueType; value: Value };
}

// Content metadata is opaque JSON. Only these explicit source positions contain executable automation.
export interface CatalogSource extends Record<string, unknown> {
  name: string;
  automation?: Automation;
  features?: CatalogSource[];
  spells?: CatalogSource[];
}

export interface CatalogEntry extends CatalogSource {
  id: string;
}

export interface Catalog extends Record<string, unknown> {
  format: typeof CATALOG_FORMAT;
  version: typeof CATALOG_VERSION;
  category: Category;
  label?: string;
  entries: CatalogEntry[];
  templates?: Template[];
}

export interface ValidationOptions {
  handlers?: Readonly<Record<string, Signature>>;
}
