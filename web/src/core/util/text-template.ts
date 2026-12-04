// The template syntax of player-visible texts: `{name}` placeholders, `{{` and `}}` for literal braces. A leaf module, read by
// the shared texts file (daggerheart/text-catalog.ts), the texts of catalog rules (daggerheart/texts.ts) and the automation engine.

export type TextVars = Record<string, string | number | undefined>;

const TOKEN = /\{\{|\}\}|\{([A-Za-z_][A-Za-z0-9_]*)\}/g;

/** Replaces `{name}` placeholders. `{{` and `}}` are literal braces; unknown or undefined placeholders stay literal. */
export function formatText(template: string, vars: TextVars = {}): string {
  return template.replace(TOKEN, (token, name?: string) => {
    if (token === '{{') return '{';
    if (token === '}}') return '}';
    const value = Object.prototype.hasOwnProperty.call(vars, name!) ? vars[name!] : undefined;
    return value === undefined ? token : String(value);
  });
}

/** Names of all placeholders used by a template, in order of appearance. */
export function templatePlaceholders(template: string): string[] {
  const names: string[] = [];
  for (const m of template.matchAll(TOKEN)) if (m[1]) names.push(m[1]);
  return names;
}
