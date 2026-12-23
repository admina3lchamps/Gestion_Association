import { ChangeDetectionStrategy, Component, ElementRef, EventEmitter, Input, NgZone, OnDestroy, Output, ViewChild, inject } from '@angular/core';
import { CommonModule } from '@angular/common';
import { CENTER, CropImage, CropPoint, CropView, OUTPUT, carry, centered, drawCrop, scaleOf, sliderOf, startView } from '../utils/avatar-crop';

/**
 * Image du compte : choix d'une photo, puis de la partie à garder — n'importe laquelle, coins compris, jusqu'à la photo
 * entière —, enregistrée en carré 256 × 256 (JPEG). Déplacer à la souris, au doigt ou aux flèches ; zoomer à la molette,
 * à deux doigts, au curseur ou par + et −. Pendant le recadrage, la pastille montre le résultat, dessiné par la même
 * fonction que l'image enregistrée (`utils/avatar-crop.ts`, qui porte la géométrie). « Retirer » remet les initiales.
 */
@Component({
  selector: 'app-avatar-cropper',
  standalone: true,
  imports: [CommonModule],
  template: `
    <div class="ac-current">
      <span class="ac-preview">
        <canvas *ngIf="photo; else currentTpl" #preview [attr.width]="output" [attr.height]="output" role="img" aria-label="Aperçu de l'image"></canvas>
        <ng-template #currentTpl><img *ngIf="current; else initialsTpl" [src]="current" alt="Image actuelle" /></ng-template>
        <ng-template #initialsTpl><span>{{ initials }}</span></ng-template>
      </span>
      <span class="ac-buttons">
        <button type="button" class="btn" #choose (click)="file.click()">{{ photo ? 'Choisir une autre image…' : 'Choisir une image…' }}</button>
        <input #file type="file" accept="image/*" hidden (change)="load(file)" />
        <button type="button" class="btn" *ngIf="current && !photo" (click)="remove()">Retirer l'image</button>
      </span>
    </div>
    <p class="ac-error" role="alert" *ngIf="error">{{ error }}</p>
    <div class="ac-editor" *ngIf="photo as p">
      <p class="ac-hint" id="ac-hint">Placez dans le cercle la partie de la photo à garder : faites-la glisser, et zoomez avec
        <span class="ac-by-touch">deux doigts</span><span class="ac-by-mouse">la molette</span> ou le curseur.
        <span class="ac-by-mouse">Au clavier : flèches, + et −.</span></p>
      <div class="ac-frame" tabindex="0" role="application" aria-label="Partie de la photo à garder" aria-describedby="ac-hint"
           (pointerdown)="press($event)" (pointermove)="drag($event)" (pointerup)="release($event)" (pointercancel)="release($event)"
           (lostpointercapture)="release($event)" (wheel)="wheel($event)" (keydown)="key($event)">
        <img [src]="p.src" alt="" draggable="false"
             [style.width.px]="size.width * view.scale" [style.height.px]="size.height * view.scale"
             [style.left.px]="view.x" [style.top.px]="view.y" />
        <span class="ac-mask"></span>
      </div>
      <div class="ac-tools">
        <input type="range" class="ac-zoom" min="0" max="100" step="1" [value]="slider" (input)="zoom(+$any($event.target).value)" aria-label="Zoom" />
        <button type="button" class="btn" (click)="recenter()">Recentrer</button>
      </div>
      <div class="ac-actions">
        <button type="button" class="btn" (click)="close()">Annuler</button>
        <button type="button" class="btn btn-primary" (click)="save()">Enregistrer l'image</button>
      </div>
    </div>
  `,
  changeDetection: ChangeDetectionStrategy.Eager,
  styles: [`
    .ac-current { display: flex; align-items: center; gap: 0.75rem; }
    .ac-preview { width: 3.5rem; height: 3.5rem; border-radius: 50%; overflow: hidden; flex: 0 0 auto;
                  display: inline-flex; align-items: center; justify-content: center; background: var(--primary); color: var(--on-primary);
                  font-weight: 700; font-size: 1.3rem; }
    .ac-preview img, .ac-preview canvas { width: 100%; height: 100%; object-fit: cover; }
    .ac-buttons { display: flex; flex-wrap: wrap; gap: 0.5rem; min-width: 0; }
    .ac-buttons .btn { max-width: 100%; white-space: normal; }
    .ac-error { margin: 0.6rem 0 0; font-size: 0.85rem; color: var(--danger); }
    .ac-editor { margin-top: 0.75rem; }
    .ac-hint { max-width: 30rem; margin: 0 auto 0.6rem; font-size: 0.8rem; color: var(--muted); text-align: center; }
    .ac-by-touch { display: none; }
    @media (pointer: coarse) {
      .ac-by-touch { display: inline; }
      .ac-by-mouse { display: none; }
    }
    /* 240 px : FRAME (utils/avatar-crop.ts). Fond blanc dans les deux thèmes, comme l'image enregistrée hors de la photo ;
       le contour est une ombre : une bordure décalerait la photo. */
    .ac-frame { position: relative; width: 240px; height: 240px; overflow: hidden; border-radius: 8px; background: #ffffff;
                box-shadow: 0 0 0 1px var(--border-strong); touch-action: none; user-select: none; cursor: grab; margin: 0 auto; }
    .ac-frame:active { cursor: grabbing; }
    .ac-frame img { position: absolute; max-width: none; user-select: none; pointer-events: none; }
    .ac-mask { position: absolute; inset: 0; border-radius: 50%; box-shadow: 0 0 0 200px rgba(15, 23, 42, 0.55);
               pointer-events: none; }
    .ac-tools { display: flex; align-items: center; gap: 0.75rem; width: min(300px, 100%); margin: 0.75rem auto; }
    .ac-zoom { flex: 1 1 0; min-width: 0; margin: 0; }
    .ac-actions { display: flex; flex-wrap: wrap; justify-content: center; gap: 0.5rem; }
  `]
})
export class AvatarCropperComponent implements OnDestroy {
  /** Image actuelle du compte (data URL), null s'il n'y en a pas */
  @Input() current: string | null = null;
  /** Initiales affichées à la place de l'image (aperçu) */
  @Input() initials = '?';
  /** Image recadrée (data URL JPEG), ou null pour revenir aux initiales */
  @Output() readonly cropped = new EventEmitter<string | null>();

