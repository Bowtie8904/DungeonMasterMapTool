/**
 * The live preview of the design editor: the Hope d12, the Fear d12 and an other-dice d20 turning slowly, the slot
 * being edited a little larger. It draws only while its canvas is in the page and on screen (a closed settings group
 * stops it), creates its WebGL context the first time it is shown, and frees it on `dispose`. With reduced motion the
 * dice stand still and it draws only after a change.
 */
import { ACESFilmicToneMapping, DirectionalLight, Mesh, PerspectiveCamera, SRGBColorSpace, Scene, WebGLRenderer } from 'three';
import type { TraySides } from '../constants';
import type { DiceDesigns, DieRole } from '../types';
import { DiceKit } from './dice-kit';
import { fillLight, studioEnvironment } from './studio';

const LINEUP: ReadonlyArray<{ slot: DieRole; sides: TraySides; x: number }> = [
  { slot: 'hope', sides: 12, x: -2.7 }, { slot: 'fear', sides: 12, x: 0 }, { slot: 'other', sides: 20, x: 2.7 }];

export class DesignPreview {
  private readonly scene = new Scene();
  private readonly camera = new PerspectiveCamera(30, 1, 0.1, 50);
  private readonly light = new DirectionalLight(0xffffff, 1.4);
  private readonly kit = new DiceKit('high');
  private readonly meshes: Array<{ mesh: Mesh; key: string }> = [];
  private readonly observer: IntersectionObserver | null;
  private readonly still = typeof matchMedia === 'function' && matchMedia('(prefers-reduced-motion: reduce)').matches;
  private renderer: WebGLRenderer | null = null;
  private visible = false;
  private raf = 0;
  private disposed = false;

  constructor(private readonly canvas: HTMLCanvasElement) {
    this.camera.position.set(0, 1, 7.6);
    this.camera.lookAt(0, 0, 0);
    this.light.position.set(3, 6, 5);
    this.scene.add(fillLight(0.6), this.light);
    this.observer = typeof IntersectionObserver === 'undefined' ? null : new IntersectionObserver(entries => {
      this.visible = entries.some(e => e.isIntersecting);
      this.wake();
    });
    this.observer?.observe(canvas);
    if (!this.observer) this.visible = true;
  }

  show(designs: DiceDesigns, slot: DieRole): void {
    if (this.disposed) return;
    for (const { mesh, key } of this.meshes.splice(0)) { this.scene.remove(mesh); this.kit.release(key); }
    LINEUP.forEach((d, i) => {
      const design = designs[d.slot];
      const mesh = new Mesh(this.kit.geometry(d.sides), this.kit.acquire(design, d.sides, false));
      mesh.position.x = d.x;
      mesh.rotation.set(Math.sin(i) * 0.5, i, 0);
      if (d.slot === slot) mesh.scale.setScalar(1.12);
      this.scene.add(mesh);
      this.meshes.push({ mesh, key: this.kit.key(design, d.sides, false) });
    });
    this.kit.prune(4);
    this.wake();
  }

  dispose(): void {
    this.disposed = true;
    this.observer?.disconnect();
    cancelAnimationFrame(this.raf);
    this.raf = 0;
    this.meshes.length = 0;
    this.kit.dispose();
    if (this.renderer) {
      this.scene.environment?.dispose();
      this.renderer.dispose();
      this.renderer.forceContextLoss();
      this.renderer = null;
    }
  }

  /** Draws (once with reduced motion, else every frame) while the canvas is shown. */
  private wake(): void {
    if (this.disposed || this.raf || !this.visible || !this.canvas.isConnected) return;
    this.raf = requestAnimationFrame(t => this.frame(t));
  }

  private frame(time: number): void {
    this.raf = 0;
    if (this.disposed || !this.visible || !this.canvas.isConnected) return;
    const renderer = this.renderer ?? this.createRenderer();
    const width = this.canvas.clientWidth, height = this.canvas.clientHeight;
    if (!width || !height) { this.wake(); return; } // not laid out yet
    if (this.canvas.width !== Math.round(width * renderer.getPixelRatio()) || this.canvas.height !== Math.round(height * renderer.getPixelRatio())) {
      renderer.setSize(width, height, false);
      this.camera.aspect = width / height;
      this.camera.updateProjectionMatrix();
    }
    if (!this.still) {
      this.meshes.forEach(({ mesh }, i) => {
        mesh.rotation.y = time / 1800 + i;
        mesh.rotation.x = Math.sin(time / 2400 + i) * 0.5;
      });
    }
    renderer.render(this.scene, this.camera);
    if (!this.still) this.wake();
  }

  private createRenderer(): WebGLRenderer {
    const renderer = new WebGLRenderer({ canvas: this.canvas, antialias: true, alpha: true });
    renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 2));
    renderer.outputColorSpace = SRGBColorSpace;
    renderer.toneMapping = ACESFilmicToneMapping;
    this.scene.environment = studioEnvironment(renderer);
    this.renderer = renderer;
    return renderer;
  }
}
