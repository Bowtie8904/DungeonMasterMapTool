// What the step validators (steps/) and the size checks (size.ts) use of the `Validator`: its shared checks and the state
// of the validation. The validator implements it, so those modules depend on this interface and not on the class.

import type { Automation, Category, Dice, ResourceRef, Signature, Step, Template, Trigger, Value, ValueType } from '../schema';
import type { Context, Declarations } from './scope';

export interface Checker {
  readonly category: Category | undefined;
  /** Templates by ID: the options' libraries and the catalog's own, with their JSON Pointers. */
  readonly templates: ReadonlyMap<string, { value: Template; path: string }>;
  /** Measured template sizes by ID. */
  readonly sizes: Map<string, { count: number; depth: number }>;
  readonly handlers: Readonly<Record<string, Signature>>;
  /** The depth of effect automation being validated (an effect's damage.after rules and unarmored base never run). */
  effectDepth: number;
  /** Checks a nested automation block (an effect's, a feature's, an attachment's) as its own source; returns its declarations. */
  automation(automation: Automation, path: string, inventory?: boolean, parameters?: Record<string, ValueType>,
    singleRulePath?: string): Declarations;
  /** Checks a step list; `topLevel` steps stand directly in a rule. */
  steps(steps: Step[], path: string, context: Context, topLevel?: boolean): void;
  /** Checks a value against `expected` and returns its type. */
  value(value: Value, path: string, context: Context, expected?: ValueType): ValueType;
  resource(ref: ResourceRef, path: string, context: Context): void;
  dice(dice: Dice, path: string, context: Context): void;
  binding(name: string, type: ValueType, path: string, context: Context, root?: string): void;
  arguments(args: Record<string, Value>, parameters: Record<string, ValueType>, path: string, context: Context): void;
  bounds(step: { min: Value; max: Value; maxLimit?: number }, path: string, context: Context, limit: number | undefined,
    message: string): number;
  substitutions(values: Record<string, Value>, text: string, textPath: string, at: string, context: Context,
    builtin?: readonly string[]): void;
  templateContext(id: string, trigger: Trigger | undefined, path: string, inventory?: boolean): void;
}
