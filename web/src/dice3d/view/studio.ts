/**
 * Lighting shared by the tray and the design preview. Reflections come from a studio with soft lights low on the walls
 * and a dim ceiling: the camera looks straight down, so a flat top face mirrors the ceiling (dim, numbers stay readable)
 * while tumbling dice still catch the side lights.
 */
import {
  BackSide, BoxGeometry, Color, DirectionalLight, DoubleSide, HemisphereLight, Mesh, MeshBasicMaterial, PMREMGenerator,
  PlaneGeometry, Scene, type Texture, type WebGLRenderer,
} from 'three';

/** The studio as a prefiltered environment map for `renderer` (dispose it with the renderer). */
export function studioEnvironment(renderer: WebGLRenderer): Texture {
  const studio = new Scene();
  const disposables: Array<{ dispose(): void }> = [];
  const add = (mesh: Mesh<BoxGeometry | PlaneGeometry, MeshBasicMaterial>) => {
    disposables.push(mesh.geometry, mesh.material);
    studio.add(mesh);
    return mesh;
  };
  add(new Mesh(new BoxGeometry(20, 20, 20), new MeshBasicMaterial({ color: 0x2c2f36, side: BackSide })));
  const softbox = (x: number, y: number, z: number, w: number, h: number, k: number) => {
    const mesh = add(new Mesh(new PlaneGeometry(w, h), new MeshBasicMaterial({ color: new Color(k, k, k), side: DoubleSide })));
    mesh.position.set(x, y, z);
    mesh.lookAt(0, 0, 0);
  };
  softbox(9.5, 1, 0, 7, 3, 5);
  softbox(-9.5, 1.5, 2, 6, 3, 3.5);
  softbox(0, 1.5, 9.5, 8, 3, 4);
  softbox(1, 1, -9.5, 6, 2.5, 2.5);
  const pmrem = new PMREMGenerator(renderer);
  const texture = pmrem.fromScene(studio, 0.04).texture;
  pmrem.dispose();
  for (const d of disposables) d.dispose();
  return texture;
}

/** The sky/ground fill light of both scenes. */
export function fillLight(intensity: number): HemisphereLight {
  return new HemisphereLight(0xdfe8ff, 0x2a2418, intensity);
}

/**
 * The tray's sun, about 45° up: its highlight lands on tilted faces, not on the flat top face the camera reads. Its
 * shadow covers the whole table.
 */
export function traySun(): DirectionalLight {
  const sun = new DirectionalLight(0xffffff, 1.6);
  sun.position.set(20, 21, 9);
  const cam = sun.shadow.camera;
  cam.left = cam.bottom = -30;
  cam.right = cam.top = 30;
  sun.shadow.mapSize.set(1024, 1024);
  sun.shadow.radius = 4;
  return sun;
}
