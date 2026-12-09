/**
 * The tray's drawing: a transparent canvas over the map with the whole table fitted in, seen straight down without
 * perspective, so a settled die shows only its top face, the same everywhere on the table. It draws only when the tray
 * controller calls `render`.
 */
import {
  ACESFilmicToneMapping, Mesh, type MeshStandardMaterial, OrthographicCamera, PCFShadowMap, PlaneGeometry, SRGBColorSpace, Scene,
  ShadowMaterial, WebGLRenderer,
} from 'three';
import { UI_SCALE_EVENT, uiScale } from '../../ui-scale';
import type { DiceView, FrameDie, TrayFrame } from '../types';
import { DiceKit } from './dice-kit';
import { OutcomeGlow } from './outcome-glow';
import { FINISH, fitTable, type Quality, viewPixelRatio } from './look';
import { fillLight, studioEnvironment, traySun } from './studio';

interface DieMesh { mesh: Mesh; materialKey: string; faded: boolean }

const CAMERA_HEIGHT = 60;

export class TrayView implements DiceView {
  private readonly scene = new Scene();
  private readonly camera = new OrthographicCamera(-13, 13, 7.5, -7.5, 1, 200);
  private readonly sun = traySun();
  private readonly ground = new Mesh(new PlaneGeometry(300, 300), new ShadowMaterial({ opacity: 0.4 }));
  private readonly dice = new Map<string, DieMesh>();
  private readonly glow = new OutcomeGlow(this.scene);
  private kit: DiceKit;
  private renderer: WebGLRenderer | null = null;
  private host: HTMLElement | null = null;
  private observer: ResizeObserver | null = null;
  private last: { frame: TrayFrame; showHidden: boolean } | null = null;
  private drewDice = false;
  private readonly uiScaleChanged = (): void => this.layout();

  constructor(private quality: Quality) {
    this.kit = new DiceKit(quality);
    this.camera.up.set(0, 0, -1);
    this.camera.position.set(0, CAMERA_HEIGHT, 0);
    this.camera.lookAt(0, 0, 0);
    this.scene.add(fillLight(0.7), this.sun);
    this.ground.rotation.x = -Math.PI / 2;
    this.ground.receiveShadow = true;
    this.scene.add(this.ground);
  }

  attach(host: HTMLElement): void {
    this.observer?.disconnect();
    this.host = host;
    if (!this.renderer) this.createRenderer();
    host.append(this.renderer!.domElement);
    this.observer = typeof ResizeObserver === 'undefined' ? null : new ResizeObserver(() => this.layout());
    this.observer?.observe(host);
    window.removeEventListener(UI_SCALE_EVENT, this.uiScaleChanged);
    window.addEventListener(UI_SCALE_EVENT, this.uiScaleChanged);
    this.layout();
  }

  setQuality(quality: Quality): void {
    if (quality === this.quality) return;
    this.quality = quality;
    this.clearDice();
    this.kit.dispose();
    this.kit = new DiceKit(quality);
    if (this.renderer) {
      this.destroyRenderer();
      this.createRenderer();
      this.host?.append(this.renderer!.domElement);
      this.layout();
    }
  }

  render(frame: TrayFrame, showHidden: boolean): void {
    this.last = { frame, showHidden };
    const seen = new Set<string>();
    for (const die of frame.dice) {
      seen.add(die.key);
      this.place(die, die.hidden && !showHidden);
    }
    for (const key of [...this.dice.keys()]) if (!seen.has(key)) this.remove(key);
    this.glow.update(frame.dice);
    this.kit.prune();
    // An empty tray needs one draw to clear the dice away, then none until dice come back.
    if (!this.renderer || (!frame.dice.length && !this.drewDice)) return;
    this.renderer.render(this.scene, this.camera);
    this.drewDice = frame.dice.length > 0;
  }

  dispose(): void {
    this.observer?.disconnect();
    this.observer = null;
    window.removeEventListener(UI_SCALE_EVENT, this.uiScaleChanged);
    this.clearDice();
    this.glow.dispose();
    this.kit.dispose();
    this.ground.geometry.dispose();
    this.ground.material.dispose();
    this.sun.dispose();
    this.destroyRenderer();
    this.host = null;
    this.last = null;
  }

