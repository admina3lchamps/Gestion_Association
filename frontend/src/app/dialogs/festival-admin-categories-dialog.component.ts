import { PluralPipe } from '../components/plural.pipe';
import { RowSortDirective } from '../components/row-sort.directive';
import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { FestivalAdminService } from '../services/festival-admin.service';
import { IconComponent } from '../components/icon.component';

/**
 * Fenêtre « Catégories » de l'Administratif de la fête (bureau) : copie d'AdminCategoriesDialogComponent — ajout,
 * renommage (en quittant le champ ou par Entrée), ordre (poignée : RowSortDirective) et suppression d'une catégorie
 * vide. Posé sur <div class="modal-backdrop" app-festival-admin-categories-dialog>, dans FestivalAdminTabComponent.
 */
@Component({
  selector: 'div[app-festival-admin-categories-dialog]',
  standalone: true,
  imports: [PluralPipe, CommonModule, FormsModule, IconComponent, RowSortDirective],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './festival-admin-categories-dialog.component.html'
})
export class FestivalAdminCategoriesDialogComponent {
  protected readonly fadmin = inject(FestivalAdminService);
  /** Lignes conservées au rechargement des catégories (le champ en cours de saisie n'est pas recréé) */
  protected readonly trackById = (_: number, c: { id: number }) => c.id;
  /** Nom d'une catégorie d'après son identifiant (annonce de sa nouvelle place). */
  protected readonly categoryLabel = (id: string): string => this.fadmin.categories.find((c) => String(c.id) === id)?.name ?? '';
}
