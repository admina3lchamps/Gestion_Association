import { Component, ElementRef, HostBinding, HostListener, inject, ChangeDetectionStrategy } from '@angular/core';
import { PersonComponent } from '../components/person.component';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { PhotosService } from '../services/photos.service';
import { IconComponent } from '../components/icon.component';
import { Photo, PhotoComment, PhotoTarget } from '../models/planning.models';

/**
 * Visionneuse de la galerie photos : photo en grand (ou lecteur d'une vidéo), favori, précédente / suivante (flèches du clavier, balayage sur téléphone),
 * plein écran (clic sur la photo ; précédente / suivante y restent), diaporama, téléchargement de l'original, réactions, commentaires, fiche modifiable (déposant ou bureau), suppression. Posé sur <div class="modal-backdrop photo-viewer" app-photo-viewer>.
 */
@Component({
  selector: 'div[app-photo-viewer]',
  host: { class: 'modal-backdrop photo-viewer', '(click)': 'photos.close()' },
  standalone: true,
  imports: [PersonComponent, CommonModule, FormsModule, IconComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './photo-viewer.component.html'
})
export class PhotoViewerComponent {
  protected readonly photos = inject(PhotosService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private touch?: { x: number; y: number };

  /** Plein écran : un niveau de « retour » de plus pour la coquille (retour du téléphone, Échap). */
  @HostBinding('attr.data-back-depth') get backDepth(): number | null {
    return this.photos.fullscreen ? 1 : null;
  }

  /** Fiche en cours de modification ; `eventKey` : identifiant de l'activité, '' pour « Autre », 'keep' pour l'album actuel */
  edit: { caption: string; seasonYear: number; eventKey: string; takenAt: string } | null = null;
  /** Libellé de l'album actuel quand son activité n'existe plus (proposé tant que la saison ne change pas) */
  keepOption = '';

  get editEvents(): PhotoTarget['events'] {
    return this.photos.targets.find((t) => t.seasonYear === this.edit?.seasonYear)?.events ?? [];
  }

  startEdit(p: Photo): void {
    this.photos.stopSlideshow();
    this.photos.loadTargets();
    const orphan = p.eventId == null && p.album !== 'Autre';
    this.keepOption = orphan ? p.album : '';
    this.edit = { caption: p.caption, seasonYear: p.seasonYear, eventKey: orphan ? 'keep' : p.eventId == null ? '' : String(p.eventId),
      takenAt: p.takenAt.slice(0, 16) };
  }

  setEditSeason(year: number): void {
    if (this.edit) {
      this.edit = { ...this.edit, seasonYear: year, eventKey: '' };
      this.keepOption = '';
    }
  }

  saveEdit(p: Photo): void {
    const e = this.edit;
    if (!e || !e.takenAt) {
      return;
    }
    if (e.eventKey === 'keep' && e.caption.trim() === p.caption && e.takenAt === p.takenAt.slice(0, 16)) {
      this.edit = null;
      return;
    }
    const takenAt = e.takenAt.length === 16 ? `${e.takenAt}:00` : e.takenAt;
    // « keep » : le serveur garde l'album d'une activité supprimée ; « Autre » le quitte
    const eventId = e.eventKey === 'keep' || e.eventKey === '' ? null : Number(e.eventKey);
    this.photos.saveInfo(p, { caption: e.caption, seasonYear: e.seasonYear, eventId, takenAt, keepAlbum: e.eventKey === 'keep' },
      () => (this.edit = null));
  }

  trackComment(_: number, c: PhotoComment): number {
    return c.id;
  }

  /** « 12 mai 2027 à 14:05 » */
  when(iso: string): string {
    const d = new Date(iso);
    return Number.isNaN(d.getTime()) ? '' : d.toLocaleDateString('fr-FR', { day: 'numeric', month: 'long', year: 'numeric' })
      + ' à ' + d.toLocaleTimeString('fr-FR', { hour: '2-digit', minute: '2-digit' });
  }

  /** Flèches gauche / droite, sauf pendant une saisie ou quand une autre fenêtre est ouverte par-dessus. */
  @HostListener('document:keydown', ['$event'])
  onKey(event: KeyboardEvent): void {
    if (event.key !== 'ArrowLeft' && event.key !== 'ArrowRight') {
      return;
    }
    const target = event.target as HTMLElement | null;
    const typing = !!target && /^(INPUT|TEXTAREA|SELECT)$/.test(target.tagName);
    const overlays = document.querySelectorAll('.modal-backdrop');
    if (typing || overlays[overlays.length - 1] !== this.host.nativeElement) {
      return;
    }
    event.preventDefault();
    this.step(event.key === 'ArrowLeft' ? -1 : 1);
  }

  /** Changement de photo demandé par la personne : le diaporama s'arrête. */
  step(direction: -1 | 1): void {
    this.photos.stopSlideshow();
    this.edit = null;
    if (direction < 0) {
      this.photos.previous();
    } else {
      this.photos.next();
    }
  }

  onTouchStart(event: TouchEvent): void {
    // Sur une vidéo, le doigt sert à ses commandes (barre d'avancement) : pas de changement de photo par balayage
    const onVideo = (event.target as HTMLElement | null)?.tagName === 'VIDEO';
    this.touch = event.touches.length === 1 && !onVideo ? { x: event.touches[0].clientX, y: event.touches[0].clientY } : undefined;
  }

  onTouchEnd(event: TouchEvent): void {
    const start = this.touch;
    this.touch = undefined;
    const end = event.changedTouches[0];
    if (!start || !end) {
      return;
    }
    const dx = end.clientX - start.x;
    const dy = end.clientY - start.y;
    if (Math.abs(dx) > 50 && Math.abs(dx) > Math.abs(dy) * 1.5) {
      this.step(dx > 0 ? -1 : 1);
    }
  }
}
