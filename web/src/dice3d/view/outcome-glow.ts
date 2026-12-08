/**
 * The light under duality dice once they stopped (`FrameDie.glow`, looks in `glowLook`): a flat halo on the table under the
 * die, and on a critical a short burst of rays. Both are flat meshes just above the table, drawn with plain colour (no
 * lighting, no tone mapping), so they look the same on every finish.
 */
import { CanvasTexture, Color, DoubleSide, Mesh, MeshBasicMaterial, PlaneGeometry, type Scene, SRGBColorSpace } from 'three';
import type { FrameDie } from '../types';
import { GLOW_COLOR, glowLook } from './look';

const HALO_Y = 0.015;
const RAYS = 10;

interface Glow { halo: Mesh<PlaneGeometry, MeshBasicMaterial>; burst: Mesh<PlaneGeometry, MeshBasicMaterial> }

/** A white texture painted by `paint` on a square canvas (the glow colour comes from the material). */
function texture(paint: (ctx: CanvasRenderingContext2D, n: number) => void): CanvasTexture {
  const n = 128;
  const canvas = document.createElement('canvas');
  canvas.width = canvas.height = n;
  paint(canvas.getContext('2d')!, n);
  const tex = new CanvasTexture(canvas);
  tex.colorSpace = SRGBColorSpace;
  return tex;
}

export class OutcomeGlow {
  private readonly glows = new Map<string, Glow>();
  private readonly geometry = new PlaneGeometry(2, 2);
  private haloTexture: CanvasTexture | null = null;
  private burstTexture: CanvasTexture | null = null;

  constructor(private readonly scene: Scene) {}

  /** Places the glow of every glowing die of this frame and removes the glow of the others. */
  update(dice: readonly FrameDie[]): void {
    const seen = new Set<string>();
    for (const die of dice) {
      if (!die.glow) continue;
      seen.add(die.key);
      const glow = this.glows.get(die.key) ?? this.create(die.key);
      const look = glowLook(die.glow.age, die.glow.crit, die.opacity);
      const color = new Color(GLOW_COLOR[die.glow.color]);
      glow.halo.material.color.copy(color);
      glow.halo.material.opacity = Math.min(1, look.alpha);
      glow.halo.scale.setScalar(look.radius);
      glow.halo.position.set(die.position[0], HALO_Y, die.position[2]);
      glow.burst.visible = !!look.burst;
      if (look.burst) {
        glow.burst.material.color.copy(color).lerp(new Color('#ffffff'), 0.6);
        glow.burst.material.opacity = Math.min(1, look.burst.alpha);
        glow.burst.scale.setScalar(look.burst.outer);
        glow.burst.position.set(die.position[0], HALO_Y * 2, die.position[2]);
      }
    }
    for (const key of [...this.glows.keys()]) if (!seen.has(key)) this.remove(key);
  }

  dispose(): void {
    for (const key of [...this.glows.keys()]) this.remove(key);
    this.geometry.dispose();
    this.haloTexture?.dispose();
    this.burstTexture?.dispose();
  }

  private create(key: string): Glow {
    this.haloTexture ??= texture((ctx, n) => {
      const g = ctx.createRadialGradient(n / 2, n / 2, n * 0.09, n / 2, n / 2, n / 2);
      g.addColorStop(0, 'rgba(255,255,255,1)');
      g.addColorStop(0.55, 'rgba(255,255,255,0.4)');
      g.addColorStop(1, 'rgba(255,255,255,0)');
      ctx.fillStyle = g;
      ctx.fillRect(0, 0, n, n);
    });
    this.burstTexture ??= texture((ctx, n) => {
      // Rays from 60 % of the radius to the edge; the burst's growth moves them outwards.
      ctx.strokeStyle = 'white';
      ctx.lineWidth = n * 0.03;
      ctx.lineCap = 'round';
      for (let r = 0; r < RAYS; r++) {
        const angle = r / RAYS * Math.PI * 2;
        ctx.beginPath();
        ctx.moveTo(n / 2 + Math.cos(angle) * n * 0.3, n / 2 + Math.sin(angle) * n * 0.3);
        ctx.lineTo(n / 2 + Math.cos(angle) * n * 0.48, n / 2 + Math.sin(angle) * n * 0.48);
        ctx.stroke();
      }
    });
    const material = (map: CanvasTexture) => new MeshBasicMaterial({ map, transparent: true, depthWrite: false, toneMapped: false, side: DoubleSide });
    const halo = new Mesh(this.geometry, material(this.haloTexture));
    const burst = new Mesh(this.geometry, material(this.burstTexture));
    for (const mesh of [halo, burst]) {
      mesh.rotation.x = -Math.PI / 2;
      mesh.renderOrder = -1;
      this.scene.add(mesh);
    }
    const glow = { halo, burst };
    this.glows.set(key, glow);
    return glow;
  }

  private remove(key: string): void {
    const glow = this.glows.get(key);
    if (!glow) return;
    for (const mesh of [glow.halo, glow.burst]) {
      this.scene.remove(mesh);
      mesh.material.dispose();
    }
    this.glows.delete(key);
  }
}
