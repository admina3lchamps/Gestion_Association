import { PluralPipe } from '../components/plural.pipe';
import { TileReorderDirective } from '../components/tile-reorder.directive';
import { RowSortDirective } from '../components/row-sort.directive';
import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { AppStateService } from '../services/app-state.service';
import { AppearanceService } from '../services/appearance.service';
import { StocksService } from '../services/stocks.service';
import { IconComponent } from '../components/icon.component';
import { FavoriteStarComponent } from '../components/favorite-star.component';
import { DateInputComponent } from '../components/date-input.component';
import { StockItem } from '../models/planning.models';

/**
 * Onglet « Stocks » : inventaire simple (quantités − / +, alertes « à racheter », lieu de rangement et prêts).
 * Posé sur <section class="panel" app-stocks-tab>.
 */
@Component({
  selector: 'section[app-stocks-tab]',
  host: { class: 'panel' },
  standalone: true,
  imports: [PluralPipe, FavoriteStarComponent, CommonModule, FormsModule, IconComponent, DateInputComponent, TileReorderDirective, RowSortDirective],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './stocks-tab.component.html'
})
export class StocksTabComponent {
  protected readonly state = inject(AppStateService);
  protected readonly appearance = inject(AppearanceService);
  protected readonly stocks = inject(StocksService);

  get memberSuggestions(): string[] {
    return (this.state.dashboard?.memberMatrix?.rows ?? []).map((m) => m.name);
  }

  trackById(_: number, item: StockItem): number {
    return item.id;
  }

  /** Lignes de la fenêtre « Catégories » : une catégorie est son nom. */
  trackByName(_: number, name: string): string {
    return name;
  }
}
