import { Injectable } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { PlanningApiService } from './planning-api.service';
import { AppStateService } from './app-state.service';
import { AppearanceService } from './appearance.service';
import { FestivalAdminCategory, FestivalAdminEntry, OwnerOption } from '../models/planning.models';
import { LatestWrite } from '../utils/latest-write';
import { AdministratorFilter } from '../utils/administrator-filter';
import { MultiSelectOption } from '../components/multi-select.component';

/**
 * Fête patronale › Administratif : copie d'AdminAccountsService (Ressources › Administratif) et de la partie
 * « Administratif » de DetailService, branchée sur `/api/festival/administrative` (injecté sous le nom `fadmin`).
 *  - liste lue par l'écran (pas dans le tableau de bord), triée par nom ou date de mise à jour, recherche, catégories
 *    propres à la fête (puces sur ordinateur, liste sur smartphone ; bureau : fenêtre « Catégories… ») ;
 *  - « Nouvelle entrée » ouverte aux membres (la personne devient propriétaire) ;
 *  - fiche (FestivalAdminDetailDialogComponent) : flèches ‹ › et glissement, verrou d'édition `festival_admin`,
 *    enregistrement (propriétaire, bureau, administrateurs : `editable` calculé par le serveur), suppression (bureau),
 *    propriétaire changé par les administrateurs, mot de passe transmis au bureau et aux administrateurs seulement ;
 *  - un champ « Commentaire » simple (`comment`) au lieu des commentaires ; pas d'étoile de favori ;
 *  - filtre « Administrateur » à choix multiple, le même que Ressources › Administratif (utils/administrator-filter.ts) :
 *    combiné à la catégorie et à la recherche ; il compte dans les compteurs des catégories affichés à l'écran
 *    (shownCategoryCount, shownTotal), pas dans ceux de la fenêtre « Catégories… » (categoryCount).
 * Chargé à la demande avec l'écran de la fête.
 */
@Injectable({ providedIn: 'root' })
export class FestivalAdminService {
  constructor(
    private api: PlanningApiService,
    private state: AppStateService,
    private appearance: AppearanceService
  ) {
    // Une autre personne a fini d'éditer une fiche : la liste est relue (comme le tableau de bord pour l'Administratif)
    this.state.locksReleased.subscribe(() => {
      if (this.active && this.loaded && !this.panel) this.load();
    });
    // Fermeture de l'onglet : le verrou de la fiche ouverte est libéré (sinon il expire après 90 s)
    window.addEventListener('pagehide', () => this.releaseLockOnExit());
  }

  /** Écran de l'Administratif de la fête affiché (posé et retiré par FestivalAdminTabComponent) */
  active = false;
  /**
   * Génération de l'état : `reset()` (sortie de l'écran, changement de compte ou de vue) la change ; la suite d'une
   * lecture ou d'une écriture lancée sous une autre génération est ignorée — elle ne remet rien en mémoire (mots de
   * passe compris) et ne relance aucune lecture.
   */
  private generation = 0;

  /** La génération dans laquelle une demande a été lancée est toujours celle de l'écran. */
  private current(generation: number): boolean {
    return generation === this.generation;
  }

  /** Fiches de la fête, telles que le serveur les rend */
  entries: FestivalAdminEntry[] = [];
  loaded = false;
  loading = false;
  failed = false;
  /** Compte et rôle pour lesquels la liste a été lue (FestivalAdminTabComponent) */
  profile?: string;
  private entriesRequest = 0;

  /** Catégories, dans l'ordre choisi par le bureau */
  categories: FestivalAdminCategory[] = [];
  /** Catégorie affichée : identifiant, ou null pour « Toutes » */
  selectedCategoryId: number | null = null;
  showCategoriesModal = false;
  newCategoryName = '';
  private categoriesRequest = 0;
  private countsCache: { [id: number]: number } = {};
  private countsCacheSource?: FestivalAdminEntry[];
  /** Filtre « Administrateur » (aucune case cochée : toutes les fiches) */
  readonly administratorFilter = new AdministratorFilter();
  private categoryIdsOf?: FestivalAdminCategory[];
  private cachedCategoryIds: string[] = [];

  /** Fenêtre « Nouvelle entrée » */
  newEntry: Partial<FestivalAdminEntry> = FestivalAdminService.emptyEntry();
  showAddModal = false;
  newEntrySaving = false;
  /** Administrateurs : propriétaires possibles d'une fiche */
  ownerOptions: OwnerOption[] = [];

