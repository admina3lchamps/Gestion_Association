import { IconComponent } from '../components/icon.component';
import { Component, Input, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { PersonSelectComponent } from '../components/person-select.component';
import { FormsModule } from '@angular/forms';
import { AppStateService } from '../services/app-state.service';
import { FestivalAdminService } from '../services/festival-admin.service';
import { AutoGrowDirective } from '../components/auto-grow.directive';
import { FestivalAdminEntry } from '../models/planning.models';

/**
 * Champs d'une fiche de l'Administratif de la fête : copie d'AdminFieldsComponent, avec un « Commentaire » simple
 * (champ `comment`, toujours modifiable dans la fiche) à la place des commentaires. Communs à la fenêtre « Nouvelle
 * entrée » et à la fiche ; les champs modifient directement l'objet reçu (entry).
 * Posé sur <div class="admin-fields" app-festival-admin-fields [entry]="…" [editable]="…">.
 */
@Component({
  selector: 'div[app-festival-admin-fields]',
  standalone: true,
  imports: [IconComponent, CommonModule, FormsModule, AutoGrowDirective, PersonSelectComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './festival-admin-fields.component.html'
})
export class FestivalAdminFieldsComponent {
  protected readonly state = inject(AppStateService);
  protected readonly fadmin = inject(FestivalAdminService);
  /** Fiche affichée (copie modifiable) */
  @Input({ required: true }) entry!: Partial<FestivalAdminEntry>;
  /** Champs modifiables */
  @Input() editable = false;
  /** Longueur maximale du commentaire (contrôlée aussi par le serveur) */
  protected readonly maxComment = 2000;
  protected readonly trackById = (_: number, c: { id: number }) => c.id;
}
