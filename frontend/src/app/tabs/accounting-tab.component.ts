import { AfterViewChecked, ChangeDetectionStrategy, Component, DoCheck, ElementRef, HostListener, OnDestroy, OnInit, ViewChild, inject } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { NavService } from '../services/nav.service';
import { AccountingService, EntryRow, TotalsRow } from '../services/accounting.service';
import { IconComponent } from '../components/icon.component';
import { DateInputComponent } from '../components/date-input.component';
import { RowSortDirective } from '../components/row-sort.directive';

/** Application restée en arrière-plan plus longtemps que cela : l'écran est relu au retour (un autre membre a pu saisir). */
const STALE_AFTER_MS = 60_000;

/**
 * Onglet « Comptabilité » (administrateurs ; bureau, une fois qu'ils la lui ont ouverte) : soldes des comptes, journal des
 * recettes, dépenses et mouvements, chèques et remises, bilan par événement, section Gym, bilan de l'exercice — de la
 * comptabilité affichée : la principale, ou une comptabilité à part (Gym, fête…), choisie par sa puce.
 * Posé sur <section class="panel" app-accounting-tab>, chargé à la demande (@defer) ; données et actions :
 * AccountingService, que la coquille ne connaît pas — l'écran le prévient donc lui-même de son arrivée et de son départ.
 */
@Component({
  selector: 'section[app-accounting-tab]',
  standalone: true,
  imports: [CommonModule, FormsModule, IconComponent, DateInputComponent, RowSortDirective],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './accounting-tab.component.html'
})
export class AccountingTabComponent implements OnInit, DoCheck, AfterViewChecked, OnDestroy {
  protected readonly acc = inject(AccountingService);
  protected readonly nav = inject(NavService);

  @ViewChild('exerciseSelect') private exerciseSelect?: ElementRef<HTMLSelectElement>;

  /** Smartphone : les listes de filtres du Journal sont dépliées (elles le sont toujours quand un filtre est choisi) */
  filtersOpen = false;
  private hiddenAt = 0;

  ngOnInit(): void {
    this.acc.open();
  }

  /** Compte ou « Vue comme » changés pendant que l'écran est affiché : il est relu pour le nouveau profil. */
  ngDoCheck(): void {
    this.acc.follow();
  }

  /**
   * La liste des exercices montre toujours celui qui est affiché : un choix resté sans suite (lecture en échec) y est
   * défait. Une liste ne suit pas d'elle-même un modèle resté le même.
   */
  ngAfterViewChecked(): void {
    const select = this.exerciseSelect?.nativeElement;
    const shown = this.acc.exercise?.id;
    if (select && shown != null && !this.acc.switching && select.value !== String(shown)) {
      select.value = String(shown);
    }
  }

  ngOnDestroy(): void {
    this.acc.leave();
  }

  @HostListener('document:visibilitychange')
  onVisibilityChange(): void {
    if (document.hidden) {
      this.hiddenAt = Date.now();
    } else if (this.hiddenAt && Date.now() - this.hiddenAt > STALE_AFTER_MS) {
      this.hiddenAt = 0;
      this.acc.refresh();
    }
  }

  get filtersShown(): boolean {
    return this.filtersOpen || this.acc.narrowed;
  }

  /** Replier les filtres les retire : un filtre caché n'est jamais actif. */
  toggleFilters(): void {
    if (this.filtersShown) {
      this.filtersOpen = false;
      this.acc.resetChoices();
    } else {
      this.filtersOpen = true;
    }
  }

  trackById(_: number, item: { id: number }): number {
    return item.id;
  }

  trackByRow(_: number, row: EntryRow): number {
    return row.entry.id;
  }

  trackByKey(_: number, row: TotalsRow): string {
    return row.key;
  }

  trackBySeason(_: number, group: { season: string }): string {
    return group.season;
  }

  /** Justificatif en attente : l'objet lui-même (deux fichiers peuvent porter le même nom). */
  trackByItem<T>(_: number, item: T): T {
    return item;
  }
}
