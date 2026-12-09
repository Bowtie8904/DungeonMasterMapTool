// Minimal top-down die shapes for roll cards: an outline, faint face lines, and the faces around the numbered face one
// flat step darker. Drawn in a 46x46 box (the die's size in CSS pixels), corners on half pixels so 1px lines stay sharp; the colours come from CSS (`.die-shape` in chat.css).

const SVG_NS = 'http://www.w3.org/2000/svg';

interface DieShape {
  outline: string;
  /** The face that carries the number. */
  front: string;
  /** The other visible faces (drawn as faint lines). */
  sides: string[];
  /** No darker side faces: every face is seen the same from above. */
  flat?: boolean;
}

const D10: DieShape = {
  outline: '23,1.5 43.5,21.5 23,44.5 2.5,21.5',
  front: '23,1.5 35.5,23.5 23,33.5 10.5,23.5',
  sides: ['23,1.5 2.5,21.5 10.5,23.5', '23,1.5 43.5,21.5 35.5,23.5', '2.5,21.5 10.5,23.5 23,33.5 23,44.5', '43.5,21.5 35.5,23.5 23,33.5 23,44.5'],
};

const SHAPES: Readonly<Record<number, DieShape>> = {
  4: { outline: '23,2.5 43.5,41.5 2.5,41.5', front: '23,2.5 23,27.5 2.5,41.5', sides: ['23,2.5 43.5,41.5 23,27.5', '2.5,41.5 23,27.5 43.5,41.5'], flat: true },
  8: {
    outline: '23,1.5 43.5,23.5 23,44.5 2.5,23.5',
    front: '23,1.5 37.5,31.5 8.5,31.5',
    sides: ['23,1.5 2.5,23.5 8.5,31.5', '23,1.5 43.5,23.5 37.5,31.5', '2.5,23.5 8.5,31.5 23,44.5', '8.5,31.5 37.5,31.5 23,44.5', '37.5,31.5 43.5,23.5 23,44.5'],
  },
  10: D10,
  12: {
    outline: '23,0.5 36.5,4.5 44.5,16.5 44.5,29.5 36.5,41.5 23,45.5 9.5,41.5 1.5,29.5 1.5,16.5 9.5,4.5',
    front: '23,10.5 34.5,19.5 30.5,32.5 15.5,32.5 11.5,19.5',
    sides: ['23,10.5 23,0.5 36.5,4.5 44.5,16.5 34.5,19.5', '34.5,19.5 44.5,16.5 44.5,29.5 36.5,41.5 30.5,32.5', '30.5,32.5 36.5,41.5 23,45.5 9.5,41.5 15.5,32.5', '15.5,32.5 9.5,41.5 1.5,29.5 1.5,16.5 11.5,19.5', '11.5,19.5 1.5,16.5 9.5,4.5 23,0.5 23,10.5'],
  },
  20: {
    outline: '23,0.5 42.5,11.5 42.5,34.5 23,45.5 3.5,34.5 3.5,11.5',
    front: '23,8.5 35.5,30.5 10.5,30.5',
    sides: ['23,8.5 35.5,30.5 42.5,11.5', '35.5,30.5 10.5,30.5 23,45.5', '10.5,30.5 23,8.5 3.5,11.5', '3.5,11.5 23,0.5 23,8.5', '23,0.5 42.5,11.5 23,8.5', '42.5,11.5 42.5,34.5 35.5,30.5', '42.5,34.5 23,45.5 35.5,30.5', '23,45.5 3.5,34.5 10.5,30.5', '3.5,34.5 3.5,11.5 10.5,30.5'],
  },
  100: D10,
};

/** Whether `sides` is a standard die (d2 as a coin, d4, d6, d8, d10, d12, d20, d100) that has its own shape. */
export function hasDieShape(sides: number): boolean {
  return sides === 2 || sides === 6 || Object.prototype.hasOwnProperty.call(SHAPES, sides);
}

function part(tag: 'polygon' | 'rect' | 'circle', cls: string, attributes: Record<string, string>): SVGElement {
  const node = document.createElementNS(SVG_NS, tag) as SVGElement;
  node.setAttribute('class', cls);
  for (const [name, value] of Object.entries(attributes)) node.setAttribute(name, value);
  return node;
}

/** The shape of a d`sides` die as an SVG element hidden from assistive technology, or null for a non-standard die. */
export function dieShape(sides: number): SVGSVGElement | null {
  if (!hasDieShape(sides)) return null;
  const svg = document.createElementNS(SVG_NS, 'svg') as SVGSVGElement;
  svg.setAttribute('viewBox', '0 0 46 46');
  svg.setAttribute('aria-hidden', 'true');
  svg.setAttribute('class', 'die-shape');
  if (sides === 2) {
    // A coin: a round body with a raised inner rim.
    svg.append(part('circle', 'die-body', { cx: '23', cy: '23', r: '20.5' }), part('circle', 'die-line', { cx: '23', cy: '23', r: '16.5' }),
      part('circle', 'die-edge', { cx: '23', cy: '23', r: '20.5' }));
    return svg;
  }
  if (sides === 6) {
    const square = { x: '4.5', y: '4.5', width: '37', height: '37', rx: '3.5' };
    svg.append(part('rect', 'die-body', square), part('rect', 'die-edge', square));
    return svg;
  }
  const shape = SHAPES[sides];
  svg.append(part('polygon', 'die-body', { points: shape.outline }));
  if (!shape.flat) svg.append(part('polygon', 'die-shade', { points: shape.outline }));
  for (const side of shape.sides) svg.append(part('polygon', 'die-line', { points: side }));
  svg.append(part('polygon', `die-front${shape.flat ? ' flat' : ''}`, { points: shape.front }),
    part('polygon', 'die-edge', { points: shape.outline }));
  return svg;
}
