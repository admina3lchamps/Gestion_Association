import { PluralPipe } from '../components/plural.pipe';
import { IconComponent } from '../components/icon.component';
import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { PersonComponent } from '../components/person.component';
import { CommonModule } from '@angular/common';
import { AppStateService } from '../services/app-state.service';
import { AppearanceService } from '../services/appearance.service';
import { ChangeHistoryService } from '../services/change-history.service';
import { DetailService } from '../services/detail.service';
import { MultiSelectComponent } from '../components/multi-select.component';
import { KeepUnitsPipe } from '../components/keep-units.pipe';
import { HistoryRestoreComponent } from './history-restore.component';

/**
 * Onglet Historique (administrateurs) : modifications enregistrées, filtres et annulation (ChangeHistoryService :
 * GET /api/changes, POST /api/changes/{id}/undo). Posé sur <section class="panel" app-history-tab>.
 */
@Component({
  selector: 'section[app-history-tab]',
  standalone: true,
  imports: [PluralPipe, IconComponent, PersonComponent, CommonModule, MultiSelectComponent, KeepUnitsPipe, HistoryRestoreComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './history-tab.component.html'
})
export class HistoryTabComponent {
  protected readonly state = inject(AppStateService);
  protected readonly appearance = inject(AppearanceService);
  protected readonly changeHistory = inject(ChangeHistoryService);
  protected readonly detail = inject(DetailService);
}
