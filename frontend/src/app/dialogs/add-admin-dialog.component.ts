import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { AdminAccountsService } from '../services/admin-accounts.service';
import { IconComponent } from '../components/icon.component';
import { AdminFieldsComponent } from './admin-fields.component';

/**
 * Fenêtre « Nouvelle entrée administrative » (onglet Administratif) : champs AdminFieldsComponent, enregistrés par
 * AdminAccountsService.submitNewAdmin (POST /api/admin-accounts). Posé sur <div class="modal-backdrop" app-add-admin-dialog>.
 */
@Component({
  selector: 'div[app-add-admin-dialog]',
  standalone: true,
  imports: [IconComponent, AdminFieldsComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './add-admin-dialog.component.html'
})
export class AddAdminDialogComponent {
  protected readonly admin = inject(AdminAccountsService);
}
