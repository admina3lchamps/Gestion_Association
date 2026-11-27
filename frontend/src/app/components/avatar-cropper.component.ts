import { Component, ElementRef, EventEmitter, Input, Output, ViewChild, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';

/**
 * Image du compte : choix d'une image puis de la partie à garder (déplacer au doigt ou à la souris, zoom),
 * enregistrée en carré 256 × 256 (JPEG). « Retirer » remet les initiales.
 */
@Component({
  selector: 'app-avatar-cropper',
  standalone: true,
  imports: [CommonModule],
  template: `
    <div class="ac">
      <div class="ac-current">
        <span class="ac-preview">
          <img *ngIf="current; else initialsTpl" [src]="current" alt="Image actuelle" />
          <ng-template #initialsTpl><span class="ac-initials">{{ initials }}</span></ng-template>
        </span>
        <span class="ac-buttons">
          <label class="ac-btn">Choisir une image…
            <input #file type="file" accept="image/*" hidden (change)="load(file)" />
          </label>
          <button type="button" class="ac-btn" *ngIf="current" (click)="cropped.emit(null)">Retirer l'image</button>
        </span>
      </div>
      <div class="ac-editor" *ngIf="src">
        <p class="ac-hint">Déplacez l'image et réglez le zoom : la partie dans le cercle sera utilisée.</p>
        <div class="ac-frame" (pointerdown)="start($event)" (pointermove)="move($event)" (pointerup)="end()" (pointercancel)="end()"
             (wheel)="wheel($event)">
          <img #img [src]="src" alt="" draggable="false" (load)="fit()"
               [style.width.px]="naturalW * scale" [style.height.px]="naturalH * scale"
               [style.left.px]="x" [style.top.px]="y" />
          <span class="ac-mask"></span>
        </div>
        <input type="range" class="ac-zoom" [min]="minScale" [max]="minScale * 4" step="0.001" [value]="scale"
               (input)="zoom(+$any($event.target).value)" aria-label="Zoom" />
        <div class="ac-actions">
          <button type="button" class="ac-btn" (click)="src = null">Annuler</button>
          <button type="button" class="ac-btn ac-primary" (click)="save()">Enregistrer l'image</button>
        </div>
      </div>
    </div>
  `,
  changeDetection: ChangeDetectionStrategy.Eager,
  styles: [`
    .ac-current { display: flex; align-items: center; gap: 0.75rem; }
    .ac-preview { width: 3.5rem; height: 3.5rem; border-radius: 50%; overflow: hidden; flex: 0 0 auto;
                  display: inline-flex; align-items: center; justify-content: center; background: var(--primary); color: var(--on-primary);
                  font-weight: 700; font-size: 1.3rem; }
    .ac-preview img { width: 100%; height: 100%; object-fit: cover; }
    .ac-buttons { display: flex; flex-wrap: wrap; gap: 0.4rem; }
    .ac-btn { border: 1px solid var(--border); background: var(--surface); color: inherit; border-radius: 6px; padding: 0.3rem 0.6rem;
              font: inherit; font-size: 0.82rem; font-weight: 600; cursor: pointer; }
    .ac-primary { background: var(--primary); border-color: var(--primary); color: var(--on-primary); }
    .ac-editor { margin-top: 0.6rem; }
    .ac-hint { margin: 0 0 0.4rem; font-size: 0.8rem; color: var(--muted); }
    .ac-frame { position: relative; width: 240px; height: 240px; overflow: hidden; border-radius: 8px; background: var(--tooltip);
                touch-action: none; cursor: grab; margin: 0 auto; }
    .ac-frame img { position: absolute; max-width: none; user-select: none; pointer-events: none; }
    .ac-mask { position: absolute; inset: 0; border-radius: 50%; box-shadow: 0 0 0 200px rgba(15, 23, 42, 0.55);
               pointer-events: none; }
    .ac-zoom { display: block; width: 240px; margin: 0.5rem auto; }
    .ac-actions { display: flex; justify-content: center; gap: 0.5rem; }
  `]
})
export class AvatarCropperComponent {
  /** Image actuelle du compte (data URL), null s'il n'y en a pas */
  @Input() current: string | null = null;
  /** Initiales affichées à la place de l'image (aperçu) */
  @Input() initials = '?';
  /** Image recadrée (data URL JPEG), ou null pour revenir aux initiales */
  @Output() cropped = new EventEmitter<string | null>();

  @ViewChild('img') private img?: ElementRef<HTMLImageElement>;

  private static readonly FRAME = 240;
  private static readonly OUTPUT = 256;

  src: string | null = null;
  naturalW = 0;
  naturalH = 0;
  scale = 1;
  minScale = 1;
  x = 0;
  y = 0;
  private drag?: { px: number; py: number; x: number; y: number };

  load(input: HTMLInputElement): void {
    const file = input.files?.[0];
    input.value = '';
    if (!file || !file.type.startsWith('image/')) {
      return;
    }
    const reader = new FileReader();
    reader.onload = () => (this.src = reader.result as string);
    reader.readAsDataURL(file);
  }

  /** Image chargée : elle couvre tout le cadre, centrée. */
  fit(): void {
    const el = this.img?.nativeElement;
    if (!el) {
      return;
    }
    this.naturalW = el.naturalWidth;
    this.naturalH = el.naturalHeight;
    this.minScale = AvatarCropperComponent.FRAME / Math.min(this.naturalW, this.naturalH);
    this.scale = this.minScale;
    this.x = (AvatarCropperComponent.FRAME - this.naturalW * this.scale) / 2;
    this.y = (AvatarCropperComponent.FRAME - this.naturalH * this.scale) / 2;
  }

  start(e: PointerEvent): void {
    (e.target as HTMLElement).setPointerCapture?.(e.pointerId);
    this.drag = { px: e.clientX, py: e.clientY, x: this.x, y: this.y };
  }

  move(e: PointerEvent): void {
    if (this.drag) {
      this.x = this.drag.x + e.clientX - this.drag.px;
      this.y = this.drag.y + e.clientY - this.drag.py;
      this.clamp();
    }
  }

  end(): void {
    this.drag = undefined;
  }

  wheel(e: WheelEvent): void {
    e.preventDefault();
    this.zoom(this.scale * (e.deltaY < 0 ? 1.08 : 1 / 1.08));
  }

  /** Zoom autour du centre du cadre */
  zoom(value: number): void {
    const next = Math.min(Math.max(value, this.minScale), this.minScale * 4);
    const c = AvatarCropperComponent.FRAME / 2;
    this.x = c - ((c - this.x) * next) / this.scale;
    this.y = c - ((c - this.y) * next) / this.scale;
    this.scale = next;
    this.clamp();
  }

  /** L'image couvre toujours tout le cadre */
  private clamp(): void {
    const f = AvatarCropperComponent.FRAME;
    this.x = Math.min(0, Math.max(f - this.naturalW * this.scale, this.x));
    this.y = Math.min(0, Math.max(f - this.naturalH * this.scale, this.y));
  }

  save(): void {
    const el = this.img?.nativeElement;
    if (!el) {
      return;
    }
    const out = AvatarCropperComponent.OUTPUT;
    const canvas = document.createElement('canvas');
    canvas.width = out;
    canvas.height = out;
    const ctx = canvas.getContext('2d');
    if (!ctx) {
      return;
    }
    const size = AvatarCropperComponent.FRAME / this.scale;
    ctx.drawImage(el, -this.x / this.scale, -this.y / this.scale, size, size, 0, 0, out, out);
    this.cropped.emit(canvas.toDataURL('image/jpeg', 0.85));
    this.src = null;
  }
}
