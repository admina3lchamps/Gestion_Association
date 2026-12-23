import { IconComponent } from '../components/icon.component';
import { AfterViewInit, Component, ElementRef, ViewChild, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { PhotosService } from '../services/photos.service';
import { AppStateService } from '../services/app-state.service';
import { Photo } from '../models/planning.models';

/** Case d'une disposition, en fractions de la zone des photos. */
interface Cell { x: number; y: number; w: number; h: number; }
type Format = 'square' | 'landscape' | 'portrait';

/** Grand côté de l'image produite, en pixels. */
const LONG_SIDE = 2400;
const FORMATS: { id: Format; label: string; w: number; h: number }[] = [
  { id: 'landscape', label: 'Paysage (4:3)', w: LONG_SIDE, h: LONG_SIDE * 3 / 4 },
  { id: 'square', label: 'Carré', w: LONG_SIDE, h: LONG_SIDE },
  { id: 'portrait', label: 'Portrait (3:4)', w: LONG_SIDE * 3 / 4, h: LONG_SIDE }
];

/** Rangées de `counts[i]` cases de même taille. */
function rows(counts: number[]): Cell[] {
  const cells: Cell[] = [];
  counts.forEach((n, r) => {
    for (let c = 0; c < n; c++) {
      cells.push({ x: c / n, y: r / counts.length, w: 1 / n, h: 1 / counts.length });
    }
  });
  return cells;
}

/** Colonnes de `counts[i]` cases de même taille. */
function cols(counts: number[]): Cell[] {
  return rows(counts).map((c) => ({ x: c.y, y: c.x, w: c.h, h: c.w }));
}

/** Dispositions proposées selon le nombre de photos (au moins deux par nombre). */
const LAYOUTS: { [count: number]: Cell[][] } = {
  2: [cols([1, 1]), rows([1, 1])],
  3: [rows([1, 2]), cols([1, 2]), rows([2, 1])],
  4: [rows([2, 2]), rows([1, 3]), cols([1, 3])],
  5: [rows([2, 3]), cols([2, 3]), rows([3, 2])],
  6: [rows([3, 3]), cols([3, 3]), rows([1, 2, 3])],
  7: [rows([2, 3, 2]), cols([2, 3, 2]), rows([3, 4])],
  8: [rows([3, 2, 3]), cols([3, 2, 3]), rows([4, 4])],
  9: [rows([3, 3, 3]), rows([2, 3, 4]), cols([2, 3, 4])]
};

/**
 * Compositeur de collage : assemble 2 à 9 photos de la galerie en une seule image (format, disposition, marge, titre),
 * dessinée dans un canvas du navigateur à partir des vues de la galerie, puis enregistrée comme une photo « Collage ».
 * Posé sur <div class="modal-backdrop photo-collage" app-photo-collage>.
 */
@Component({
  selector: 'div[app-photo-collage]',
  host: { class: 'modal-backdrop photo-collage' },
  standalone: true,
  imports: [IconComponent, CommonModule, FormsModule],
  changeDetection: ChangeDetectionStrategy.Eager,
  template: `
    <div class="modal-card photo-collage-card" *ngIf="photos.collage as chosen" (click)="$event.stopPropagation()" role="dialog"
         aria-modal="true" aria-label="Créer un collage">
      <button type="button" class="modal-close" (click)="photos.collage = null" title="Fermer" aria-label="Fermer"><app-icon class="sm" name="x"></app-icon></button>
      <div class="photo-collage-preview">
        <canvas #canvas role="img" [attr.aria-label]="'Aperçu du collage de ' + chosen.length + ' photos'"></canvas>
        <p class="photo-editor-wait" *ngIf="loading" role="status">Préparation de l'aperçu…</p>
        <p class="photo-editor-wait" *ngIf="failed" role="alert">Certaines photos n'ont pas pu être chargées : le collage est impossible.</p>
      </div>
      <form class="photo-collage-form" (ngSubmit)="save()">
        <h3>Créer un collage</h3>
        <p class="hint">{{ chosen.length }} photos. Le collage est enregistré dans la galerie{{ albumLabel ? ' (' + albumLabel + ')' : '' }}.</p>
        <div class="form-row">
          <label for="collage-format">Format</label>
          <select id="collage-format" name="format" [(ngModel)]="format" (ngModelChange)="render()">
            <option *ngFor="let f of formats" [value]="f.id">{{ f.label }}</option>
          </select>
        </div>
        <div class="form-row">
          <label for="collage-layout">Disposition</label>
          <select id="collage-layout" name="layout" [(ngModel)]="layout" (ngModelChange)="render()">
            <option *ngFor="let l of layouts; let i = index" [ngValue]="i">Disposition {{ i + 1 }}</option>
          </select>
        </div>
        <div class="form-row">
          <label for="collage-margin">Marge blanche</label>
          <select id="collage-margin" name="margin" [(ngModel)]="margin" (ngModelChange)="render()">
            <option value="thin">Fine</option>
            <option value="none">Aucune</option>
          </select>
        </div>
        <div class="form-row">
          <label for="collage-title">Titre (facultatif)</label>
          <input id="collage-title" name="title" type="text" maxlength="80" [(ngModel)]="title" (ngModelChange)="render()" />
        </div>
        <div class="photo-actions">
          <button type="button" class="btn" (click)="photos.collage = null">Annuler</button>
          <button type="submit" class="btn btn-primary" [disabled]="loading || failed || saving">
            {{ saving ? 'Enregistrement…' : 'Enregistrer le collage' }}</button>
        </div>
      </form>
    </div>`
})
export class PhotoCollageComponent implements AfterViewInit {
  protected readonly photos = inject(PhotosService);
  private readonly state = inject(AppStateService);
  @ViewChild('canvas') private canvas?: ElementRef<HTMLCanvasElement>;

  readonly formats = FORMATS;
  format: Format = 'landscape';
  layout = 0;
  margin: 'thin' | 'none' = 'thin';
  title = '';
  loading = true;
  failed = false;
  saving = false;

  private readonly chosen: Photo[] = this.photos.collage ?? [];
  private images: HTMLImageElement[] = [];
  /** Album commun aux photos choisies, sinon null */
  private readonly common: Photo | null = this.chosen.every((p) => p.seasonYear === this.chosen[0].seasonYear && p.album === this.chosen[0].album)
    ? this.chosen[0] ?? null : null;
  private readonly sameSeason = this.chosen.every((p) => p.seasonYear === this.chosen[0]?.seasonYear);

  constructor() {
    const first = this.chosen[0];
    if (this.common) {
      this.title = `${this.common.album} — ${this.photos.seasonLabel(this.common.seasonYear)}`;
    } else if (first && this.sameSeason) {
      this.title = `Saison ${this.photos.seasonLabel(first.seasonYear)}`;
    }
  }

  get layouts(): Cell[][] {
    return LAYOUTS[this.chosen.length] ?? [];
  }

  /** Album qui recevra le collage : celui des photos choisies, sinon « Autre ». */
  get albumLabel(): string {
    const first = this.chosen[0];
    return this.common ? `${this.common.album}, ${this.photos.seasonLabel(this.common.seasonYear)}`
      : first && this.sameSeason ? `Autre, ${this.photos.seasonLabel(first.seasonYear)}` : '';
  }

  ngAfterViewInit(): void {
    Promise.all(this.chosen.map((p) => loadImage(this.photos.thumbUrl(p, 'l'))))
      .then((images) => {
        this.images = images;
        this.loading = false;
        this.render();
      })
      .catch(() => {
        this.loading = false;
        this.failed = true;
      });
  }

  /** Dessine le collage à sa taille réelle ; l'aperçu est ce même canvas, réduit par le style. */
  render(): void {
    const canvas = this.canvas?.nativeElement;
    const cells = this.layouts[this.layout];
    const size = FORMATS.find((f) => f.id === this.format) ?? FORMATS[0];
    if (!canvas || !cells || this.images.length !== cells.length) {
      return;
    }
    canvas.width = size.w;
    canvas.height = size.h;
    const ctx = canvas.getContext('2d');
    if (!ctx) {
      return;
    }
    const title = this.title.trim();
    const band = title ? Math.round(size.h * 0.07) : 0;
    const gap = this.margin === 'thin' ? Math.round(LONG_SIDE * 0.008) : 0;
    ctx.fillStyle = '#fff';
    ctx.fillRect(0, 0, size.w, size.h);
    ctx.imageSmoothingQuality = 'high';
    const areaW = size.w - gap;
    const areaH = size.h - band - gap;
    cells.forEach((cell, i) => {
      const x = Math.round(gap + cell.x * areaW);
      const y = Math.round(gap + cell.y * areaH);
      const w = Math.round(gap + (cell.x + cell.w) * areaW) - x - gap;
      const h = Math.round(gap + (cell.y + cell.h) * areaH) - y - gap;
      cover(ctx, this.images[i], x, y, w, h);
    });
    if (title) {
      ctx.fillStyle = '#1b1c1f';
      ctx.textAlign = 'center';
      ctx.textBaseline = 'middle';
      let font = Math.round(band * 0.5);
      do {
        ctx.font = `600 ${font}px system-ui, -apple-system, "Segoe UI", Roboto, sans-serif`;
        font -= 2;
      } while (font > 12 && ctx.measureText(title).width > size.w * 0.94);
      ctx.fillText(title, size.w / 2, size.h - band / 2);
    }
  }

  save(): void {
    const canvas = this.canvas?.nativeElement;
    const first = this.chosen[0];
    if (!canvas || !first || this.loading || this.failed || this.saving) {
      return;
    }
    // Saison des photos si elle existe encore et qu'elle est commune, sinon la plus récente ; activité commune, sinon « Autre »
    const seasons = this.photos.targets;
    const season = seasons.find((t) => this.sameSeason && t.seasonYear === first.seasonYear) ?? seasons[0];
    if (!season) {
      this.state.showToast('Aucune saison disponible pour enregistrer le collage');
      return;
    }
    const eventId = this.common && season.seasonYear === this.common.seasonYear
      && season.events.some((e) => e.id === this.common?.eventId) ? this.common.eventId : null;
    const title = this.title.trim();
    this.saving = true;
    canvas.toBlob((blob) => {
      if (!blob || blob.size === 0) {
        this.saving = false;
        this.state.showToast('Le collage n\'a pas pu être produit sur cet appareil');
        return;
      }
      this.photos.saveCollage(blob, `Collage ${title || 'sans titre'}.jpg`, { seasonYear: season.seasonYear, eventId, caption: title },
        canvas.width, canvas.height, () => (this.saving = false));
    }, 'image/jpeg', 0.9);
  }
}

function loadImage(url: string): Promise<HTMLImageElement> {
  return new Promise((resolve, reject) => {
    const img = new Image();
    img.onload = () => resolve(img);
    img.onerror = () => reject(new Error(url));
    img.src = url;
  });
}

/** Dessine l'image pour qu'elle remplisse la case, recadrée en son centre. */
function cover(ctx: CanvasRenderingContext2D, img: HTMLImageElement, x: number, y: number, w: number, h: number): void {
  const scale = Math.max(w / img.naturalWidth, h / img.naturalHeight);
  const sw = w / scale;
  const sh = h / scale;
  ctx.drawImage(img, (img.naturalWidth - sw) / 2, (img.naturalHeight - sh) / 2, sw, sh, x, y, w, h);
}
