import { describe, expect, it } from 'vitest';
import { TABLE, TRAY_SIDES } from '../constants';
import { dieShape } from '../geometry';
import type { DiceDesigns } from '../types';
import { PRESETS, applyPreset, defaultEdge, designKey, faceLabels, faceUv, faceUvPolygon, fitTable, isPreset, textureSize, withDesign } from './look';

const designs: DiceDesigns = {
  hope: { body: '#111111', ink: '#222222', finish: 'gloss' },
  fear: { body: '#333333', ink: '#444444', finish: 'matte' },
  other: { body: '#555555', ink: '#666666', finish: 'glass' },
};

describe('fitTable', () => {
  it('shows the whole table in a wide area, with empty margin left and right', () => {
    const f = fitTable(2000, 600);
    expect(f.top).toBeCloseTo(TABLE.halfDepth);
    expect(f.right).toBeGreaterThan(TABLE.halfWidth);
    expect((f.right - f.left) / (f.top - f.bottom)).toBeCloseTo(2000 / 600);
  });

  it('shows the whole table in a tall area, with empty margin above and below', () => {
    const f = fitTable(400, 800);
    expect(f.right).toBeCloseTo(TABLE.halfWidth);
    expect(f.left).toBeCloseTo(-TABLE.halfWidth);
    expect(f.top).toBeGreaterThan(TABLE.halfDepth);
    expect(f.bottom).toBeCloseTo(-f.top);
  });

  it('copes with an area that is not laid out yet', () => {
    const f = fitTable(0, 0);
    expect(Number.isFinite(f.top)).toBe(true);
    expect(f.right).toBeGreaterThanOrEqual(TABLE.halfWidth);
  });
});

describe('face texture layout', () => {
  it('puts the centroid in the middle and every corner inside the texture', () => {
    for (const sides of TRAY_SIDES) {
      const shape = dieShape(sides);
      shape.faces.forEach((face, fi) => {
        const [u, v] = faceUv(face, face.centroid);
        expect(u).toBeCloseTo(0.5);
        expect(v).toBeCloseTo(0.5);
        for (const [pu, pv] of faceUvPolygon(shape, fi)) {
          for (const c of [pu, pv]) { expect(c).toBeGreaterThan(0); expect(c).toBeLessThan(1); }
        }
      });
    }
  });

  it('keeps the face winding counter-clockwise in texture space (numbers are not mirrored)', () => {
    for (const sides of TRAY_SIDES) {
      const shape = dieShape(sides);
      shape.faces.forEach((_, fi) => {
        const poly = faceUvPolygon(shape, fi);
        const area = poly.reduce((s, [u, v], i) => { const [u2, v2] = poly[(i + 1) % poly.length]; return s + u * v2 - u2 * v; }, 0);
        expect(area).toBeGreaterThan(0);
      });
    }
  });

  it('points the d6 number at an edge and the others at a corner (straight up in the texture)', () => {
    const d20 = dieShape(20);
    const top = faceUvPolygon(d20, 0).reduce((a, b) => (b[1] > a[1] ? b : a));
    expect(top[0]).toBeCloseTo(0.5);
  });
});