  @ViewChild('choose') private choose?: ElementRef<HTMLButtonElement>;
  /** Canvas de la pastille : dessiné dès qu'il paraît, puis à chaque changement de vue (`show`) */
  @ViewChild('preview') set preview(canvas: ElementRef<HTMLCanvasElement> | undefined) {
    this.canvas = canvas?.nativeElement;
    this.paint();
  }
  private canvas?: HTMLCanvasElement;
  private readonly zone = inject(NgZone);

  readonly output = OUTPUT;
  /** Photo en cours de recadrage ; absente : la pastille montre l'image actuelle ou les initiales */
  photo?: HTMLImageElement;
  size: CropImage = { width: 1, height: 1 };
  view: CropView = { x: 0, y: 0, scale: 1 };
  error = '';

  /** Rang du dernier fichier choisi : une photo longue à lire ne remplace pas celle choisie après elle */
  private turn = 0;
  /** Doigts posés sur le cadre, ou souris */
  private readonly pointers = new Map<number, CropPoint>();
  /** Photo et doigts au moment où le dernier doigt s'est posé ou levé : le geste se calcule depuis là */
  private grip = { view: this.view, middle: CENTER, spread: 0 };
  private painting = 0;

  get slider(): number {
    return sliderOf(this.size, this.view.scale);
  }

  ngOnDestroy(): void {
    this.drop();
  }

  load(input: HTMLInputElement): void {
    const file = input.files?.[0];
    input.value = '';
    if (!file) {
      return;
    }
    const turn = ++this.turn;
    this.error = '';
    const photo = new Image();
    const loaded = (readable: boolean) => {
      if (turn === this.turn && readable) {
        this.open(photo);
        return;
      }
      URL.revokeObjectURL(photo.src);
      if (turn === this.turn) {
        this.error = 'Cette image ne peut pas être lue par le navigateur. Choisissez une photo JPEG ou PNG.';
      }
    };
    photo.onload = () => loaded(photo.naturalWidth > 0 && photo.naturalHeight > 0);
    photo.onerror = () => loaded(false);
    photo.src = URL.createObjectURL(file);
  }

  remove(): void {
    this.choose?.nativeElement.focus();
    this.cropped.emit(null);
  }

  press(e: PointerEvent): void {
    if (e.pointerType === 'mouse' && e.button !== 0) {
      return;
    }
    // Sous Firefox, un glissement peut sinon saisir du texte et annuler le déplacement de la photo.
    e.preventDefault();
    const frame = e.currentTarget as HTMLElement;
    frame.focus({ preventScroll: true });
    frame.setPointerCapture(e.pointerId);
    this.pointers.set(e.pointerId, this.pointOf(e));
    this.hold();
  }

