import { Injectable, inject } from '@angular/core';
import { Subscription, filter, take, takeUntil, timeout } from 'rxjs';
import { FavoriteKind } from '../models/planning.models';
import { AppStateService, TabId } from './app-state.service';
import { NavService, PageId } from './nav.service';
import { DetailService } from './detail.service';
import { TodosService } from './todos.service';
import { injectNotes, injectStocks } from '../../modules';
import { PollsService } from './polls.service';
import { CrService } from './cr.service';

export interface KindDef {
  kind: FavoriteKind;
  label: string;
  icon: string;
  page?: PageId;
  sub?: string;
  tab?: TabId;
  seasonal?: boolean;
}

const KINDS: KindDef[] = [
  { kind: 'task', label: 'Tâches', icon: 'check', seasonal: true },
  { kind: 'event', label: 'Événements', icon: 'calendar', seasonal: true },
  { kind: 'todo', label: 'À faire', icon: 'list', page: 'planning', sub: 'todo', tab: 'todo' },
  { kind: 'admin', label: 'Administratif', icon: 'key', page: 'resources', sub: 'admin', tab: 'admin' },
  { kind: 'note', label: 'Notes', icon: 'edit', page: 'resources', sub: 'notes', tab: 'notes' },
  { kind: 'minutes', label: 'Comptes rendus', icon: 'note', page: 'resources', sub: 'cr', tab: 'cr', seasonal: true },
  { kind: 'stock', label: 'Stocks', icon: 'box', page: 'resources', sub: 'stocks', tab: 'stocks' },
  { kind: 'poll', label: 'Sondages', icon: 'poll', page: 'comms', sub: 'polls', tab: 'polls', seasonal: true }
];

/** Même destination depuis les favoris et la messagerie : la fiche habituelle, avec les droits du compte qui l'ouvre. */
@Injectable({ providedIn: 'root' })
export class ItemLinksService {
  private readonly state = inject(AppStateService);
  private readonly nav = inject(NavService);
  private readonly detail = inject(DetailService);
  private readonly todos = inject(TodosService);
  private readonly notes = injectNotes();
  private readonly stocks = injectStocks();
  private readonly polls = inject(PollsService);
  private readonly cr = inject(CrService);
  private waiting?: ReturnType<typeof setInterval>;
  private dashboard?: Subscription;

  visible(): KindDef[] {
    return KINDS.filter((k) => !k.page || this.nav.isVisible(k.page, k.sub!));
  }

  label(def: KindDef): string {
    return (def.tab && this.nav.labelOfTab(def.tab)) || def.label;
  }

  name(kind?: FavoriteKind | null): string {
    const def = KINDS.find((k) => k.kind === kind);
    return def ? this.label(def) : 'Lien interne';
  }

  cancel(): void {
    this.dashboard?.unsubscribe();
    clearInterval(this.waiting);
  }

  /** Sans saison précisée : favori de la saison en cours. Pour un lien reçu, null désigne un élément hors saison. */
  open(kind: FavoriteKind, id: number, seasonId?: number | null): void {
    this.cancel();
    const def = this.visible().find((k) => k.kind === kind);
    if (!def) {
      this.state.showToast('Ce lien n’est pas disponible sur cet appareil ou pour votre profil');
      return;
    }
    const findSeason = () => this.state.seasons.find((s) => seasonId == null ? s.current : s.id === seasonId);
    const season = def.seasonal ? findSeason() : undefined;
    if (seasonId != null && !season) {
      // Un autre compte a pu préparer la saison alors que la messagerie était déjà ouverte.
      this.state.loadSeasons();
      this.when(findSeason, () => this.open(kind, id, seasonId));
      return;
    }
    // Un lien reçu peut désigner une fiche créée depuis la dernière lecture du tableau de bord.
    const changed = season && season.id !== this.state.season?.id;
    const reload = seasonId !== undefined && (kind === 'task' || kind === 'event' || kind === 'admin');
    if (changed || reload) {
      const me = this.state.me;
      this.dashboard = this.state.dashboardLoaded.pipe(
        filter(() => !season || this.state.season?.id === season.id), take(1), timeout(8000), takeUntil(this.nav.changed)
      ).subscribe({
        next: () => {
          if (this.state.me === me && !this.state.accountLeft) this.show(def, id);
        },
        error: () => this.state.showToast('Impossible de charger la fiche demandée')
      });
      if (changed) this.state.selectSeason(season, seasonId === undefined);
      else this.state.loadDashboard();
    } else {
      this.show(def, id);
    }
  }

  private show(def: KindDef, id: number): void {
    switch (def.kind) {
      case 'task':
        this.when(() => this.state.dashboard?.tasks.find((t) => t.id === id), (t) => this.detail.openTaskDetail(t));
        break;
      case 'event':
        this.when(() => this.state.dashboard?.events.find((e) => e.id === id), (e) => this.detail.openEventDetail(e));
        break;
      case 'admin':
        this.when(() => this.state.dashboard?.adminAccounts.find((a) => a.id === id), (a) => this.detail.openAdminDetail(a));
        break;
      case 'todo':
        this.todos.loadTodos();
        this.when(() => !this.todos.todosLoading && this.todos.items.find((t) => t.id === id), (t) => this.detail.openTodoDetail(t));
        break;
      case 'note': {
        const notes = this.notes;
        if (!notes) break;
        this.nav.go('resources', 'notes');
        this.when(() => !notes.loading && notes.sections.flatMap((s) => s.pages).find((p) => p.id === id),
          (p) => notes.selectPage(p));
        break;
      }
      case 'stock': {
        const stocks = this.stocks;
        if (!stocks) break;
        this.nav.go('resources', 'stocks');
        this.when(() => !stocks.loading && stocks.items.find((s) => s.id === id), (s) => stocks.openEditModal(s));
        break;
      }
      case 'poll':
        this.nav.go('comms', 'polls');
        this.when(() => !this.polls.loading && this.polls.items.find((p) => p.id === id), () => this.polls.focusPoll(id));
        break;
      case 'minutes':
        this.nav.go('resources', 'cr');
        this.cr.focusCr(id);
        break;
    }
  }

  /** L'attente du chargement d'un onglet survit au composant de départ, pas au changement d'écran ou de compte. */
  private when<T>(find: () => T | false | undefined, then: (item: T) => void): void {
    const me = this.state.me;
    const screen = this.nav.currentSub;
    const started = Date.now();
    const attempt = (): boolean => {
      if (me !== this.state.me || this.state.accountLeft || screen !== this.nav.currentSub) return true;
      const item = find();
      if (item) then(item);
      else if (Date.now() - started > 8000) this.state.showToast('Élément indisponible ou supprimé');
      else return false;
      return true;
    };
    if (!attempt()) {
      const timer = setInterval(() => attempt() && clearInterval(timer), 100);
      this.waiting = timer;
    }
  }
}
