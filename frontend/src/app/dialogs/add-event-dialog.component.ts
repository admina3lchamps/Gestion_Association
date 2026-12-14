import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { PersonSelectComponent } from '../components/person-select.component';
import { FormsModule } from '@angular/forms';
import { AppStateService } from '../services/app-state.service';
import { AppearanceService } from '../services/appearance.service';
import { EventsService } from '../services/events.service';
import { IconComponent } from '../components/icon.component';
import { DateInputComponent } from '../components/date-input.component';
import { ColorPickerComponent } from '../components/color-picker.component';

/**
 * Fenêtre « Nouvel événement » (bureau, onglet Événements) : formulaire EventsService.newEvent et modèle de tâches,
 * enregistré par EventsService.submitNewEvent (POST /api/events). Posé sur <div class="modal-backdrop" app-add-event-dialog>.
 */
@Component({
  selector: 'div[app-add-event-dialog]',
  standalone: true,
  imports: [CommonModule, FormsModule, IconComponent, DateInputComponent, ColorPickerComponent, PersonSelectComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './add-event-dialog.component.html'
})
export class AddEventDialogComponent {
  protected readonly state = inject(AppStateService);
  protected readonly appearance = inject(AppearanceService);
  protected readonly events = inject(EventsService);
}
