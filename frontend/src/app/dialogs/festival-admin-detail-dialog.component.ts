import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { AppStateService } from '../services/app-state.service';
import { AppearanceService } from '../services/appearance.service';
import { FestivalAdminService } from '../services/festival-admin.service';
import { FestivalAdminEntry } from '../models/planning.models';
import { IconComponent } from '../components/icon.component';
import { PersonComponent } from '../components/person.component';
import { FestivalAdminFieldsComponent } from './festival-admin-fields.component';

/**
 * Fiche d'une entrée de l'Administratif de la fête : copie de la partie « Entrée administrative » de
 * DetailDialogComponent (flèches ‹ › et glissement, bandeau du verrou, propriétaire, Supprimer / Annuler /
 * Enregistrer), sans étoile ni fil de commentaires. L'état et les actions sont dans FestivalAdminService.
 * Posé sur <div class="modal-backdrop" app-festival-admin-detail-dialog>, dans FestivalAdminTabComponent.
 */
@Component({
  selector: 'div[app-festival-admin-detail-dialog]',
  standalone: true,
  imports: [CommonModule, FormsModule, IconComponent, PersonComponent, FestivalAdminFieldsComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './festival-admin-detail-dialog.component.html'
})
export class FestivalAdminDetailDialogComponent {
  protected readonly state = inject(AppStateService);
  protected readonly appearance = inject(AppearanceService);
  protected readonly fadmin = inject(FestivalAdminService);

  /** Fiche ouverte (la fenêtre n'existe que si une fiche est ouverte) */
  protected get panel(): FestivalAdminEntry {
    return this.fadmin.panel!;
  }
}
