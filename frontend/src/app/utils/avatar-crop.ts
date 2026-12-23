/**
 * Géométrie du recadrage de l'image du compte (`components/avatar-cropper.component.ts`), sans Angular : place de la
 * photo dans le cadre carré, limites du zoom et du déplacement, dessin du résultat.
 *
 * N'importe quel point de la photo peut venir au centre du cercle : la photo n'est pas tenue de couvrir le cadre, seul
 * le centre du cadre reste toujours sur elle — elle ne peut donc pas se perdre hors de vue. Ce qui dépasse de la photo
 * est blanc, à l'écran comme dans l'image enregistrée (JPEG, sans transparence).
 */

/** Côté du cadre à l'écran, en pixels CSS (`.ac-frame`) */
export const FRAME = 240;
/** Côté de l'image enregistrée, en pixels */
export const OUTPUT = 256;

/** Dimensions de la photo, en pixels */
export interface CropImage {
  width: number;
  height: number;
}

export interface CropPoint {
  x: number;
  y: number;
}

/** Place de la photo dans le cadre : son coin haut gauche (pixels du cadre) et son échelle */
export interface CropView extends CropPoint {
  scale: number;
}

/** Centre du cadre, donc du cercle */
export const CENTER: CropPoint = { x: FRAME / 2, y: FRAME / 2 };

const between = (value: number, min: number, max: number): number => Math.min(Math.max(value, min), max);

/**
 * Échelles permises : de la photo entière dans le cercle (`min`) à un pixel de la photo par pixel du cadre, ou quatre
 * fois `cover` pour une petite photo (`max`). `cover` : la photo couvre juste le cadre.
 */
export function scaleRange(image: CropImage): { min: number; cover: number; max: number } {
  const cover = FRAME / Math.min(image.width, image.height);
  return { min: FRAME / Math.hypot(image.width, image.height), cover, max: Math.max(4 * cover, 1) };
}

/** Photo centrée dans le cadre, à l'échelle donnée */
export function centered(image: CropImage, scale: number): CropView {
  return { scale, x: CENTER.x - (image.width * scale) / 2, y: CENTER.y - (image.height * scale) / 2 };
}

/** Départ : la photo couvre le cadre, centrée */
export function startView(image: CropImage): CropView {
  return centered(image, scaleRange(image).cover);
}

/**
 * Photo mise à l'échelle `scale` et déplacée : le point de la photo qui était sous `from` se retrouve sous `to`, dans
 * les limites permises. Sert à tout : glisser (`scale` inchangé), pincer, zoomer autour d'un point (`to` absent).
 */
export function carry(image: CropImage, view: CropView, scale: number, from: CropPoint, to: CropPoint = from): CropView {
  const { min, max } = scaleRange(image);
  const next = between(scale, min, max);
  const ratio = next / view.scale;
  return {
    scale: next,
    x: between(to.x - (from.x - view.x) * ratio, CENTER.x - image.width * next, CENTER.x),
    y: between(to.y - (from.y - view.y) * ratio, CENTER.y - image.height * next, CENTER.y)
  };
}

/** Position du curseur de zoom (0 à 100) : chaque cran agrandit dans la même proportion */
export function sliderOf(image: CropImage, scale: number): number {
  const { min, max } = scaleRange(image);
  return (100 * Math.log(scale / min)) / Math.log(max / min);
}

/** Échelle correspondant à une position du curseur de zoom */
export function scaleOf(image: CropImage, slider: number): number {
  const { min, max } = scaleRange(image);
  return min * Math.pow(max / min, slider / 100);
}

/** Dessine la partie choisie dans un canvas de `OUTPUT` × `OUTPUT` pixels. */
export function drawCrop(context: CanvasRenderingContext2D, source: CanvasImageSource, image: CropImage, view: CropView): void {
  const k = OUTPUT / FRAME;
  context.fillStyle = '#ffffff';
  context.fillRect(0, 0, OUTPUT, OUTPUT);
  context.imageSmoothingQuality = 'high';
  context.drawImage(source, view.x * k, view.y * k, image.width * view.scale * k, image.height * view.scale * k);
}