  /** Tri par nom (par défaut) ou par date de mise à jour */
  sort: { key: 'name' | 'updatedAt'; dir: 'asc' | 'desc' } = { key: 'name', dir: 'asc' };
  /** Recherche (nom, interlocuteur, coordonnées, site, identifiant, référent) */
  searchQuery = '';
  private sortCache: FestivalAdminEntry[] = [];
  private sortCacheKey = '';
  private sortCacheSource?: FestivalAdminEntry[];

  private static emptyEntry(): Partial<FestivalAdminEntry> {
    return { name: '', contactPerson: '', email: '', phone: '', website: '', identifier: '', password: '', administrator: '',
      administratorPersonId: null, comment: '' };
  }

  // ===== Lecture =====

  /** Changement de compte ou de vue : rien ne reste de la liste ni des fenêtres du compte précédent. */
  reset(): void {
    this.generation++;
    this.closeDetail();
    this.passwordVisible = false;
    this.newEntry = FestivalAdminService.emptyEntry();
    this.newCategoryName = '';
    this.entriesRequest++;
    this.categoriesRequest++;
    this.entries = [];
    this.categories = [];
    this.ownerOptions = [];
    this.loaded = this.loading = this.failed = false;
    this.showAddModal = this.showCategoriesModal = false;
    this.newEntrySaving = false;
  }

  /** GET /api/festival/administrative et ses catégories ; seule la réponse de la dernière lecture s'applique. */
  load(): void {
    const request = ++this.entriesRequest;
    const generation = this.generation;
    this.loading = true;
    this.api.getFestivalAdminEntries().subscribe({
      next: (list) => {
        if (request !== this.entriesRequest || !this.current(generation)) return;
        this.entries = list ?? [];
        this.loaded = true;
        this.loading = false;
        this.failed = false;
      },
      error: (e: HttpErrorResponse) => {
        if (request !== this.entriesRequest || !this.current(generation)) return;
        this.loading = false;
        this.failed = !this.loaded;
        this.state.onReadError(e);
      }
    });
    this.loadCategories();
  }

  /** Catégories ; catégorie choisie supprimée entre-temps : retour à « Toutes ». */
  loadCategories(): void {
    const request = ++this.categoriesRequest;
    const generation = this.generation;
    this.api.getFestivalAdminCategories().subscribe({
      next: (list) => {
        // Pas pendant l'enregistrement d'un ordre : sa réponse rendra la liste
        if (request !== this.categoriesRequest || !this.current(generation) || this.categoryOrder.pending) return;
        this.categories = list ?? [];
        if (this.selectedCategoryId !== null && !this.categories.some((c) => c.id === this.selectedCategoryId)) {
          this.selectCategory(null);
        }
      },
      error: () => undefined
    });
  }

  /** Arrivée sur l'écran : toutes les catégories et tous les administrateurs, recherche vide, tri par nom. */
  resetFilters(): void {
    this.selectedCategoryId = null;
    this.administratorFilter.clear();
    this.searchQuery = '';
    this.sort = { key: 'name', dir: 'asc' };
  }

  // ===== Catégories =====

  selectCategory(id: number | null): void {
    this.selectedCategoryId = id;
  }

  /** Catégorie des nouvelles fiches depuis « Toutes » : « Administratif », sinon la première. */
  defaultCategoryId(): number | null {
    const byName = this.categories.find((c) => c.name.toLowerCase() === 'administratif');
    return (byName ?? this.categories[0])?.id ?? null;
  }

  /** Nombre de fiches de chaque catégorie, d'après la liste affichée. */
  get categoryCounts(): { [id: number]: number } {
    if (this.countsCacheSource !== this.entries) {
      const counts: { [id: number]: number } = {};
      for (const a of this.entries) {
        if (a.categoryId != null) {
          counts[a.categoryId] = (counts[a.categoryId] ?? 0) + 1;
        }
      }
      this.countsCache = counts;
      this.countsCacheSource = this.entries;
    }
    return this.countsCache;
  }

  categoryCount(id: number): number {
    return this.categoryCounts[id] ?? 0;
  }

  /** Choix du filtre « Administrateur » (tableau gardé tant que les fiches ne changent pas). */
  get administratorOptions(): MultiSelectOption<string>[] {
    return this.administratorFilter.options(this.entries);
  }

