import { IconComponent } from '../components/icon.component';
import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { AppStateService } from '../services/app-state.service';
import { MembersService } from '../services/members.service';
import { DetailService } from '../services/detail.service';
import { DashboardResponse } from '../models/planning.models';

/**
 * Onglet Présences : tableau des présences des membres et bénévoles aux événements, totaux colorés selon les seuils.
 * Posé sur <section class="panel" app-members-tab>. Listes : AppStateService (regularMembers, volunteerMembers,
 * inactiveMembers, presenceLevels) ; présences et retrait d'un participant : MembersService (PUT /api/attendances,
 * DELETE /api/members/{id}). Un membre désactivé (Administration › Comptes) est en bas, grisé, en lecture seule.
 */
import { DismissibleHintComponent } from '../components/dismissible-hint.component';
import { PersonComponent } from '../components/person.component';

@Component({
  selector: 'section[app-members-tab]',
  standalone: true,
  imports: [IconComponent, CommonModule, FormsModule, DismissibleHintComponent, PersonComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './members-tab.component.html'
})
export class MembersTabComponent {
  protected readonly state = inject(AppStateService);
  protected readonly members = inject(MembersService);
  protected readonly detail = inject(DetailService);

  /** Données de la saison (toujours chargées quand l'onglet est affiché) */
  protected get dashboard(): DashboardResponse {
    return this.state.dashboard!;
  }
}
