import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { FestivalAdminService } from '../services/festival-admin.service';
import { IconComponent } from '../components/icon.component';
import { FestivalAdminFieldsComponent } from './festival-admin-fields.component';

/**
 * Fenêtre « Nouvelle entrée » de l'Administratif de la fête : copie d'AddAdminDialogComponent, enregistrée par
 * FestivalAdminService.submitNew (POST /api/festival/administrative).
 * Posé sur <div class="modal-backdrop" app-festival-admin-add-dialog>, dans FestivalAdminTabComponent.
 */
@Component({
  selector: 'div[app-festival-admin-add-dialog]',
  standalone: true,
  imports: [IconComponent, FestivalAdminFieldsComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './festival-admin-add-dialog.component.html'
})
export class FestivalAdminAddDialogComponent {
  protected readonly fadmin = inject(FestivalAdminService);
}
