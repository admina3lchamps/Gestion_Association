import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { AppStateService } from '../services/app-state.service';
import { AppearanceService } from '../services/appearance.service';
import { AdherentsService } from '../services/adherents.service';
import { DetailService } from '../services/detail.service';
import { IconComponent } from '../components/icon.component';
import { AutoGrowDirective } from '../components/auto-grow.directive';
import { Adherent } from '../models/planning.models';

/**
 * Fiche d'un adhérent (onglet Adhérents) : copie modifiable AdherentsService.adherentDraft, verrou d'édition,
 * flèches ‹ › et glissement (adhérent précédent / suivant), enregistrement et suppression (POST/PUT/DELETE
 * /api/adherents). Posé sur <div class="modal-backdrop" app-adherent-dialog>.
 */
@Component({
  selector: 'div[app-adherent-dialog]',
  standalone: true,
  imports: [CommonModule, FormsModule, IconComponent, AutoGrowDirective],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './adherent-dialog.component.html'
})
export class AdherentDialogComponent {
  protected readonly state = inject(AppStateService);
  protected readonly appearance = inject(AppearanceService);
  protected readonly adherents = inject(AdherentsService);
  protected readonly detail = inject(DetailService);

  protected readonly trackByPerson = (_: number, o: { personId: number }): number => o.personId;

  /** Fiche ouverte (la fenêtre n'existe que si une fiche est ouverte) */
  protected get d(): Adherent {
    return this.adherents.adherentDraft!;
  }
}
