import { IconComponent } from '../components/icon.component';
import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { AppStateService } from '../services/app-state.service';
import { AppearanceService } from '../services/appearance.service';
import { EventsService } from '../services/events.service';
import { DetailService } from '../services/detail.service';
import { DateInputComponent } from '../components/date-input.component';
import { ColorPickerComponent } from '../components/color-picker.component';
import { FavoriteStarComponent } from '../components/favorite-star.component';
import { PersonComponent } from '../components/person.component';
import { MenuOption, MenuSelectComponent, personOptions } from '../components/menu-select.component';

/**
 * Onglet Événements : activités de la saison, modifiables directement dans le tableau par le bureau
 * (EventsService : PUT /api/events/{id}), avec un filtre « sans responsable global ». Posé sur <section class="panel" app-events-tab>. Clic : fiche détaillée.
 */
@Component({
  selector: 'section[app-events-tab]',
  standalone: true,
  imports: [IconComponent, FavoriteStarComponent, PersonComponent, MenuSelectComponent, CommonModule, FormsModule, DateInputComponent, ColorPickerComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './events-tab.component.html'
})
export class EventsTabComponent {
  protected readonly state = inject(AppStateService);
  protected readonly appearance = inject(AppearanceService);
  protected readonly events = inject(EventsService);
  protected readonly detail = inject(DetailService);

  /**
   * Choix du responsable global, chacun avec l'identité de la personne du membre (mêmes tableaux tant que la liste des
   * membres ne change pas).
   */
  get globalOptions(): MenuOption[] {
    return personOptions(this.state.globalResponsibleChoices);
  }
}
