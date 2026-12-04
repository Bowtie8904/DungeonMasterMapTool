/** Creates an element with properties (`class` and `style` as text) and children. */
export function el<K extends keyof HTMLElementTagNameMap>(
  tag: K,
  props: Omit<Partial<HTMLElementTagNameMap[K]>, 'style'> & { class?: string; style?: string } = {} as never,
  ...children: Array<Node | string>
): HTMLElementTagNameMap[K] {
  const e = document.createElement(tag);
  const { class: cls, style, ...rest } = props as Record<string, unknown>;
  if (cls) e.className = String(cls);
  if (style) e.style.cssText = String(style);
  Object.assign(e, rest);
  for (const c of children) e.append(c);
  return e;
}
