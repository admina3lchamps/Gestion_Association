import { PluralPipe } from '../components/plural.pipe';
import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { PersonComponent } from '../components/person.component';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { NavService } from '../services/nav.service';
import { AppStateService } from '../services/app-state.service';
import { AppearanceService } from '../services/appearance.service';
import { TasksService } from '../services/tasks.service';
import { AdminAccountsService } from '../services/admin-accounts.service';
import { MembersService } from '../services/members.service';
import { TodosService } from '../services/todos.service';
import { ChangeHistoryService } from '../services/change-history.service';
import { DetailPanel, DetailService } from '../services/detail.service';
import { IconComponent } from '../components/icon.component';
import { FavoriteStarComponent } from '../components/favorite-star.component';
import { DateInputComponent } from '../components/date-input.component';
import { ColorPickerComponent } from '../components/color-picker.component';
import { CommentsComponent } from '../components/comments.component';
import { TaskAttachmentsComponent } from '../components/task-attachments.component';
import { AutoGrowDirective } from '../components/auto-grow.directive';
import { AdminFieldsComponent } from './admin-fields.component';
import { KeepUnitsPipe } from '../components/keep-units.pipe';
import { CalendarPopupComponent } from '../components/calendar-popup.component';
import { PersonSelectComponent } from '../components/person-select.component';

/**
 * Fiche détaillée d'une ligne (tâche, événement, entrée administrative, « À faire », membre, modification de
 * l'historique) : tout l'état et les actions sont dans DetailService (copie modifiable, verrou d'édition, flèches
 * ‹ › et glissement, enregistrement). Posé sur <div class="modal-backdrop" app-detail-dialog> ; la classe .detail-card
 * sert aussi au glissement de fermeture (AppComponent.onCloseSwipeStart).
 */
@Component({
  selector: 'div[app-detail-dialog]',
  standalone: true,
  imports: [PluralPipe, PersonComponent, FavoriteStarComponent, CommonModule, FormsModule, IconComponent, DateInputComponent, CalendarPopupComponent, ColorPickerComponent, CommentsComponent, TaskAttachmentsComponent, AutoGrowDirective, AdminFieldsComponent,
    KeepUnitsPipe, PersonSelectComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './detail-dialog.component.html'
})
export class DetailDialogComponent {
  protected readonly state = inject(AppStateService);
  protected readonly appearance = inject(AppearanceService);
  protected readonly tasks = inject(TasksService);
  protected readonly admin = inject(AdminAccountsService);
  protected readonly members = inject(MembersService);
  protected readonly todos = inject(TodosService);
  protected readonly changeHistory = inject(ChangeHistoryService);
  protected readonly detail = inject(DetailService);
  protected readonly nav = inject(NavService);

  /** Fiche ouverte (la fenêtre n'existe que si une fiche est ouverte) */
  protected get panel(): DetailPanel {
    return this.detail.panel!;
  }
}
