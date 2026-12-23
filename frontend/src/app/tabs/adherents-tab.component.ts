import { IconComponent } from '../components/icon.component';
import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { AppStateService } from '../services/app-state.service';
import { AppearanceService } from '../services/appearance.service';
import { AdherentsService } from '../services/adherents.service';
import { PersonComponent } from '../components/person.component';

/**
 * Onglet Adhérents : adhérents de la saison et cotisations (AdherentsService : GET /api/adherents, cotisation
 * PUT /api/adherents/{id}/fee, export / import CSV). Posé sur <section class="panel" app-adherents-tab>.
 * Clic sur une ligne : fiche de l'adhérent (AdherentDialogComponent).
 */
@Component({
  selector: 'section[app-adherents-tab]',
  standalone: true,
  imports: [IconComponent, CommonModule, FormsModule, PersonComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './adherents-tab.component.html'
})
export class AdherentsTabComponent {
  protected readonly state = inject(AppStateService);
  protected readonly appearance = inject(AppearanceService);
  protected readonly adherents = inject(AdherentsService);
}