  /** Puces et liste des catégories : nombre de fiches de la catégorie qui passent le filtre « Administrateur ». */
  shownCategoryCount(id: number): number {
    return this.administratorFilter.counts(this.entries).byCategory[id] ?? 0;
  }

  /** « Toutes » : nombre de fiches qui passent le filtre « Administrateur ». */
  get shownTotal(): number {
    return this.administratorFilter.counts(this.entries).total;
  }

  categoryIcon(c: FestivalAdminCategory): string {
    switch (c.name.toLowerCase()) {
      case 'contacts': return 'user';
      case 'it': case 'informatique': return 'settings';
      case 'gestion association': return 'chart';
      default: return 'admin';
    }
  }

  categoryName(id: number | null | undefined): string {
    return this.categories.find((c) => c.id === id)?.name ?? '';
  }

  /** Identifiants des catégories dans l'ordre affiché (lignes à glisser ; tableau gardé). */
  get categoryIds(): string[] {
    if (this.categoryIdsOf !== this.categories) {
      this.categoryIdsOf = this.categories;
      this.cachedCategoryIds = this.categories.map((c) => String(c.id));
    }
    return this.cachedCategoryIds;
  }

  /** POST …/categories (bureau). */
  addCategory(): void {
    const name = this.newCategoryName.trim();
    if (!name) return;
    const generation = this.generation;
    this.api.createFestivalAdminCategory(name).subscribe({
      error: (e: HttpErrorResponse) => this.state.onWriteError(e),
      next: () => {
        if (!this.current(generation)) return;
        this.newCategoryName = '';
        this.loadCategories();
        this.state.showToast('Catégorie ajoutée');
      }
    });
  }

  /** PUT …/categories/{id} : renommage (bureau) ; nom vide ou inchangé : le champ réaffiche le nom enregistré. */
  renameCategory(c: FestivalAdminCategory, input: HTMLInputElement): void {
    const trimmed = input.value.trim();
    if (!trimmed || trimmed === c.name) {
      input.value = c.name;
      return;
    }
    const generation = this.generation;
    this.api.updateFestivalAdminCategory(c.id, { name: trimmed }).subscribe({
      error: (e: HttpErrorResponse) => {
        input.value = c.name;
        this.state.onWriteError(e);
      },
      next: () => {
        if (!this.current(generation)) return;
        this.load();
        this.state.showToast('Catégorie renommée');
      }
    });
  }

  /** Glisser-déposer d'une catégorie : nouvel ordre affiché aussitôt, enregistré pour tous en une seule action. */
  reorderCategories(order: string[]): void {
    const byId = new Map(this.categories.map((c) => [String(c.id), c]));
    const categories = order.map((id) => byId.get(id)).filter((c): c is FestivalAdminCategory => !!c);
    if (categories.length !== this.categories.length) {
      return;
    }
    this.categories = categories;
    this.categoriesRequest++;
    this.orderGeneration = this.generation;
    this.categoryOrder.push(categories.map((c) => c.id));
  }

  /** Un enregistrement d'ordre à la fois ; flèche tenue enfoncée : seul le dernier ordre demandé part ensuite. */
  private orderGeneration = 0;
  private readonly categoryOrder = new LatestWrite<number[], FestivalAdminCategory[]>(
    (ids) => this.api.reorderFestivalAdminCategories(ids),
    (list) => {
      if (this.current(this.orderGeneration)) this.categories = list ?? [];
    },
    (e) => {
      this.state.onWriteError(e as HttpErrorResponse);
      if (this.current(this.orderGeneration)) this.loadCategories();
    }
  );

  /** DELETE …/categories/{id} : catégorie vide, jamais la dernière (vérifié par le serveur). */
  deleteCategory(c: FestivalAdminCategory): void {
    if (!confirm(`Supprimer la catégorie « ${c.name} » ?`)) return;
    const generation = this.generation;
    this.api.deleteFestivalAdminCategory(c.id).subscribe({
      error: (e: HttpErrorResponse) => this.state.onWriteError(e),
      next: () => {
        if (!this.current(generation)) return;
        this.loadCategories();
        this.state.showToast('Catégorie supprimée');
      }
    });
  }

  // ===== Nouvelle entrée, suppression =====

  openAddModal(): void {
    this.newEntry = { ...FestivalAdminService.emptyEntry(), categoryId: this.selectedCategoryId ?? this.defaultCategoryId() };
    this.showAddModal = true;
  }

