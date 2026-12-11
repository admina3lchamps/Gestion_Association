import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { AppStateService } from '../services/app-state.service';
import { AppearanceService } from '../services/appearance.service';
import { AdminAccountsService } from '../services/admin-accounts.service';
import { DetailService } from '../services/detail.service';
import { AdminCategoriesDialogComponent } from '../dialogs/admin-categories-dialog.component';

/**
 * Onglet Administratif : comptes en ligne et contacts (AdminAccountsService), en cartes comme les Stocks, avec
 * recherche et tri par nom ou date de mise à jour. Posé sur <section class="panel" app-admin-tab>. Clic sur une
 * carte : fiche détaillée (modification, mot de passe, suppression).
 * Filtre par catégorie (« Toutes », Contacts, Administratif, IT, Gestion association…) : puces sur ordinateur, liste
 * déroulante sur smartphone ; bureau : bouton
 * « Catégories… » qui ouvre AdminCategoriesDialogComponent.
 * Filtre « Administrateur » à choix multiple (app-multi-select, comme « Responsable » du Planning) : à côté de la
 * recherche sur ordinateur, sous la liste des catégories sur smartphone ; même filtre que la Fête patronale.
 */
import { DismissibleHintComponent } from '../components/dismissible-hint.component';
import { IconComponent } from '../components/icon.component';
import { PersonComponent } from '../components/person.component';
import { FavoriteStarComponent } from '../components/favorite-star.component';
import { MultiSelectComponent } from '../components/multi-select.component';

@Component({
  selector: 'section[app-admin-tab]',
  standalone: true,
  imports: [FavoriteStarComponent, PersonComponent, CommonModule, FormsModule, AdminCategoriesDialogComponent, DismissibleHintComponent, IconComponent, MultiSelectComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './admin-tab.component.html'
})
export class AdminTabComponent {
  protected readonly state = inject(AppStateService);
  protected readonly appearance = inject(AppearanceService);
  protected readonly admin = inject(AdminAccountsService);
  protected readonly detail = inject(DetailService);
}
