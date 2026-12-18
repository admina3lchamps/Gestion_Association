import { Injectable } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { PlanningApiService } from './planning-api.service';
import { AppStateService } from './app-state.service';
import { injectGym, injectStocks } from '../../modules';
import { PollsService } from './polls.service';
import { CrService } from './cr.service';
import { MultiSelectOption } from '../components/multi-select.component';
import { ChangeEntry } from '../models/planning.models';
import { CHANGE_TABS, tabOfChangeLabel } from '../utils/change-tabs';

export interface RestorePreview {
  at: string;
  token: string;
  actions: number;
  mentions: number;
  inserts: number;
  updates: number;
  deletes: number;
  tables: string[];
}

/**
 * Onglet Historique (administrateurs) : modifications enregistrées par le serveur (injecté sous le nom `changeHistory`).
 *  - liste (GET /api/changes), filtres par auteur et par onglet d'origine (filteredChanges, parcourue aussi par les
 *    flèches de la fiche) ;
 *  - annulation d'une modification (POST /api/changes/{id}/undo), forcée après confirmation en cas de conflit.
 */
@Injectable({ providedIn: 'root' })
export class ChangeHistoryService {
  private readonly stocks = injectStocks();
  private readonly gym = injectGym();

  constructor(
    private api: PlanningApiService,
    private state: AppStateService,
    private polls: PollsService,
    private cr: CrService
  ) {}

  /** Modifications enregistrées (GET /api/changes) */
  changes: ChangeEntry[] = [];
  changesLoading = false;
  /** Actualisation manuelle en cours (animation + bouton désactivé) */
  changesRefreshing = false;
  /** Lignes dépliées (détail affiché) */
  expandedChanges: { [id: number]: boolean } = {};
  /** Annulation en cours (boutons désactivés) */
  undoInProgress = false;
  restoreInProgress = false;
  private read = 0;
  /** Filtres de l'historique : auteur (nom affiché) et onglet d'origine */
  filterChangeAuthors: string[] = [];
  filterChangeTabs: string[] = [];
  changeAuthorOptions: MultiSelectOption<string>[] = [];
  changeTabOptions: MultiSelectOption<string>[] = [];
  /** Onglet d'origine de chaque modification (calculé dans indexChanges) */
  private changeTabById: { [id: number]: string } = {};
  /** Cache de filteredChanges */
  private filteredChangesCache: ChangeEntry[] = [];
  private filteredChangesKey = '';
  private filteredChangesSource?: ChangeEntry[];

  /** Affiche l'onglet Historique et relit les modifications. */
  openHistory(): void {
    this.state.activeTab = 'history';
    this.loadChanges();
  }

  /** GET /api/changes. */
  loadChanges(): void {
    const read = ++this.read;
    this.changesRefreshing = false;
    this.changesLoading = true;
    this.api.getChanges().subscribe({
      next: (changes) => {
        if (read !== this.read) return;
        this.changes = changes;
        this.changesLoading = false;
        this.indexChanges(changes);
      },
      error: (e: HttpErrorResponse) => {
        if (read !== this.read) return;
        this.changesLoading = false;
        this.state.onReadError(e);
      }
    });
  }

  /** Ne plus afficher les anciens détails, même le temps de relire l'Historique. */
  reloadAfterPurge(): void {
    this.changes = [];
    this.filteredChangesSource = undefined;
    this.filteredChangesCache = [];
    this.loadChanges();
  }

  /** Bouton « Actualiser » de l'onglet Historique : animation visible et message de confirmation. */
  refreshChanges(): void {
    if (this.changesRefreshing) {
      return;
    }
    const startedAt = Date.now();
    const read = ++this.read;
    this.changesRefreshing = true;
    this.changesLoading = true;
    this.api.getChanges().subscribe({
      next: (changes) => {
        const waitMs = Math.max(0, 350 - (Date.now() - startedAt));
        setTimeout(() => {
          if (read !== this.read) return;
          this.changes = changes;
          this.changesLoading = false;
          this.changesRefreshing = false;
          this.indexChanges(changes);
          const count = changes.length;
          this.state.showToast(count === 0
            ? 'Historique actualisé (aucune modification)'
            : `Historique actualisé (${count} modification${count > 1 ? 's' : ''})`);
        }, waitMs);
      },
      error: (e: HttpErrorResponse) => {
        if (read !== this.read) return;
        this.changesLoading = false;
        this.changesRefreshing = false;
        this.state.onReadError(e);
      }
    });
  }

  /** Calcule l'onglet d'origine de chaque modification et les choix des filtres (valeurs disparues retirées). */
  private indexChanges(changes: ChangeEntry[]): void {
    this.changeTabById = {};
    const authors = new Set<string>();
    const tabs = new Set<string>();
    for (const c of changes) {
      const tab = tabOfChangeLabel(c.label);
      this.changeTabById[c.id] = tab;
      tabs.add(tab);
      authors.add(this.changeAuthor(c));
    }
    this.changeAuthorOptions = [...authors].sort((a, b) => a.localeCompare(b, 'fr')).map((a) => ({ value: a, label: a }));
    this.changeTabOptions = CHANGE_TABS.filter((t) => tabs.has(t)).map((t) => ({ value: t, label: t }));
    this.filterChangeAuthors = this.filterChangeAuthors.filter((a) => authors.has(a));
    this.filterChangeTabs = this.filterChangeTabs.filter((t) => tabs.has(t));
  }

