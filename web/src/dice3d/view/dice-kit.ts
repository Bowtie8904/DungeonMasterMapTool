/**
 * Die meshes' shared parts for one renderer: a geometry per die size (one material group per face) and the face
 * materials per (design, size, hidden, quality). Dice share these; a die clones its materials only while it fades.
 * Unused material sets are kept for reuse until more than `KEEP_UNUSED` pile up.
 */
import { BufferGeometry, CanvasTexture, Float32BufferAttribute, MeshPhysicalMaterial, MeshStandardMaterial, SRGBColorSpace, type Texture } from 'three';
import type { TraySides } from '../constants';
import { dieShape } from '../geometry';
import type { DieDesign } from '../types';
import { paintAlpha, paintFace, paintSurface, type FaceArt, type Paint2D } from './face-paint';
import { loadFont } from './fonts';
import { paintTexture } from './texture';
import { FINISH, designKey, seeThrough, faceLabels, faceUv, faceUvPolygon, textureSize, type Quality } from './look';

const KEEP_UNUSED = 12;

interface MaterialSet { materials: MeshStandardMaterial[]; textures: Texture[]; users: number; disposed?: boolean }

/**
 * A die geometry: per face a fan of triangles with the face normal and texture coordinates, in its own group. A coin's rim
 * faces take the round normal at each corner instead, so the rim shades as one smooth band.
 */
export function dieGeometry(sides: TraySides): BufferGeometry {
  const shape = dieShape(sides);
  const pos: number[] = [], nor: number[] = [], uv: number[] = [];
  const geometry = new BufferGeometry();
  shape.faces.forEach((face, fi) => {
    const start = pos.length / 3;
    const pts = face.idx.map(m => shape.vertices[m]);
    for (let t = 1; t < pts.length - 1; t++) {
      for (const p of [pts[0], pts[t], pts[t + 1]]) {
        pos.push(p[0], p[1], p[2]);
        if (sides === 2 && !face.value) {
          const r = Math.hypot(p[0], p[2]);
          nor.push(p[0] / r, 0, p[2] / r);
        } else nor.push(face.normal[0], face.normal[1], face.normal[2]);
        uv.push(...faceUv(face, p));
      }
    }
    geometry.addGroup(start, pos.length / 3 - start, fi);
  });
  geometry.setAttribute('position', new Float32BufferAttribute(pos, 3));
  geometry.setAttribute('normal', new Float32BufferAttribute(nor, 3));
  geometry.setAttribute('uv', new Float32BufferAttribute(uv, 2));
  return geometry;
}

/** A texture painted by `paint`; `repaints` collects how to paint it again (once a font has loaded). */
function canvasTexture(n: number, paint: (ctx: CanvasRenderingContext2D) => void, repaints: Array<() => void>): CanvasTexture {
  const canvas = document.createElement('canvas');
  canvas.width = canvas.height = n;
  const ctx = canvas.getContext('2d')!;
  paint(ctx);
  const texture = new CanvasTexture(canvas);
  texture.anisotropy = 4;
  repaints.push(() => { ctx.clearRect(0, 0, n, n); paint(ctx); texture.needsUpdate = true; });
  return texture;
}

function buildMaterials(design: DieDesign, sides: TraySides, hidden: boolean, quality: Quality, faces?: readonly string[]): MaterialSet {
  const shape = dieShape(sides);
  const n = textureSize(quality);
  const finish = FINISH[design.finish];
  const textures: Texture[] = [];
  const repaints: Array<() => void> = [];
  const materials = shape.faces.map((face, fi) => {
    const outline = faceUvPolygon(shape, fi);
    // A coin's cap gets a raised inner rim; its rim faces are one smooth band (no face edges).
    const art: FaceArt = { design, outline, labels: faceLabels(shape, fi, hidden, faces), textured: !!design.texture,
      ...sides === 2 && (face.value ? { innerRim: true } : { smooth: true }) };
    const body = design.texture ? new ImageData(paintTexture(design, face, outline, n, quality === 'low' ? 1 : 2) as Uint8ClampedArray<ArrayBuffer>, n, n) : null;
    const map = canvasTexture(n, ctx => {
      if (body) ctx.putImageData(body, 0, 0);
      paintFace(ctx as Paint2D, n, art);
    }, repaints);
    map.colorSpace = SRGBColorSpace;
    const surface = canvasTexture(n, ctx => paintSurface(ctx, n, art), repaints);
    textures.push(map, surface);
    if (seeThrough(design.finish)) {
      // Glass: a clear-coated body the map shows through (alpha map), opaque numbers, and the far faces drawn first so the
      // die has depth. No refraction ("transmission"): it only bends what is inside the 3D scene, and the map is not.
      const alphaMap = canvasTexture(n, ctx => paintAlpha(ctx, n, art), repaints);
      textures.push(alphaMap);
      return new MeshPhysicalMaterial({
        map, roughnessMap: surface, metalnessMap: surface, alphaMap, roughness: 1, metalness: 1, envMapIntensity: 1.3,
        clearcoat: 1, clearcoatRoughness: 0.04, transparent: true, opacity: finish.opacity,
      });
    }
    return new MeshStandardMaterial({
      map, roughnessMap: surface, metalnessMap: surface, roughness: 1, metalness: 1, envMapIntensity: 0.9,
      transparent: finish.opacity < 1, opacity: finish.opacity,
    });
  });
  const set: MaterialSet = { materials, textures, users: 0 };
  // Numbers painted before their font arrived are painted again with it.
  loadFont(design.font)?.then(() => { if (!set.disposed) for (const repaint of repaints) repaint(); });
  return set;
}

export class DiceKit {
  private readonly geometries = new Map<TraySides, BufferGeometry>();
  private readonly sets = new Map<string, MaterialSet>();

  constructor(readonly quality: Quality) {}

  geometry(sides: TraySides): BufferGeometry {
    let geometry = this.geometries.get(sides);
    if (!geometry) { geometry = dieGeometry(sides); this.geometries.set(sides, geometry); }
    return geometry;
  }

  key(design: DieDesign, sides: TraySides, hidden: boolean, faces?: readonly string[]): string {
    return designKey(design, sides, hidden, this.quality, faces);
  }

  /** The face materials for a die (shared; counted until `release`). */
  acquire(design: DieDesign, sides: TraySides, hidden: boolean, faces?: readonly string[]): MeshStandardMaterial[] {
    const key = this.key(design, sides, hidden, faces);
    let set = this.sets.get(key);
    if (set) this.sets.delete(key); // re-inserted below: the map stays in order of last use
    else set = buildMaterials(design, sides, hidden, this.quality, faces);
    this.sets.set(key, set);
    set.users++;
    return set.materials;
  }

  release(key: string): void {
    const set = this.sets.get(key);
    if (set) set.users = Math.max(0, set.users - 1);
  }

  /** Frees unused material sets, oldest first, until at most `keep` unused ones are left. */
  prune(keep = KEEP_UNUSED): void {
    const unused = [...this.sets].filter(([, set]) => set.users === 0);
    for (const [key, set] of unused.slice(0, Math.max(0, unused.length - keep))) {
      disposeSet(set);
      this.sets.delete(key);
    }
  }

  dispose(): void {
    for (const set of this.sets.values()) disposeSet(set);
    this.sets.clear();
    for (const geometry of this.geometries.values()) geometry.dispose();
    this.geometries.clear();
  }
}

function disposeSet(set: MaterialSet): void {
  set.disposed = true;
  for (const material of set.materials) material.dispose();
  for (const texture of set.textures) texture.dispose();
}
