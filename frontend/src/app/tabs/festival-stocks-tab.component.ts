import { PluralPipe } from '../components/plural.pipe';
import { ChangeDetectionStrategy, Component, DoCheck, OnDestroy, inject } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TileReorderDirective } from '../components/tile-reorder.directive';
import { RowSortDirective } from '../components/row-sort.directive';
import { IconComponent } from '../components/icon.component';
import { DateInputComponent } from '../components/date-input.component';
import { StockItem } from '../models/planning.models';
import { AppStateService } from '../services/app-state.service';
import { AppearanceService } from '../services/appearance.service';
import { FestivalStocksService } from '../services/festival-stocks.service';
import { UndoService } from '../services/undo.service';
import { screenRefresh } from '../utils/screen-refresh';

/**
 * Fête patronale › Stocks : copie de l'écran Ressources › Stocks (StocksTabComponent) sur le stock de la fête
 * (FestivalStocksService). Chargé à la demande (`@defer` dans app.component.html) : il remet lui-même ses filtres à
 * zéro à chaque arrivée et relit le stock à l'actualisation de l'écran, après une annulation et au changement de compte.
 * Posé sur <section class="panel" app-festival-stocks-tab>.
 */
@Component({
  selector: 'section[app-festival-stocks-tab]',
  standalone: true,
  imports: [PluralPipe, CommonModule, FormsModule, IconComponent, DateInputComponent, TileReorderDirective, RowSortDirective],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './festival-stocks-tab.component.html'
})
export class FestivalStocksTabComponent implements DoCheck, OnDestroy {
  protected readonly state = inject(AppStateService);
  protected readonly appearance = inject(AppearanceService);
  protected readonly stocks = inject(FestivalStocksService);
  /** Compte et rôle affichés : le stock se relit quand ils changent */
  private profile?: string;

  constructor() {
    // Arrivée sur l'écran : tous les articles, recherche vide (AppComponent.resetFilters ne connaît pas cet écran)
    this.stocks.resetFilters();
    screenRefresh.pipe(takeUntilDestroyed()).subscribe(() => this.stocks.loadStocks(false));
    inject(UndoService).undone.pipe(takeUntilDestroyed()).subscribe(() => this.stocks.loadStocks(false));
  }

  ngDoCheck(): void {
    const me = this.state.me;
    const profile = me && !this.state.accountLeft
      ? JSON.stringify([me.username, me.viewAsUser, this.state.isBureau, this.state.isAdmin]) : undefined;
    if (profile === this.profile) return;
    this.profile = profile;
    if (!profile) return;
    // Autre compte ou autre vue que lors de la dernière lecture : rien ne reste de la précédente
    if (this.stocks.profile !== undefined && this.stocks.profile !== profile) this.stocks.reset();
    this.stocks.profile = profile;
    // Relu à chaque arrivée : une liste périmée ferait écraser la quantité saisie entre-temps par quelqu'un d'autre
    this.stocks.loadStocks(false);
  }

  ngOnDestroy(): void {
    this.stocks.closeModal();
    this.stocks.showCategoriesModal = false;
    this.stocks.referenceDialog = null;
  }

  get memberSuggestions(): string[] {
    return (this.state.dashboard?.memberMatrix?.rows ?? []).map((m) => m.name);
  }

  trackById(_: number, item: StockItem): number {
    return item.id;
  }

  /** Lignes des fenêtres « Catégories », « Lieux » et « Unités » : un choix est son nom. */
  trackByName(_: number, name: string): string {
    return name;
  }
}