  /** POST /api/festival/administrative : la personne devient propriétaire de la fiche. */
  submitNew(): void {
    if (this.newEntrySaving || !this.newEntry.name?.trim()) return;
    this.newEntrySaving = true;
    const generation = this.generation;
    this.api.createFestivalAdminEntry(this.newEntry).subscribe({
      error: (e: HttpErrorResponse) => {
        if (this.current(generation)) this.newEntrySaving = false;
        this.state.onWriteError(e);
      },
      next: (created) => {
        if (!this.current(generation)) return;
        this.newEntrySaving = false;
        this.showAddModal = false;
        this.newEntry = FestivalAdminService.emptyEntry();
        this.entries = [...this.entries, created];
        this.load();
        this.state.showToast('Entrée ajoutée');
      }
    });
  }

  private removeEntry(entry: FestivalAdminEntry): void {
    const id = entry.id;
    if (id == null) return;
    const generation = this.generation;
    this.api.deleteFestivalAdminEntry(id).subscribe({
      error: (e: HttpErrorResponse) => this.state.onWriteError(e),
      next: () => {
        if (!this.current(generation)) return;
        this.entries = this.entries.filter((x) => x.id !== id);
        this.load();
        this.state.showToast('Entrée supprimée');
      }
    });
  }

  // ===== Liste affichée =====

  /**
   * Fiches de la catégorie choisie et des administrateurs cochés, triées (tableau gardé pour *ngFor ; parcouru aussi
   * par les flèches de la fiche).
   */
  get sortedEntries(): FestivalAdminEntry[] {
    const source = this.entries;
    const query = FestivalAdminService.fold(this.searchQuery.trim());
    const administrators = this.administratorFilter;
    administrators.sync(source);
    const key = `${this.sort.key}|${this.sort.dir}|${this.selectedCategoryId}|${query}|${administrators.cacheKey}`;
    if (this.sortCacheSource !== source || this.sortCacheKey !== key) {
      const dir = this.sort.dir === 'asc' ? 1 : -1;
      const byName = (a: FestivalAdminEntry, b: FestivalAdminEntry) =>
        (a.name ?? '').localeCompare(b.name ?? '', 'fr', { sensitivity: 'base' });
      const category = this.selectedCategoryId;
      const shown = source.filter((a) => (category === null || a.categoryId === category) && administrators.matches(a)
        && (!query || FestivalAdminService.fold([a.name, a.contactPerson, a.email, a.phone, a.website, a.identifier, a.administrator]
          .filter(Boolean).join(' ')).includes(query)));
      this.sortCache = [...shown].sort((a, b) => {
        if (this.sort.key === 'updatedAt') {
          if (!a.updatedAt || !b.updatedAt) {
            return a.updatedAt ? -1 : b.updatedAt ? 1 : byName(a, b);
          }
          return dir * a.updatedAt.localeCompare(b.updatedAt) || byName(a, b);
        }
        return dir * byName(a, b);
      });
      this.sortCacheSource = source;
      this.sortCacheKey = key;
    }
    return this.sortCache;
  }

  private static fold(text: string): string {
    return text.normalize('NFD').replace(/[\u0300-\u036f]/g, '').toLowerCase();
  }

  /** Smartphone et ordinateur : choix du tri dans une liste (« name-asc », « updatedAt-desc »…). */
  get sortValue(): string {
    return `${this.sort.key}-${this.sort.dir}`;
  }

  set sortValue(value: string) {
    const [key, dir] = value.split('-') as ['name' | 'updatedAt', 'asc' | 'desc'];
    this.sort = { key, dir };
  }

  hasOwnerOption(username: string): boolean {
    return this.ownerOptions.some((o) => o.username.toLowerCase() === username.toLowerCase());
  }

  // ===== Fiche : ouverture, verrou, fermeture =====

  /** Fiche ouverte (copie modifiable de la fiche) */
  panel?: FestivalAdminEntry;
  /** Mot de passe affiché en clair */
  passwordVisible = false;
  /** Personne qui édite la fiche ouverte (fiche en consultation seule), ou '' */
  lockedBy = '';
  saving = false;
  private detailSeq = 0;
  private detailLock?: number;
  private detailLockTimer?: ReturnType<typeof setInterval>;
  private swipeStart?: { x: number; y: number; time: number };

  /** Clic sur une carte : ouvre la fiche, sauf sur un champ, un bouton ou un lien. */
  onRowClick(e: MouseEvent, entry: FestivalAdminEntry): void {
    if ((e.target as HTMLElement | null)?.closest('input, select, textarea, button, a, label')) {
      return;
    }
    this.openDetail(entry);
  }