  /** Simple mention (suppression d'un message, purge RGPD) : aucune donnée à restaurer. */
  isNote(c: ChangeEntry): boolean {
    return !c.revertOfId && c.inserts + c.updates + c.deletes === 0;
  }

  /** Annulation possible : pas déjà annulée, pas en lecture seule, droits suffisants et aucune annulation en cours. */
  canUndo(c: ChangeEntry): boolean {
    return !c.revertedById
      && !this.isNote(c)
      && !this.state.readOnlyView
      && !this.state.readOnlyBlocked
      && (!c.requiresBureau || this.state.isBureau)
      && !this.restoreInProgress
      && !this.undoInProgress;
  }

  restore(preview: RestorePreview): void {
    if (!this.state.isAdmin || this.state.readOnlyView || this.undoInProgress || this.restoreInProgress) return;
    const me = this.state.me;
    this.restoreInProgress = true;
    this.api.restoreChanges(preview.at, preview.token).subscribe({
      next: (entry) => {
        this.restoreInProgress = false;
        if (this.state.me !== me || this.state.accountLeft) return;
        this.clearChangeFilters();
        this.reloadAfterUndo();
        this.state.showToast(`Données restaurées. Pour revenir sur cette opération, annulez l’action n°\u00a0${entry.id}.`);
      },
      error: (e: HttpErrorResponse) => {
        this.restoreInProgress = false;
        if (this.state.me !== me || this.state.accountLeft) return;
        this.state.showToast(this.state.serverMessage(e) || 'Restauration non confirmée. Vérifiez les dernières actions avant de réessayer.');
        this.loadChanges();
      }
    });
  }

  private reloadAfterUndo(): void {
    this.state.loadSeasons();
    this.state.loadDashboard();
    this.cr.loadPinned();
    if (this.stocks?.loaded) this.stocks.loadStocks(false);
    if (this.polls.loaded) this.polls.loadPolls(false);
    if (this.gym?.loaded) this.gym.load();
    this.loadChanges();
  }

  /** POST /api/changes/{id}/undo après confirmation ; en cas de conflit (409), propose de forcer l'annulation. */
  undo(c: ChangeEntry, force = false): void {
    if (!force && !window.confirm(`Annuler cette modification ?\n\n« ${c.label} »\npar ${c.displayName || c.username}`)) {
      return;
    }
    this.undoInProgress = true;
    this.api.undoChange(c.id, force).subscribe({
      next: () => {
        this.undoInProgress = false;
        this.state.showToast('Modification annulée');
        this.reloadAfterUndo();
      },
      error: (e: HttpErrorResponse) => {
        this.undoInProgress = false;
        const conflicts: string[] = e.error?.conflicts ?? [];
        if (e.status === 409 && conflicts.length > 0) {
          const list = conflicts.slice(0, 10).map((x) => '• ' + x).join('\n');
          if (window.confirm(`${e.error.message}\n\nÉtat actuel qui serait écrasé :\n${list}\n\nForcer l'annulation ?`)) {
            this.undo(c, true);
          }
          return;
        }
        this.state.onWriteError(e);
        this.loadChanges();
      }
    });
  }

  /** Déplie ou replie le détail d'une modification. */
  toggleChangeDetails(id: number): void {
    this.expandedChanges[id] = !this.expandedChanges[id];
  }

  /** Auteur affiché d'une modification. */
  changeAuthor(c: ChangeEntry): string {
    return c.displayName || c.username;
  }

  /** Onglet d'origine d'une modification (voir utils/change-tabs.ts). */
  changeTab(c: ChangeEntry): string {
    return this.changeTabById[c.id] ?? 'Autre';
  }

  /** Au moins un filtre de l'historique actif. */
  get hasChangeFilters(): boolean {
    return this.filterChangeAuthors.length > 0 || this.filterChangeTabs.length > 0;
  }

  /** Efface les filtres de l'historique. */
  clearChangeFilters(): void {
    this.filterChangeAuthors = [];
    this.filterChangeTabs = [];
  }

  /** Modifications après filtres (tableau mis en cache pour *ngFor). */
  get filteredChanges(): ChangeEntry[] {
    const key = this.filterChangeAuthors.join('\n') + '|' + this.filterChangeTabs.join(',');
    if (this.filteredChangesSource !== this.changes || this.filteredChangesKey !== key) {
      this.filteredChangesSource = this.changes;
      this.filteredChangesKey = key;
      this.filteredChangesCache = this.changes.filter((c) =>
        (this.filterChangeAuthors.length === 0 || this.filterChangeAuthors.includes(this.changeAuthor(c)))
        && (this.filterChangeTabs.length === 0 || this.filterChangeTabs.includes(this.changeTab(c))));
    }
    return this.filteredChangesCache;
  }
}
