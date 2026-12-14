import { ChangeDetectionStrategy, Component, EventEmitter, Input, Output } from '@angular/core';
import { DatePipe } from '@angular/common';
import { IconComponent } from '../components/icon.component';
import { PinnedCr } from '../models/planning.models';

let nextId = 0;

/**
 * Accueil : bandeau du compte rendu épinglé par le bureau (CrService.pinnedBanner), sous le message épinglé du bureau,
 * pour tous. « Lire le compte rendu » ouvre le document comme depuis la liste (sortie `read` : CrService.openPinned) ;
 * ✕ le masque pour soi (sortie `dismiss` : CrService.dismissPinned), jusqu'à ce qu'il soit épinglé de nouveau. Même
 * présentation que le message épinglé (classes `pinned`, `pin-…` de redesign.css). Posé sur
 * `<section app-home-pinned-cr [cr]="…" (read)="…" (dismiss)="…">`.
 */
@Component({
  selector: 'section[app-home-pinned-cr]',
  standalone: true,
  imports: [IconComponent, DatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  host: {
    class: 'card pinned pinned-cr',
    '[attr.aria-labelledby]': 'kickerId + " " + titleId'
  },
  template: `<span class="pin-ico" aria-hidden="true"><app-icon name="pin"></app-icon></span>
<div class="pin-text">
  <p class="pin-kicker" [id]="kickerId">Compte rendu à lire</p>
  <h3 class="pin-title" [id]="titleId">{{ cr.title }}</h3>
  @if (cr.meetingDate) {
    <p class="pin-sub">réunion du {{ cr.meetingDate | date:'EEEE d MMMM y' }}</p>
  }
  <button type="button" class="btn btn-primary pin-read" (click)="read.emit()">Lire le compte rendu</button>
</div>
<button type="button" class="icon-btn pin-close" (click)="dismiss.emit()" title="Masquer ce compte rendu" aria-label="Masquer ce compte rendu"><app-icon class="sm" name="x"></app-icon></button>`
})
export class HomePinnedCrComponent {
  @Input({ required: true }) cr!: PinnedCr;
  /** « Lire le compte rendu » */
  @Output() readonly read = new EventEmitter<void>();
  /** ✕ : masquer le bandeau pour soi */
  @Output() readonly dismiss = new EventEmitter<void>();

  protected readonly kickerId = `pin-cr-kicker-${++nextId}`;
  protected readonly titleId = `pin-cr-title-${nextId}`;
}