  private place(die: FrameDie, hidden: boolean): void {
    const materialKey = this.kit.key(die.design, die.sides, hidden, die.faces);
    let entry = this.dice.get(die.key);
    if (entry && entry.materialKey !== materialKey) { this.remove(die.key); entry = undefined; }
    if (!entry) {
      const mesh = new Mesh(this.kit.geometry(die.sides), this.kit.acquire(die.design, die.sides, hidden, die.faces));
      mesh.castShadow = true;
      this.scene.add(mesh);
      entry = { mesh, materialKey, faded: false };
      this.dice.set(die.key, entry);
    }
    const { mesh } = entry;
    mesh.position.set(...die.position);
    mesh.quaternion.set(...die.rotation);
    if (die.opacity < 1) {
      if (!entry.faded) {
        // Fading changes the opacity of this die only: it gets its own copies of the shared materials.
        mesh.material = (mesh.material as MeshStandardMaterial[]).map(m => { const c = m.clone(); c.transparent = true; return c; });
        entry.faded = true;
      }
      const opacity = FINISH[die.design.finish].opacity * die.opacity;
      for (const m of mesh.material as MeshStandardMaterial[]) m.opacity = opacity;
      mesh.castShadow = die.opacity > 0.5;
      mesh.visible = die.opacity > 0;
    }
  }

  private remove(key: string): void {
    const entry = this.dice.get(key);
    if (!entry) return;
    this.scene.remove(entry.mesh);
    if (entry.faded) for (const m of entry.mesh.material as MeshStandardMaterial[]) m.dispose();
    this.kit.release(entry.materialKey);
    this.dice.delete(key);
  }

  private clearDice(): void {
    for (const key of [...this.dice.keys()]) this.remove(key);
    this.drewDice = false;
  }

  private createRenderer(): void {
    const high = this.quality === 'high';
    const renderer = new WebGLRenderer({ antialias: high, alpha: true });
    renderer.setClearColor(0x000000, 0);
    renderer.shadowMap.enabled = high;
    renderer.shadowMap.type = PCFShadowMap;
    renderer.outputColorSpace = SRGBColorSpace;
    renderer.toneMapping = ACESFilmicToneMapping;
    this.sun.castShadow = high;
    const canvas = renderer.domElement;
    canvas.className = 'dice-tray-canvas';
    Object.assign(canvas.style, { position: 'absolute', inset: '0', width: '100%', height: '100%', pointerEvents: 'none' });
    canvas.setAttribute('aria-hidden', 'true');
    this.scene.environment = studioEnvironment(renderer);
    this.renderer = renderer;
  }

  private destroyRenderer(): void {
    if (!this.renderer) return;
    this.scene.environment?.dispose();
    this.scene.environment = null;
    this.renderer.dispose();
    this.renderer.forceContextLoss();
    this.renderer.domElement.remove();
    this.renderer = null;
    this.drewDice = false;
  }

  /**
   * Fits the table into the host and redraws what was drawn last (a resize clears the canvas). The host is measured in
   * the zoomed UI's CSS pixels while the canvas cancels the zoom and fills the same area, so the pixel ratio carries the UI
   * zoom for the drawing buffer to cover the viewport pixels; the table's fit depends only on the area's shape.
   */
  private layout(): void {
    if (!this.host || !this.renderer) return;
    const width = this.host.clientWidth, height = this.host.clientHeight;
    Object.assign(this.camera, fitTable(width, height));
    this.camera.updateProjectionMatrix();
    this.renderer.setPixelRatio(viewPixelRatio(window.devicePixelRatio || 1, uiScale(), this.quality === 'high'));
    this.renderer.setSize(Math.max(width, 1), Math.max(height, 1), false);
    if (this.last) {
      this.drewDice = true; // force one draw even when the last frame was empty
      this.render(this.last.frame, this.last.showHidden);
    }
  }
}