  /** Un doigt déplace la photo ; deux doigts la déplacent et l'agrandissent, autour du point qui est entre eux. */
  drag(e: PointerEvent): void {
    if (!this.pointers.has(e.pointerId)) {
      return;
    }
    this.pointers.set(e.pointerId, this.pointOf(e));
    const { view, middle, spread } = this.grip;
    const now = this.fingers();
    this.show(carry(this.size, view, spread ? (view.scale * now.spread) / spread : view.scale, middle, now.middle));
  }

  release(e: PointerEvent): void {
    if (this.pointers.delete(e.pointerId)) {
      this.hold();
    }
  }

  /** Molette autour du pointeur ; Ctrl : pincement du pavé tactile, dont les pas sont bien plus petits. */
  wheel(e: WheelEvent): void {
    e.preventDefault();
    const pixels = e.deltaY * (e.deltaMode === WheelEvent.DOM_DELTA_LINE ? 33 : 1);
    const step = e.ctrlKey ? Math.min(Math.max(pixels, -30), 30) * 0.01 : pixels * 0.001;
    this.change(carry(this.size, this.view, this.view.scale * Math.exp(-step), this.pointOf(e)));
  }

  key(e: KeyboardEvent): void {
    if (e.ctrlKey || e.altKey || e.metaKey) {
      return;
    }
    const step = e.shiftKey ? 1 : 10;
    const moves: Record<string, [number, number]> = { ArrowLeft: [-step, 0], ArrowRight: [step, 0], ArrowUp: [0, -step], ArrowDown: [0, step] };
    const move = moves[e.key];
    if (move) {
      this.change(carry(this.size, this.view, this.view.scale, CENTER, { x: CENTER.x + move[0], y: CENTER.y + move[1] }));
    } else if (e.key === '+' || e.key === '=') {
      this.change(carry(this.size, this.view, this.view.scale * 1.1, CENTER));
    } else if (e.key === '-') {
      this.change(carry(this.size, this.view, this.view.scale / 1.1, CENTER));
    } else {
      return;
    }
    e.preventDefault();
  }

  zoom(slider: number): void {
    this.change(carry(this.size, this.view, scaleOf(this.size, slider), CENTER));
  }

  recenter(): void {
    this.change(centered(this.size, this.view.scale));
  }

  save(): void {
    this.paint();
    const image = this.canvas?.toDataURL('image/jpeg', 0.85);
    if (image) {
      this.cropped.emit(image);
      this.close();
    }
  }

  close(): void {
    this.drop();
    this.choose?.nativeElement.focus();
  }

  private open(photo: HTMLImageElement): void {
    this.drop();
    this.photo = photo;
    this.size = { width: photo.naturalWidth, height: photo.naturalHeight };
    this.change(startView(this.size));
  }

  /** Abandonne la photo en cours, et celle qui serait encore en lecture. */
  private drop(): void {
    this.turn++;
    this.error = '';
    this.pointers.clear();
    cancelAnimationFrame(this.painting);
    this.painting = 0;
    if (this.photo) {
      URL.revokeObjectURL(this.photo.src);
      this.photo = undefined;
    }
  }

  /** Changement fait hors d'un geste : un doigt resté posé reprend depuis la nouvelle vue. */
  private change(view: CropView): void {
    this.show(view);
    this.hold();
  }

  private hold(): void {
    this.grip = { view: this.view, ...this.fingers() };
  }

  /** Aperçu redessiné une fois par image de l'écran, hors de la zone d'Angular (nombreux `pointermove`) */
  private show(view: CropView): void {
    this.view = view;
    this.zone.runOutsideAngular(() => {
      this.painting ||= requestAnimationFrame(() => {
        this.painting = 0;
        this.paint();
      });
    });
  }

  private paint(): void {
    const context = this.canvas?.getContext('2d');
    if (context && this.photo) {
      drawCrop(context, this.photo, this.size, this.view);
    }
  }

  /** Milieu et écartement des doigts posés (deux au plus comptent) */
  private fingers(): { middle: CropPoint; spread: number } {
    const [a, b = a] = this.pointers.values();
    return a ? { middle: { x: (a.x + b.x) / 2, y: (a.y + b.y) / 2 }, spread: Math.hypot(a.x - b.x, a.y - b.y) } : { middle: CENTER, spread: 0 };
  }

  private pointOf(e: MouseEvent): CropPoint {
    const frame = (e.currentTarget as HTMLElement).getBoundingClientRect();
    return { x: e.clientX - frame.left, y: e.clientY - frame.top };
  }
}
