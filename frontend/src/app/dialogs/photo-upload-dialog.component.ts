import { IconComponent } from '../components/icon.component';
import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { AppStateService } from '../services/app-state.service';
import { PhotosService } from '../services/photos.service';
import { PhotoTarget } from '../models/planning.models';

/**
 * Fenêtre « Ajouter des photos » : choix des fichiers (plusieurs à la fois ; appareil photo ou galerie sur téléphone),
 * de la saison et de l'activité, puis envoi une photo après l'autre avec l'avancement. Les envois échoués se relancent.
 * Posé sur <div class="modal-backdrop" app-photo-upload-dialog>.
 */
@Component({
  selector: 'div[app-photo-upload-dialog]',
  host: { class: 'modal-backdrop' },
  standalone: true,
  imports: [IconComponent, CommonModule, FormsModule],
  changeDetection: ChangeDetectionStrategy.Eager,
  template: `
    <div class="modal-card photo-upload" (click)="$event.stopPropagation()" role="dialog" aria-modal="true" aria-label="Ajouter des photos">
      <button type="button" class="modal-close" (click)="photos.closeUpload()" title="Fermer" aria-label="Fermer"><app-icon class="sm" name="x"></app-icon></button>
      <h3>Ajouter des photos</h3>

      <ng-container *ngIf="!photos.job; else progress">
        <div class="form-row">
          <label for="photo-files">Photos et vidéos</label>
          <input id="photo-files" type="file" accept="image/*,video/mp4,video/quicktime,video/webm" multiple (change)="pick($event)" />
          <p class="hint">{{ files.length === 0 ? 'Plusieurs à la fois. Photos JPEG, PNG ou WebP (25\u00a0Mo au plus) ; vidéos MP4, MOV ou WebM (100\u00a0Mo au plus).'
            : files.length + (files.length > 1 ? ' fichiers choisis' : ' fichier choisi') }}</p>
        </div>
        <div class="form-row">
          <label for="photo-season">Saison</label>
          <select id="photo-season" [ngModel]="seasonYear" (ngModelChange)="setSeason($event)">
            <option *ngFor="let t of photos.targets" [ngValue]="t.seasonYear">{{ photos.seasonLabel(t.seasonYear) }}</option>
          </select>
        </div>
        <div class="form-row">
          <label for="photo-event">Activité</label>
          <select id="photo-event" [(ngModel)]="eventId">
            <option [ngValue]="null">Autre (sans activité)</option>
            <option *ngFor="let e of events" [ngValue]="e.id">{{ e.name }}</option>
          </select>
        </div>
        <div class="form-row">
          <label for="photo-caption">Légende (facultative)</label>
          <input id="photo-caption" type="text" maxlength="200" [(ngModel)]="caption" placeholder="La même pour toutes les photos du lot" />
        </div>
        <div class="modal-actions">
          <button type="button" class="btn" (click)="photos.closeUpload()">Annuler</button>
          <button type="button" class="btn btn-primary" [disabled]="files.length === 0 || seasonYear == null" (click)="start()">Ajouter</button>
        </div>
      </ng-container>

      <ng-template #progress>
        <ng-container *ngIf="photos.job as job">
          <p class="photo-upload-status" role="status">
            <ng-container *ngIf="job.running">Envoi en cours : {{ job.done }} / {{ job.total }}</ng-container>
            <ng-container *ngIf="!job.running">
              {{ job.added }} {{ job.added > 1 ? 'fichiers ajoutés' : 'fichier ajouté' }}<span *ngIf="job.duplicates > 0">,
              {{ job.duplicates }} déjà {{ job.duplicates > 1 ? 'présents' : 'présent' }}</span>
            </ng-container>
          </p>
          <progress class="photo-upload-bar" [value]="job.done" [max]="job.total || 1" aria-label="Avancement de l'envoi"></progress>
          <div class="photo-upload-failed" *ngIf="!job.running && job.failed.length > 0" role="alert">
            <p><b>{{ job.failed.length }} à relancer</b> — {{ job.error }}</p>
            <button type="button" class="btn btn-primary" (click)="photos.retry()">Relancer</button>
          </div>
          <div *ngIf="job.rejected.length > 0">
            <p class="hint">Non envoyées :</p>
            <ul class="photo-upload-rejected">
              <li *ngFor="let r of job.rejected">{{ r.name }} — {{ r.reason }}</li>
            </ul>
          </div>
          <div class="modal-actions">
            <button type="button" class="btn" (click)="photos.closeUpload()">{{ job.running ? 'Arrêter' : 'Fermer' }}</button>
          </div>
        </ng-container>
      </ng-template>
    </div>`
})
export class PhotoUploadDialogComponent {
  protected readonly photos = inject(PhotosService);
  private readonly state = inject(AppStateService);

  files: File[] = [];
  /** Saison choisie ; par défaut celle de la date du jour, sinon la plus récente */
  private chosenSeason: number | null = null;
  eventId: number | null = null;
  caption = '';

  get seasonYear(): number | null {
    if (this.chosenSeason != null) {
      return this.chosenSeason;
    }
    const current = this.state.seasons.find((s) => s.current) ?? this.state.seasons.find((s) => s.latest);
    const known = this.photos.targets.find((t) => t.seasonYear === current?.startYear) ?? this.photos.targets[0];
    return known ? known.seasonYear : null;
  }

  get events(): PhotoTarget['events'] {
    return this.photos.targets.find((t) => t.seasonYear === this.seasonYear)?.events ?? [];
  }

  setSeason(year: number): void {
    this.chosenSeason = year;
    this.eventId = null;
  }

  pick(event: Event): void {
    this.files = Array.from((event.target as HTMLInputElement).files ?? []);
  }

  start(): void {
    const seasonYear = this.seasonYear;
    if (seasonYear != null && this.files.length > 0) {
      this.photos.upload(this.files, { seasonYear, eventId: this.eventId, caption: this.caption });
    }
  }
}
