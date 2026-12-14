import { Component, inject, ChangeDetectionStrategy, OnDestroy } from '@angular/core';
import { PersonComponent } from '../components/person.component';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { AppStateService } from '../services/app-state.service';
import { AppearanceService } from '../services/appearance.service';
import { CrService } from '../services/cr.service';
import { DateInputComponent } from '../components/date-input.component';
import { FavoriteStarComponent } from '../components/favorite-star.component';
import { IconComponent } from '../components/icon.component';

/**
 * Onglet CR : liens vers les comptes rendus (CrService : GET /api/cr-links), ouverts dans un nouvel onglet ;
 * modification et suppression par le bureau. Posé sur <section class="panel" app-cr-tab>.
 */
@Component({
  selector: 'section[app-cr-tab]',
  standalone: true,
  imports: [PersonComponent, FavoriteStarComponent, IconComponent, CommonModule, FormsModule, DateInputComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './cr-tab.component.html'
})
export class CrTabComponent implements OnDestroy {
  protected readonly state = inject(AppStateService);
  protected readonly appearance = inject(AppearanceService);
  protected readonly cr = inject(CrService);

  /** Quitter l'écran efface la mise en évidence d'un lien direct (?ouvrir=cr&id=) et rend la saison d'avant. */
  ngOnDestroy(): void {
    this.cr.leave();
  }
}
