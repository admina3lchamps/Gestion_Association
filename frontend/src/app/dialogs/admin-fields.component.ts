import { IconComponent } from '../components/icon.component';
import { Component, Input, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { PersonSelectComponent } from '../components/person-select.component';
import { FormsModule } from '@angular/forms';
import { AppStateService } from '../services/app-state.service';
import { DetailService } from '../services/detail.service';
import { AdminAccountsService } from '../services/admin-accounts.service';
import { AutoGrowDirective } from '../components/auto-grow.directive';
import { AdminAccount } from '../models/planning.models';

/**
 * Champs d'une entrée administrative (compte en ligne ou contact), communs à la fenêtre « Nouvelle entrée » et à la fiche
 * détaillée (dont la catégorie, liste AdminAccountsService.categories). Posé sur <div class="admin-fields" app-admin-fields [entry]="…" [editable]="…">. Les champs modifient
 * directement l'objet reçu (entry).
 */
@Component({
  selector: 'div[app-admin-fields]',
  standalone: true,
  imports: [IconComponent, CommonModule, FormsModule, AutoGrowDirective, PersonSelectComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './admin-fields.component.html'
})
export class AdminFieldsComponent {
  protected readonly state = inject(AppStateService);
  protected readonly detail = inject(DetailService);
  protected readonly admin = inject(AdminAccountsService);
  /** Entrée affichée (copie modifiable) */
  @Input({ required: true }) entry!: Partial<AdminAccount>;
  /** Champs modifiables */
  @Input() editable = false;
}
