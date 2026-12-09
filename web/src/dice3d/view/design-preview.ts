/**
 * The live preview of the design editor: the Hope d12, the Fear d12 and an other-dice d20 turning slowly, each in the
 * middle of its third of the canvas (where the editor puts its button), side by side on a wide canvas and stacked (Hope
 * at the top) on a tall one, the slot being edited a little larger. It draws only while its canvas is in the page and on screen (a closed settings group
 * stops it), creates its WebGL context the first time it is shown, and frees it on `dispose`. With reduced motion the
 * dice stand still and it draws only after a change.
 */
import { ACESFilmicToneMapping, DirectionalLight, Mesh, PerspectiveCamera, SRGBColorSpace, Scene, Vector3, WebGLRenderer } from 'three';
import { UI_SCALE_EVENT, uiScale } from '../../ui-scale';
import type { TraySides } from '../constants';
import type { DiceDesigns, DieRole } from '../types';
import { DiceKit } from './dice-kit';
import { viewPixelRatio } from './look';
import { fillLight, studioEnvironment } from './studio';

const LINEUP: ReadonlyArray<{ slot: DieRole; sides: TraySides; third: number }> = [
  { slot: 'hope', sides: 12, third: -1 }, { slot: 'fear', sides: 12, third: 0 }, { slot: 'other', sides: 20, third: 1 }];
/** The closest the dice stand to each other (centre to centre), so they never overlap on a narrow canvas. */
const MIN_SPACING = 2.7;
/** The camera's direction from the dice (a little from above) and its nearest distance. */
const CAMERA_DIRECTION = new Vector3(0, 1, 7.6).normalize();
const MIN_DISTANCE = 7.6;

export class DesignPreview {
  private readonly scene = new Scene();
  private readonly camera = new PerspectiveCamera(30, 1, 0.1, 50);
  private readonly light = new DirectionalLight(0xffffff, 1.4);
  private readonly kit = new DiceKit('high');
  /** Small textures for the die being edited while a control is dragged (64 px faces build many times faster). */
  private readonly draftKit = new DiceKit('draft');
  private readonly meshes: Array<{ mesh: Mesh; key: string; third: number; kit: DiceKit }> = [];
  private spacing = MIN_SPACING;
  private vertical = false;
  private readonly observer: IntersectionObserver | null;
  private readonly still = typeof matchMedia === 'function' && matchMedia('(prefers-reduced-motion: reduce)').matches;
  private renderer: WebGLRenderer | null = null;
  private visible = false;
  private raf = 0;
  private disposed = false;
  private readonly uiScaleChanged = (): void => this.wake();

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
    // A new UI zoom changes the pixel ratio; with reduced motion nothing else would draw again.
    window.addEventListener(UI_SCALE_EVENT, this.uiScaleChanged);
  }

  /**
   * Shows the designs, the slot being edited a little larger. `draft`: a control is being dragged, so the edited die is
   * drawn with small textures (call again without it when the change is committed).
   */
  show(designs: DiceDesigns, slot: DieRole, draft = false): void {
    if (this.disposed) return;
    const rotations = new Map(this.meshes.map(({ mesh, third }) => [third, mesh.rotation.clone()]));
    for (const { mesh, key, kit } of this.meshes.splice(0)) { this.scene.remove(mesh); kit.release(key); }
    LINEUP.forEach((d, i) => {
      const design = designs[d.slot];
      const kit = draft && d.slot === slot ? this.draftKit : this.kit;
      const mesh = new Mesh(kit.geometry(d.sides), kit.acquire(design, d.sides, false));
      this.place(mesh, d.third);
      const rotation = rotations.get(d.third);
      if (rotation) mesh.rotation.copy(rotation); else mesh.rotation.set(Math.sin(i) * 0.5, i, 0);
      if (d.slot === slot) mesh.scale.setScalar(1.15);
      this.scene.add(mesh);
      this.meshes.push({ mesh, key: kit.key(design, d.sides, false), third: d.third, kit });
    });
    this.kit.prune(4);
    this.draftKit.prune(2);
    this.wake();
  }

  dispose(): void {
    this.disposed = true;
    this.observer?.disconnect();
    window.removeEventListener(UI_SCALE_EVENT, this.uiScaleChanged);
    cancelAnimationFrame(this.raf);
    this.raf = 0;
    this.meshes.length = 0;
    this.kit.dispose();
    this.draftKit.dispose();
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

  /**
   * Lines the dice up along the canvas's long side and moves the camera back until each die fits its third (with room for
   * its name) and the canvas's short side.
   */
  private fit(width: number, height: number): void {
    this.vertical = height > width;
    const t = Math.tan((this.camera.fov * Math.PI) / 360);
    const along = this.vertical ? 1 : this.camera.aspect, across = this.vertical ? this.camera.aspect : 1;
    const distance = Math.max(MIN_DISTANCE, 5 / (t * along), 1.7 / (t * across));
    this.camera.position.copy(CAMERA_DIRECTION).multiplyScalar(distance);
    this.camera.lookAt(0, 0, 0);
    this.spacing = Math.max(MIN_SPACING, (2 * t * distance * along) / 3);
    for (const { mesh, third } of this.meshes) this.place(mesh, third);
  }

  private place(mesh: Mesh, third: number): void {
    // Stacked, each die stands a little above the middle of its third, clear of its name.
    if (this.vertical) mesh.position.set(0, -third * this.spacing + this.spacing * 0.04, 0);
    else mesh.position.set(third * this.spacing, 0, 0);
  }

  private frame(time: number): void {
    this.raf = 0;
    if (this.disposed || !this.visible || !this.canvas.isConnected) return;
    const renderer = this.renderer ?? this.createRenderer();
    const width = this.canvas.clientWidth, height = this.canvas.clientHeight;
    if (!width || !height) { this.wake(); return; } // not laid out yet
    // The canvas sits in the zoomed UI, so each of its CSS pixels covers `uiScale` viewport pixels.
    const ratio = viewPixelRatio(window.devicePixelRatio || 1, uiScale());
    if (renderer.getPixelRatio() !== ratio) renderer.setPixelRatio(ratio);
    if (this.canvas.width !== Math.round(width * renderer.getPixelRatio()) || this.canvas.height !== Math.round(height * renderer.getPixelRatio())) {
      renderer.setSize(width, height, false);
      this.camera.aspect = width / height;
      this.camera.updateProjectionMatrix();
      this.fit(width, height);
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
    renderer.outputColorSpace = SRGBColorSpace;
    renderer.toneMapping = ACESFilmicToneMapping;
    this.scene.environment = studioEnvironment(renderer);
    this.renderer = renderer;
    return renderer;
  }
}