  /**
   * Ouvre la fiche puis, si la personne peut la modifier, pose le verrou d'édition : verrou obtenu, la liste est relue
   * (dernière version) et le verrou renouvelé tant que la fiche reste ouverte ; fiche déjà en cours d'édition :
   * consultation seule avec le nom de la personne qui l'édite. Administrateurs : propriétaires possibles lus une fois.
   */
  openDetail(entry: FestivalAdminEntry): void {
    this.closeDetail();
    this.passwordVisible = false;
    if (this.state.isAdmin && this.ownerOptions.length === 0) {
      const generation = this.generation;
      this.api.getFestivalAdminOwners().subscribe({
        next: (o) => {
          if (this.current(generation)) this.ownerOptions = o ?? [];
        },
        error: () => undefined
      });
    }
    const id = entry.id;
    const build = (): FestivalAdminEntry | undefined => {
      const x = this.entries.find((y) => y.id === id);
      return x ? { ...x } : undefined;
    };
    const panel = build();
    if (!panel || id == null) return;
    this.panel = panel;
    const seq = ++this.detailSeq;
    if (!panel.editable || this.state.readOnlyView || this.state.readOnlyBlocked) return;
    const other = this.state.lockedBy('festival_admin', id);
    if (other) {
      this.lockedBy = other;
      return;
    }
    this.api.acquireLock('festival_admin', id).subscribe({
      next: () => {
        if (seq !== this.detailSeq) {
          this.api.releaseLock('festival_admin', id).subscribe({ error: () => undefined });
          return;
        }
        this.detailLock = id;
        this.detailLockTimer = setInterval(() => this.api.acquireLock('festival_admin', id).subscribe({
          error: (e: HttpErrorResponse) => {
            if (e.status === 409 && e.error?.lockedBy && seq === this.detailSeq) {
              this.lockedBy = e.error.lockedBy;
            }
          }
        }), AppStateService.LOCK_RENEW_MS);
        // Relecture : la fiche affiche la dernière version enregistrée (si rien n'y a encore été saisi)
        const untouched = JSON.stringify(this.panel);
        const request = ++this.entriesRequest;
        const generation = this.generation;
        this.api.getFestivalAdminEntries().subscribe({
          next: (list) => {
            if (!this.current(generation)) return;
            if (request === this.entriesRequest) this.entries = list ?? [];
            if (seq === this.detailSeq && JSON.stringify(this.panel) === untouched) {
              this.panel = build() ?? this.panel;
            }
          },
          error: () => undefined
        });
      },
      error: (e: HttpErrorResponse) => {
        if (seq !== this.detailSeq) return;
        if (e.status === 409 && e.error?.lockedBy) {
          this.lockedBy = e.error.lockedBy;
          this.state.otherLocks = { ...this.state.otherLocks, [`festival_admin:${id}`]: this.lockedBy };
        } else {
          this.state.onWriteError(e);
        }
      }
    });
  }

  /** Ferme la fiche : libère le verrou et arrête son renouvellement. */
  closeDetail(): void {
    this.detailSeq++;
    if (this.detailLockTimer) {
      clearInterval(this.detailLockTimer);
      this.detailLockTimer = undefined;
    }
    const lock = this.detailLock;
    this.detailLock = undefined;
    if (lock != null) {
      this.api.releaseLock('festival_admin', lock).subscribe({ error: () => undefined });
    }
    this.panel = undefined;
    this.lockedBy = '';
    this.saving = false;
  }

  /** Fermeture de la page : libère le verrou avec fetch « keepalive » (jeton CSRF ajouté à la main). */
  private releaseLockOnExit(): void {
    const lock = this.detailLock;
    if (lock == null) return;
    const token = document.cookie.split('; ').find((c) => c.startsWith('XSRF-TOKEN='))?.substring('XSRF-TOKEN='.length);
    fetch(`/api/locks/festival_admin/${lock}`, {
      method: 'DELETE',
      keepalive: true,
      credentials: 'same-origin',
      headers: token ? { 'X-XSRF-TOKEN': decodeURIComponent(token) } : {}
    }).catch(() => undefined);
  }

  // ===== Fiche précédente / suivante =====

  get detailIndex(): number {
    const id = this.panel?.id;
    return id == null ? -1 : this.sortedEntries.findIndex((x) => x.id === id);
  }

