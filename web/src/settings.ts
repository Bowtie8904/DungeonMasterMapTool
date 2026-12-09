import { rememberSetting } from './account-settings';
import { DEFAULT_MAX_PARTICLES } from './weather';

export const REDUCED_MAX_PARTICLES = 300;

function flag(key: string, fallback: boolean): boolean {
  const v = localStorage.getItem(key);
  return v === null ? fallback : v === '1';
}

function setFlag(key: string, on: boolean): void {
  rememberSetting(key, on ? '1' : '0');
}

function num(key: string, fallback: number): number {
  const v = Number(localStorage.getItem(key));
  return localStorage.getItem(key) !== null && Number.isFinite(v) ? v : fallback;
}

export const settings = {
  get volume(): number {
    return Math.max(0, Math.min(1, num('dmmt.volume', 0.5)));
  },
  set volume(v: number) {
    rememberSetting('dmmt.volume', String(v));
  },
  get musicVolume(): number {
    return Math.max(0, Math.min(1, num('dmmt.musicVolume', 0.5)));
  },
  set musicVolume(v: number) {
    rememberSetting('dmmt.musicVolume', String(v));
  },
  get effectsVolume(): number {
    return Math.max(0, Math.min(1, num('dmmt.effectsVolume', 0.5)));
  },
  set effectsVolume(v: number) {
    rememberSetting('dmmt.effectsVolume', String(v));
  },
  get muted(): boolean {
    return localStorage.getItem('dmmt.muted') === '1';
  },
  set muted(m: boolean) {
    rememberSetting('dmmt.muted', m ? '1' : '0');
  },
  get maxParticles(): number {
    return Math.max(0, num('dmmt.maxParticles', DEFAULT_MAX_PARTICLES));
  },
  get smoothTokens(): boolean {
    return localStorage.getItem('dmmt.smoothTokens') !== '0';
  },
  set smoothTokens(on: boolean) {
    rememberSetting('dmmt.smoothTokens', on ? '1' : '0');
  },
  get moveLine(): boolean {
    return localStorage.getItem('dmmt.moveLine') !== '0';
  },
  set moveLine(on: boolean) {
    rememberSetting('dmmt.moveLine', on ? '1' : '0');
  },
  get tokenResources(): boolean {
    return localStorage.getItem('dmmt.tokenResources') === '1';
  },
  set tokenResources(on: boolean) {
    rememberSetting('dmmt.tokenResources', on ? '1' : '0');
  },
  /** Map buttons this player shows; hidden ones cannot be clicked. L toggles the light buttons. */
  get showDoors(): boolean {
    return flag('dmmt.showDoors', true);
  },
  set showDoors(on: boolean) {
    setFlag('dmmt.showDoors', on);
  },
  get showWindows(): boolean {
    return flag('dmmt.showWindows', true);
  },
  set showWindows(on: boolean) {
    setFlag('dmmt.showWindows', on);
  },
  get showLights(): boolean {
    return flag('dmmt.showLights', true);
  },
  set showLights(on: boolean) {
    setFlag('dmmt.showLights', on);
  },
  /** Performance toggles, each independent; they only change this browser's drawing. */
  get showWeather(): boolean {
    return flag('dmmt.showWeather', true);
  },
  set showWeather(on: boolean) {
    setFlag('dmmt.showWeather', on);
  },
  get reduceParticles(): boolean {
    return flag('dmmt.reduceParticles', false);
  },
  set reduceParticles(on: boolean) {
    setFlag('dmmt.reduceParticles', on);
  },
  get lightningFlashes(): boolean {
    return flag('dmmt.lightningFlashes', true);
  },
  set lightningFlashes(on: boolean) {
    setFlag('dmmt.lightningFlashes', on);
  },
  get lightFlicker(): boolean {
    return flag('dmmt.lightFlicker', true);
  },
  set lightFlicker(on: boolean) {
    setFlag('dmmt.lightFlicker', on);
  },
  get simpleLighting(): boolean {
    return flag('dmmt.simpleLighting', false);
  },
  set simpleLighting(on: boolean) {
    setFlag('dmmt.simpleLighting', on);
  },
  get animatedTextures(): boolean {
    return flag('dmmt.animatedTextures', true);
  },
  set animatedTextures(on: boolean) {
    setFlag('dmmt.animatedTextures', on);
  },
  get lowResource(): boolean {
    return flag('dmmt.lowResource', false);
  },
  set lowResource(on: boolean) {
    setFlag('dmmt.lowResource', on);
  },
  /** Draws the physical dice tray in 3D; off, the dice still roll headless and three.js is never loaded. */
  get show3dDice(): boolean {
    return flag('dmmt.show3dDice', true);
  },
  set show3dDice(on: boolean) {
    setFlag('dmmt.show3dDice', on);
  },
  /** Draws the dice tray over the floating windows (character sheets, notes, handouts) instead of below them. */
  get diceAboveWindows(): boolean {
    return flag('dmmt.diceAboveWindows', false);
  },
  set diceAboveWindows(on: boolean) {
    setFlag('dmmt.diceAboveWindows', on);
  },
  /** The dice sounds' own volume (0..1), independent of the DM's music and ambience. */
  get diceVolume(): number {
    return Math.max(0, Math.min(1, num('dmmt.diceVolume', 0.6)));
  },
  set diceVolume(v: number) {
    rememberSetting('dmmt.diceVolume', String(v));
  },
  get diceQuality(): 'low' | 'high' {
    return localStorage.getItem('dmmt.diceQuality') === 'low' ? 'low' : 'high';
  },
  set diceQuality(quality: 'low' | 'high') {
    rememberSetting('dmmt.diceQuality', quality);
  },
  /** Particle cap after "Reduce weather particles". */
  get effectiveMaxParticles(): number {
    const capped = this.reduceParticles ? Math.min(this.maxParticles, REDUCED_MAX_PARTICLES) : this.maxParticles;
    return this.lowResource ? Math.floor(capped / 2) : capped;
  },
};

/** Records that the user clicked "Join" (a user gesture), so audio may start later. */
export function markAudioGesture(): void {
  sessionStorage.setItem('dmmt.audioGesture', '1');
}

export function hasAudioGesture(): boolean {
  return sessionStorage.getItem('dmmt.audioGesture') === '1';
}
