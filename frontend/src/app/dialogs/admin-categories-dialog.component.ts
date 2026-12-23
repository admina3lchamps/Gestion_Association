import { PluralPipe } from '../components/plural.pipe';
import { RowSortDirective } from '../components/row-sort.directive';
import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { AdminAccountsService } from '../services/admin-accounts.service';
import { NavService } from '../services/nav.service';
import { IconComponent } from '../components/icon.component';

/**
 * Fenêtre « Catégories » de l'onglet Administratif (bureau) : ajout, renommage (validé en quittant le champ ou par
 * Entrée), ordre (poignée à glisser ou flèches : RowSortDirective) et suppression d'une catégorie vide. Les appels au
 * serveur sont dans AdminAccountsService.
 * Posé sur <div class="modal-backdrop" app-admin-categories-dialog>, dans AdminTabComponent.
 */
@Component({
  selector: 'div[app-admin-categories-dialog]',
  standalone: true,
  imports: [PluralPipe, CommonModule, FormsModule, IconComponent, RowSortDirective],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './admin-categories-dialog.component.html'
})
export class AdminCategoriesDialogComponent {
  protected readonly admin = inject(AdminAccountsService);
  protected readonly nav = inject(NavService);
  /** Lignes conservées au rechargement des catégories (le champ en cours de saisie n'est pas recréé) */
  protected readonly trackById = (_: number, c: { id: number }) => c.id;
  /** Nom d'une catégorie d'après son identifiant (annonce de sa nouvelle place). */
  protected readonly categoryLabel = (id: string): string => this.admin.categories.find((c) => String(c.id) === id)?.name ?? '';
}