  get detailCount(): number {
    return this.sortedEntries.length;
  }

  /** Modifications non enregistrées (comparaison avec la fiche telle qu'elle est enregistrée). */
  private get dirty(): boolean {
    const d = this.panel;
    const saved = d && this.entries.find((x) => x.id === d.id);
    return !!saved && JSON.stringify({ ...saved }) !== JSON.stringify(d);
  }

  openSibling(delta: -1 | 1): void {
    if (this.detailIndex < 0) return;
    const target = this.sortedEntries[this.detailIndex + delta];
    if (!this.panel || !target || (this.dirty && !window.confirm('Abandonner les modifications non enregistrées de cette fiche ?'))) {
      return;
    }
    this.openDetail(target);
  }

  /** Début d'un glissement sur la fiche (sauf dans le champ en cours de saisie). */
  onSwipeStart(e: TouchEvent): void {
    const target = e.target as HTMLElement | null;
    const field = target?.closest('input, textarea, select, [contenteditable="true"]');
    const editing = !!field && field === document.activeElement;
    this.swipeStart = this.appearance.detailSwipe && e.touches.length === 1 && !editing
      ? { x: e.touches[0].clientX, y: e.touches[0].clientY, time: Date.now() }
      : undefined;
  }

  /** Fin du glissement : vers la gauche → fiche suivante, vers la droite → précédente. */
  onSwipeEnd(e: TouchEvent): void {
    const start = this.swipeStart;
    this.swipeStart = undefined;
    if (!start || e.changedTouches.length === 0) return;
    const dx = e.changedTouches[0].clientX - start.x;
    const dy = e.changedTouches[0].clientY - start.y;
    if (Math.abs(dx) < 70 || Math.abs(dx) < 2 * Math.abs(dy) || Date.now() - start.time > 800) return;
    this.openSibling(dx < 0 ? 1 : -1);
  }

  // ===== Fiche : droits et actions =====

  /** Propriétaire, bureau et administrateurs (droit calculé par le serveur), fiche non verrouillée par un autre. */
  get detailEditable(): boolean {
    return !this.lockedBy && !!this.panel?.editable && !this.state.readOnlyView && !this.state.readOnlyBlocked;
  }

  /** Suppression : bureau et administrateurs (pas le propriétaire). */
  get detailCanDelete(): boolean {
    return !this.lockedBy && !!this.panel?.id && this.state.isBureau && !this.state.readOnlyView && !this.state.readOnlyBlocked;
  }

  saveDetail(): void {
    const d = this.panel;
    if (!d?.id || !this.detailEditable || this.saving || !d.name?.trim()) return;
    this.saving = true;
    const generation = this.generation;
    this.api.updateFestivalAdminEntry(d.id, d).subscribe({
      error: (e: HttpErrorResponse) => {
        if (this.current(generation)) this.saving = false;
        this.state.onWriteError(e);
      },
      next: (saved) => {
        if (!this.current(generation)) return;
        this.closeDetail();
        this.entries = this.entries.map((x) => (x.id === saved.id ? saved : x));
        this.load();
        this.state.showToast('Entrée enregistrée');
      }
    });
  }

  deleteDetail(): void {
    const d = this.panel;
    if (!d || !this.detailCanDelete || !window.confirm(`Supprimer « ${d.name} » ?`)) return;
    this.removeEntry(d);
    this.closeDetail();
  }

  /** Administrateurs : change le propriétaire de la fiche ouverte (appliqué immédiatement). */
  changeOwner(username: string): void {
    const d = this.panel;
    if (!d?.id || !this.state.isAdmin) return;
    const option = this.ownerOptions.find((o) => o.username === username);
    const generation = this.generation;
    this.api.changeFestivalAdminOwner(d.id, { username, displayName: option?.displayName ?? '' }).subscribe({
      error: (e: HttpErrorResponse) => this.state.onWriteError(e),
      next: (updated) => {
        if (!this.current(generation)) return;
        d.ownerUsername = updated.ownerUsername;
        d.ownerName = updated.ownerName;
        this.entries = this.entries.map((x) => (x.id === updated.id
          ? { ...x, ownerUsername: updated.ownerUsername, ownerName: updated.ownerName } : x));
        this.state.showToast(updated.ownerName ? `Propriétaire : ${updated.ownerName}` : 'Entrée sans propriétaire (bureau uniquement)');
      }
    });
  }
}
