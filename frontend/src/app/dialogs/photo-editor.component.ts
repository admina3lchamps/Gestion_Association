import { AfterViewInit, Component, ElementRef, HostListener, OnDestroy, ViewChild, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { PhotosService } from '../services/photos.service';
import { AppStateService } from '../services/app-state.service';
import { IconComponent } from '../components/icon.component';

/** Cadre de recadrage, en fractions (0 à 1) de l'image telle qu'elle est affichée (après rotation). */
interface Crop { x: number; y: number; w: number; h: number; }
type Corner = 'nw' | 'ne' | 'sw' | 'se';

/** Au-delà, l'image est travaillée en taille réduite : un canvas plus grand échoue sur beaucoup de téléphones. */
const MAX_PIXELS = 16_000_000;
const PREVIEW_SIDE = 1600;
const MIN_SIZE = 0.05;

/**
 * Retouche d'une photo de la galerie : rotation par quarts de tour et recadrage (libre, 1:1, 4:3, 16:9), à la souris, au
 * doigt ou au clavier. L'image est dessinée dans un canvas du navigateur puis renvoyée au serveur en JPEG ; elle
 * remplace la photo (SharePoint garde la version précédente).
 * Posé sur <div class="modal-backdrop photo-editor" app-photo-editor>.
 */
@Component({
  selector: 'div[app-photo-editor]',
  host: { class: 'modal-backdrop photo-editor' },
  standalone: true,
  imports: [CommonModule, FormsModule, IconComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  template: `
    <div class="modal-card photo-editor-card" *ngIf="photos.editing as p" (click)="$event.stopPropagation()" role="dialog" aria-modal="true"
         aria-label="Retoucher la photo">
      <button type="button" class="modal-close" (click)="photos.editing = null" title="Fermer" aria-label="Fermer"><app-icon class="sm" name="x"></app-icon></button>
      <div class="photo-editor-bar" role="toolbar" aria-label="Retouche">
        <button type="button" class="btn" (click)="rotate(-1)" [disabled]="!ready || saving" title="Pivoter d'un quart de tour vers la gauche">
          <app-icon class="sm" name="rotate-left"></app-icon><span>Pivoter à gauche</span></button>
        <button type="button" class="btn" (click)="rotate(1)" [disabled]="!ready || saving" title="Pivoter d'un quart de tour vers la droite">
          <app-icon class="sm" name="rotate-right"></app-icon><span>Pivoter à droite</span></button>
        <label class="photo-editor-ratio">Cadre
          <select [ngModel]="ratio" (ngModelChange)="setRatio($event)" [disabled]="!ready || saving">
            <option value="free">Libre</option>
            <option value="1">Carré (1:1)</option>
            <option value="1.3333">4:3</option>
            <option value="1.7778">16:9</option>
          </select>
        </label>
        <button type="button" class="btn" (click)="reset()" [disabled]="!ready || saving || !changed">Réinitialiser</button>
      </div>

      <div class="photo-canvas" #stage>
        <p class="photo-editor-wait" *ngIf="!ready && !failed" role="status">Chargement de la photo…</p>
        <p class="photo-editor-wait" *ngIf="failed" role="alert">La photo n'a pas pu être chargée pour la retouche.</p>
        <div class="photo-crop-wrap" [hidden]="!ready" [style.width.px]="shown.w" [style.height.px]="shown.h"
             (pointermove)="onPointerMove($event)" (pointerup)="drag = undefined" (pointercancel)="drag = undefined">
          <canvas #preview></canvas>
          <div class="photo-crop" tabindex="0" role="group"
               aria-label="Cadre de recadrage : flèches pour le déplacer, Maj et flèches pour le redimensionner"
               [style.left.%]="crop.x * 100" [style.top.%]="crop.y * 100" [style.width.%]="crop.w * 100" [style.height.%]="crop.h * 100"
               (pointerdown)="onPointerDown($event, 'move')" (keydown)="onCropKey($event)">
            <span class="photo-crop-handle nw" (pointerdown)="onPointerDown($event, 'nw')"></span>
            <span class="photo-crop-handle ne" (pointerdown)="onPointerDown($event, 'ne')"></span>
            <span class="photo-crop-handle sw" (pointerdown)="onPointerDown($event, 'sw')"></span>
            <span class="photo-crop-handle se" (pointerdown)="onPointerDown($event, 'se')"></span>
          </div>
        </div>
      </div>

      <div class="photo-editor-foot">
        <p class="photo-editor-note">
          <span *ngIf="ready">{{ outWidth }}&nbsp;×&nbsp;{{ outHeight }}&nbsp;px. </span>
          <b *ngIf="reduced">Photo très grande : elle sera enregistrée en taille réduite. </b>
          L'ancienne version reste dans l'historique des versions de SharePoint.
        </p>
        <div class="photo-actions">
          <button type="button" class="btn" (click)="photos.editing = null">Annuler</button>
          <button type="button" class="btn btn-primary" [disabled]="!ready || saving || !changed" (click)="save()">
            {{ saving ? 'Enregistrement…' : 'Enregistrer' }}</button>
        </div>
      </div>
    </div>`
})
export class PhotoEditorComponent implements AfterViewInit, OnDestroy {
  protected readonly photos = inject(PhotosService);
  private readonly state = inject(AppStateService);

  @ViewChild('stage') private stage?: ElementRef<HTMLElement>;
  @ViewChild('preview') private preview?: ElementRef<HTMLCanvasElement>;

  ready = false;
  failed = false;
  saving = false;
  /** L'original dépassait la taille de travail : le résultat sera plus petit que lui */
  reduced = false;
  /** Quarts de tour vers la droite (0 à 3) */
  turns = 0;
  ratio = 'free';
  crop: Crop = { x: 0, y: 0, w: 1, h: 1 };
  /** Taille d'affichage de l'aperçu, en pixels d'écran */
  shown = { w: 0, h: 0 };
  drag?: { mode: 'move' | Corner; x: number; y: number; from: Crop };

  /** Image de travail (au plus MAX_PIXELS) et sa copie réduite pour l'aperçu */
  private work?: HTMLCanvasElement;
  private small?: HTMLCanvasElement;
  private objectUrl?: string;

  ngAfterViewInit(): void {
    void this.load();
  }

  ngOnDestroy(): void {
    if (this.objectUrl) {
      URL.revokeObjectURL(this.objectUrl);
    }
  }

  /** Dimensions de l'image après rotation. */
  private get turned(): { w: number; h: number } {
    const w = this.work?.width ?? 1;
    const h = this.work?.height ?? 1;
    return this.turns % 2 === 0 ? { w, h } : { w: h, h: w };
  }

  get outWidth(): number {
    return Math.max(1, Math.round(this.crop.w * this.turned.w));
  }

  get outHeight(): number {
    return Math.max(1, Math.round(this.crop.h * this.turned.h));
  }

  get changed(): boolean {
    return this.turns !== 0 || this.crop.w < 0.999 || this.crop.h < 0.999;
  }

  private async load(): Promise<void> {
    const p = this.photos.editing;
    if (!p) {
      return;
    }
    try {
      const response = await fetch(`/api/photos/${p.id}/content?v=${p.revision}`, { credentials: 'same-origin' });
      if (!response.ok) {
        throw new Error(String(response.status));
      }
      this.objectUrl = URL.createObjectURL(await response.blob());
      const img = new Image();
      img.src = this.objectUrl;
      await img.decode();
      const pixels = img.naturalWidth * img.naturalHeight;
      const scale = pixels > MAX_PIXELS ? Math.sqrt(MAX_PIXELS / pixels) : 1;
      this.reduced = scale < 1;
      this.work = draw(img, Math.max(1, Math.floor(img.naturalWidth * scale)), Math.max(1, Math.floor(img.naturalHeight * scale)));
      const side = Math.max(this.work.width, this.work.height);
      const down = Math.min(1, PREVIEW_SIDE / side);
      this.small = down < 1 ? draw(this.work, Math.round(this.work.width * down), Math.round(this.work.height * down)) : this.work;
      this.ready = true;
      this.render();
    } catch {
      this.failed = true;
    }
  }

  rotate(direction: -1 | 1): void {
    this.turns = (this.turns + direction + 4) % 4;
    this.crop = this.fullCrop();
    this.render();
  }

  setRatio(ratio: string): void {
    this.ratio = ratio;
    this.crop = this.fullCrop();
  }

  reset(): void {
    this.turns = 0;
    this.ratio = 'free';
    this.crop = { x: 0, y: 0, w: 1, h: 1 };
    this.render();
  }

  /** Plus grand cadre centré au rapport choisi (toute l'image en cadre libre). */
  private fullCrop(): Crop {
    const k = this.heightPerWidth();
    if (k === null) {
      return { x: 0, y: 0, w: 1, h: 1 };
    }
    const w = Math.min(1, 1 / k);
    const h = w * k;
    return { x: (1 - w) / 2, y: (1 - h) / 2, w, h };
  }

  /** Hauteur du cadre (en fraction) pour une largeur de 1 (en fraction), au rapport choisi ; null en cadre libre. */
  private heightPerWidth(): number | null {
    const aspect = Number(this.ratio);
    return Number.isFinite(aspect) && aspect > 0 ? this.turned.w / (aspect * this.turned.h) : null;
  }

  /** Dessine l'aperçu pivoté et l'ajuste à la place disponible. */
  private render(): void {
    const canvas = this.preview?.nativeElement;
    const source = this.small;
    if (!canvas || !source) {
      return;
    }
    const odd = this.turns % 2 === 1;
    canvas.width = odd ? source.height : source.width;
    canvas.height = odd ? source.width : source.height;
    const ctx = canvas.getContext('2d');
    if (ctx) {
      turn(ctx, this.turns, canvas.width, canvas.height);
      ctx.drawImage(source, 0, 0);
    }
    this.fit();
  }

  @HostListener('window:resize')
  fit(): void {
    const stage = this.stage?.nativeElement;
    if (!stage || !this.work) {
      return;
    }
    const scale = Math.min((stage.clientWidth - 24) / this.turned.w, (stage.clientHeight - 24) / this.turned.h);
    this.shown = { w: Math.max(40, Math.floor(this.turned.w * scale)), h: Math.max(40, Math.floor(this.turned.h * scale)) };
  }

  // ---------------------------------------------------------------- cadre : souris, doigt, clavier

  onPointerDown(event: PointerEvent, mode: 'move' | Corner): void {
    if (this.saving) {
      return;
    }
    event.preventDefault();
    event.stopPropagation();
    this.drag = { mode, x: event.clientX, y: event.clientY, from: { ...this.crop } };
  }

  onPointerMove(event: PointerEvent): void {
    const drag = this.drag;
    if (!drag || this.shown.w === 0) {
      return;
    }
    if (event.buttons === 0 && event.pointerType === 'mouse') {
      this.drag = undefined;
      return;
    }
    const dx = (event.clientX - drag.x) / this.shown.w;
    const dy = (event.clientY - drag.y) / this.shown.h;
    this.crop = drag.mode === 'move' ? moved(drag.from, dx, dy) : resized(drag.from, drag.mode, dx, dy, this.heightPerWidth());
  }

  /** Flèches : déplacer le cadre ; Maj + flèches : le redimensionner par son coin inférieur droit. */
  onCropKey(event: KeyboardEvent): void {
    const step = 0.02;
    const d = { ArrowLeft: [-step, 0], ArrowRight: [step, 0], ArrowUp: [0, -step], ArrowDown: [0, step] }[event.key];
    if (!d || this.saving) {
      return;
    }
    event.preventDefault();
    event.stopPropagation();
    this.crop = event.shiftKey ? resized(this.crop, 'se', d[0], d[1], this.heightPerWidth()) : moved(this.crop, d[0], d[1]);
  }

  // ---------------------------------------------------------------- enregistrement

  save(): void {
    const p = this.photos.editing;
    const work = this.work;
    if (!p || !work || this.saving) {
      return;
    }
    const width = this.outWidth;
    const height = this.outHeight;
    const out = document.createElement('canvas');
    out.width = width;
    out.height = height;
    const ctx = out.getContext('2d');
    if (!ctx) {
      this.state.showToast('La retouche a échoué sur cet appareil');
      return;
    }
    // Fond blanc : une image PNG transparente devient un JPEG lisible
    ctx.fillStyle = '#fff';
    ctx.fillRect(0, 0, width, height);
    ctx.translate(-Math.round(this.crop.x * this.turned.w), -Math.round(this.crop.y * this.turned.h));
    turn(ctx, this.turns, this.turned.w, this.turned.h);
    ctx.drawImage(work, 0, 0);
    this.saving = true;
    out.toBlob((blob) => {
      if (!blob || blob.size === 0) {
        this.saving = false;
        this.state.showToast('La retouche a échoué sur cet appareil : la photo est inchangée');
        return;
      }
      this.photos.saveEdited(p, blob, width, height, (ok) => {
        this.saving = false;
        if (ok) {
          this.photos.editing = null;
        }
      });
    }, 'image/jpeg', 0.92);
  }
}

/** Copie d'une image à la taille donnée. */
function draw(source: CanvasImageSource, width: number, height: number): HTMLCanvasElement {
  const canvas = document.createElement('canvas');
  canvas.width = width;
  canvas.height = height;
  const ctx = canvas.getContext('2d');
  if (!ctx) {
    throw new Error('canvas indisponible');
  }
  ctx.imageSmoothingQuality = 'high';
  ctx.drawImage(source, 0, 0, width, height);
  return canvas;
}

/** Place le repère pour dessiner l'image pivotée de `turns` quarts de tour vers la droite dans une zone w × h. */
function turn(ctx: CanvasRenderingContext2D, turns: number, w: number, h: number): void {
  if (turns === 1) {
    ctx.translate(w, 0);
  } else if (turns === 2) {
    ctx.translate(w, h);
  } else if (turns === 3) {
    ctx.translate(0, h);
  }
  ctx.rotate((turns * Math.PI) / 2);
}

const clamp = (v: number, min: number, max: number) => Math.min(max, Math.max(min, v));

function moved(c: Crop, dx: number, dy: number): Crop {
  return { ...c, x: clamp(c.x + dx, 0, 1 - c.w), y: clamp(c.y + dy, 0, 1 - c.h) };
}

/**
 * Cadre redimensionné par un coin, le coin opposé restant fixe ; `k` (hauteur par largeur, en fractions) impose le
 * rapport quand il n'est pas null. Le cadre reste dans l'image et garde une taille minimale.
 */
function resized(c: Crop, corner: Corner, dx: number, dy: number, k: number | null): Crop {
  const west = corner === 'nw' || corner === 'sw';
  const north = corner === 'nw' || corner === 'ne';
  const anchorX = west ? c.x + c.w : c.x;
  const anchorY = north ? c.y + c.h : c.y;
  const maxW = west ? anchorX : 1 - anchorX;
  const maxH = north ? anchorY : 1 - anchorY;
  let w = clamp(c.w + (west ? -dx : dx), MIN_SIZE, maxW);
  let h = clamp(c.h + (north ? -dy : dy), MIN_SIZE, maxH);
  if (k !== null) {
    w = Math.min(w, maxH / k);
    h = w * k;
  }
  return { x: west ? anchorX - w : anchorX, y: north ? anchorY - h : anchorY, w, h };
}