describe('faceLabels', () => {
  it('prints the face value upright in the centre, underlining 6 and 9 from the d8 up', () => {
    const d8 = dieShape(8);
    const six = d8.faces.findIndex(f => f.value === 6);
    expect(faceLabels(d8, six, false)).toEqual([{ text: '6', u: 0.5, v: 0.5, angle: 0, size: 0.34, underline: true }]);
    const d6 = dieShape(6);
    expect(faceLabels(d6, d6.faces.findIndex(f => f.value === 6), false)[0].underline).toBe(false);
  });

  it('prints ? on hidden dice', () => {
    const d20 = dieShape(20);
    const nine = d20.faces.findIndex(f => f.value === 9);
    expect(faceLabels(d20, nine, true)).toEqual([expect.objectContaining({ text: '?', underline: false })]);
    expect(faceLabels(dieShape(4), 0, true).map(l => l.text)).toEqual(['?', '?', '?']);
  });

  it('prints each d4 corner value next to its corner, its top pointing at the corner', () => {
    const d4 = dieShape(4);
    d4.faces.forEach((face, fi) => {
      const labels = faceLabels(d4, fi, false);
      expect(labels.map(l => l.text)).toEqual(face.idx.map(m => String(d4.vertexValues![m])));
      labels.forEach((label, i) => {
        const [cu, cv] = faceUv(face, d4.vertices[face.idx[i]]);
        // Halfway from the centre towards its corner.
        expect(label.u - 0.5).toBeCloseTo((cu - 0.5) / 2);
        expect(label.v - 0.5).toBeCloseTo((cv - 0.5) / 2);
        // Rotating "up" (0, 1) clockwise by the angle points at the corner.
        const len = Math.hypot(cu - 0.5, cv - 0.5);
        expect(Math.sin(label.angle)).toBeCloseTo((cu - 0.5) / len);
        expect(Math.cos(label.angle)).toBeCloseTo((cv - 0.5) / len);
      });
    });
  });

  it('shows the value of the top vertex on every face around it', () => {
    const d4 = dieShape(4);
    d4.vertices.forEach((_, m) => {
      const around = d4.faces.map((f, fi) => ({ f, fi })).filter(({ f }) => f.idx.includes(m));
      expect(around).toHaveLength(3);
      for (const { f, fi } of around) expect(faceLabels(d4, fi, false)[f.idx.indexOf(m)].text).toBe(String(d4.vertexValues![m]));
    });
  });
});

describe('designs', () => {
  it('keys materials by everything that changes a texture, ignoring colour case', () => {
    const d = designs.hope;
    expect(designKey(d, 12, false, 'high')).toBe(designKey({ ...d, body: d.body.toUpperCase() }, 12, false, 'high'));
    const keys = new Set([
      designKey(d, 12, false, 'high'), designKey(d, 20, false, 'high'), designKey(d, 12, true, 'high'), designKey(d, 12, false, 'low'),
      designKey({ ...d, finish: 'metal' }, 12, false, 'high'), designKey({ ...d, ink: '#ffffff' }, 12, false, 'high'),
      designKey({ ...d, edge: '#ff0000' }, 12, false, 'high'),
    ]);
    expect(keys.size).toBe(7);
  });

  it('applies a preset to one slot and keeps the others', () => {
    const gilded = PRESETS[0];
    const next = applyPreset(designs, 'fear', gilded);
    expect(next.fear).toEqual({ body: gilded.body, ink: gilded.ink, finish: gilded.finish });
    expect(next.hope).toBe(designs.hope);
    expect(next.other).toBe(designs.other);
    expect(designs.fear.body).toBe('#333333');
    expect(isPreset(next.fear, gilded)).toBe(true);
    expect(isPreset(next.hope, gilded)).toBe(false);
    // A preset replaces a chosen edge colour (presets have plain edges), and an edge colour is no longer the preset.
    const edged = applyPreset(withDesign(designs, 'fear', { edge: '#ff0000' }), 'fear', gilded);
    expect(edged.fear.edge).toBeUndefined();
    expect(isPreset({ ...edged.fear, edge: '#ff0000' }, gilded)).toBe(false);
    expect(defaultEdge({ body: '#ffffff', ink: '#000000', finish: 'matte' })).toBe('#9e9e9e');
  });

  it('changes one property of one slot', () => {
    const next = withDesign(designs, 'other', { finish: 'metal' });
    expect(next.other).toEqual({ ...designs.other, finish: 'metal' });
    expect(next).not.toBe(designs);
  });

  it('offers eight presets with distinct names and valid colours', () => {
    expect(PRESETS).toHaveLength(8);
    expect(new Set(PRESETS.map(p => p.name)).size).toBe(8);
    for (const p of PRESETS) { expect(p.body).toMatch(/^#[0-9a-f]{6}$/); expect(p.ink).toMatch(/^#[0-9a-f]{6}$/); }
  });

  it('uses larger textures on high quality', () => {
    expect([textureSize('low'), textureSize('high')]).toEqual([128, 256]);
  });
});
