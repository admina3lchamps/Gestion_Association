import { Injectable } from '@angular/core';
import { LatestWrite } from '../utils/latest-write';
import { HttpErrorResponse } from '@angular/common/http';
import { PlanningApiService } from './planning-api.service';
import { AppStateService } from './app-state.service';
import { AdminAccount, AdminCategory, OwnerOption } from '../models/planning.models';
import { AdministratorFilter } from '../utils/administrator-filter';
import { MultiSelectOption } from '../components/multi-select.component';

/**
 * Onglet Administratif : comptes en ligne et contacts de l'association (injecté sous le nom `admin`).
 *  - liste triée par nom ou date de mise à jour (sortedAdminAccounts, parcourue aussi par les flèches de la fiche) ;
 *  - mots de passe affichés en clair (bureau), propriétaires possibles (administrateurs, GET /api/admin-accounts/owners) ;
 *  - fenêtre « Nouvelle entrée » (AddAdminDialogComponent, POST /api/admin-accounts) et suppression
 *    (DELETE /api/admin-accounts/{id}). La modification se fait dans la fiche (DetailService) ;
 *  - catégories (sous-onglets « Toutes | Contacts | Administratif | IT | Gestion association… », GET /api/admin-categories,
 *    rechargées avec les données) : la catégorie choisie (selectedCategoryId, « Toutes » à chaque arrivée sur l'écran) filtre
 *    sortedAdminAccounts, donc aussi les flèches précédent / suivant de la fiche ; bureau : fenêtre « Catégories »
 *    (AdminCategoriesDialogComponent : ajout, renommage, ordre, suppression d'une catégorie vide) ;
 *  - filtre « Administrateur » à choix multiple (administratorFilter, utils/administrator-filter.ts, partagé avec la
 *    Fête patronale) : combiné à la catégorie et à la recherche ; les compteurs des catégories affichés à l'écran
 *    (shownCategoryCount, shownTotal) en tiennent compte, pas ceux de la fenêtre « Catégories » (categoryCount).
 */
@Injectable({ providedIn: 'root' })
export class AdminAccountsService {
  constructor(
    private api: PlanningApiService,
    private state: AppStateService
  ) {
    // Catégories relues avec les données (une autre personne du bureau a pu les modifier)
    this.state.dashboardApplied.subscribe(() => this.loadCategories());
  }

  /** Catégories (sous-onglets), dans l'ordre choisi par le bureau */
  categories: AdminCategory[] = [];
  /** Sous-onglet affiché : identifiant de catégorie, ou null pour « Toutes » */
  selectedCategoryId: number | null = null;
  /** Fenêtre « Catégories » (bureau) ouverte */
  showCategoriesModal = false;
  /** Fenêtre « Catégories » : nom de la nouvelle catégorie */
  newCategoryName = '';
  private countsCache: { [id: number]: number } = {};
  private countsCacheSource?: AdminAccount[];
  /** Filtre « Administrateur » (aucune case cochée : toutes les entrées) */
  readonly administratorFilter = new AdministratorFilter();

  /** Formulaire « Nouvelle entrée » (compte en ligne ou contact) */
  newAdmin: Partial<AdminAccount> = AdminAccountsService.emptyAdmin();
  /** Fenêtre « Nouvelle entrée » ouverte */
  showAddAdminModal = false;
  /** Création de l'entrée en cours : bouton désactivé (pas de double envoi) */
  newAdminSaving = false;
  /** Administrateurs : propriétaires possibles d'une entrée */
  ownerOptions: OwnerOption[] = [];
  /** Administratif : tri par nom (ordre alphabétique, par défaut) ou par date de mise à jour */
  adminSort: { key: 'name' | 'updatedAt'; dir: 'asc' | 'desc' } = { key: 'name', dir: 'asc' };
  /** Recherche dans la liste (nom, interlocuteur, coordonnées, site, identifiant, administrateur) */
  searchQuery = '';
  private adminSortCache: AdminAccount[] = [];
  private adminSortCacheKey = '';
  private adminSortCacheSource?: AdminAccount[];

  /** Formulaire « Nouvelle entrée » vide. */
  private static emptyAdmin(): Partial<AdminAccount> {
    return { name: '', contactPerson: '', email: '', phone: '', website: '', identifier: '', password: '', administrator: '',
      administratorPersonId: null, comment: '' };
  }

  /** Ouvre la fenêtre « Nouvelle entrée » (formulaire vide, dans la catégorie du sous-onglet affiché). */
  openAddAdminModal(): void {
    this.newAdmin = { ...AdminAccountsService.emptyAdmin(), categoryId: this.selectedCategoryId ?? this.defaultCategoryId() };
    this.showAddAdminModal = true;
  }

  // ===== Catégories (sous-onglets) =====

  /** GET /api/admin-categories ; sous-onglet choisi supprimé entre-temps : retour à « Toutes ». */
  loadCategories(): void {
    const request = ++this.categoriesRequest;
    this.api.getAdminCategories().subscribe({
      next: (list) => {
        // Seule la dernière relecture s'applique, et pas pendant l'enregistrement d'un ordre (sa réponse rendra la liste)
        if (request !== this.categoriesRequest || this.categoryOrder.pending) {
          return;
        }
        this.categories = list;
        if (this.selectedCategoryId !== null && !list.some((c) => c.id === this.selectedCategoryId)) {
          this.selectCategory(null);
        }
      },
      error: (e) => console.error(e)
    });
  }

  /** Clic sur un sous-onglet (null : « Toutes »). */
  selectCategory(id: number | null): void {
    this.selectedCategoryId = id;
  }

  /** Arrivée sur l'écran : toutes les catégories et tous les administrateurs, recherche vide, tri par nom. */
  resetFilters(): void {
    this.selectedCategoryId = null;
    this.administratorFilter.clear();
    this.searchQuery = '';
    this.adminSort = { key: 'name', dir: 'asc' };
  }

  /** Catégorie des nouvelles entrées depuis « Toutes » : « Administratif », sinon la première. */
  defaultCategoryId(): number | null {
    const byName = this.categories.find((c) => c.name.toLowerCase() === 'administratif');
    return (byName ?? this.categories[0])?.id ?? null;
  }

  /** Nombre d'entrées de chaque catégorie (d'après les données affichées : à jour après chaque modification). */
  get categoryCounts(): { [id: number]: number } {
    const source = this.state.dashboard?.adminAccounts ?? [];
    if (this.countsCacheSource !== source) {
      const counts: { [id: number]: number } = {};
      for (const a of source) {
        if (a.categoryId != null) {
          counts[a.categoryId] = (counts[a.categoryId] ?? 0) + 1;
        }
      }
      this.countsCache = counts;
      this.countsCacheSource = source;
    }
    return this.countsCache;
  }

  /** Nombre d'entrées de la catégorie (0 si vide). */
  categoryCount(id: number): number {
    return this.categoryCounts[id] ?? 0;
  }

  /** Choix du filtre « Administrateur » (tableau gardé tant que les entrées ne changent pas). */
  get administratorOptions(): MultiSelectOption<string>[] {
    return this.administratorFilter.options(this.state.dashboard?.adminAccounts ?? []);
  }

  /** Puces et liste des catégories : nombre d'entrées de la catégorie qui passent le filtre « Administrateur ». */
  shownCategoryCount(id: number): number {
    return this.administratorFilter.counts(this.state.dashboard?.adminAccounts ?? []).byCategory[id] ?? 0;
  }

  /** « Toutes » : nombre d'entrées qui passent le filtre « Administrateur ». */
  get shownTotal(): number {
    return this.administratorFilter.counts(this.state.dashboard?.adminAccounts ?? []).total;
  }

  /** Icône d'une catégorie (catégories ajoutées par le bureau : icône « Administratif »). */
  categoryIcon(c: AdminCategory): string {
    switch (c.name.toLowerCase()) {
      case 'contacts': return 'user';
      case 'it': case 'informatique': return 'settings';
      case 'gestion association': return 'chart';
      default: return 'admin';
    }
  }

  /** POST /api/admin-categories (bureau). */
  addCategory(): void {
    const name = this.newCategoryName.trim();
    if (!name) return;
    this.api.createAdminCategory(name).subscribe({
      error: (e: HttpErrorResponse) => this.state.onWriteError(e),
      next: () => {
        this.newCategoryName = '';
        this.loadCategories();
        this.state.showToast('Catégorie ajoutée');
      }
    });
  }

  /** PUT /api/admin-categories/{id} : renommage (bureau) ; nom vide ou inchangé : rien. */
  renameCategory(c: AdminCategory, input: HTMLInputElement): void {
    const trimmed = input.value.trim();
    if (!trimmed || trimmed === c.name) {
      // Nom vidé ou inchangé : le champ réaffiche le nom enregistré
      input.value = c.name;
      return;
    }
    this.api.updateAdminCategory(c.id, { name: trimmed }).subscribe({
      error: (e: HttpErrorResponse) => {
        // Renommage refusé (nom déjà utilisé…) : le champ réaffiche le nom enregistré
        input.value = c.name;
        this.state.onWriteError(e);
      },
      next: () => {
        this.state.loadDashboard();
        this.state.showToast('Catégorie renommée');
      }
    });
  }

  private categoriesRequest = 0;
  private categoryIdsOf?: AdminCategory[];
  private cachedCategoryIds: string[] = [];

  /** Identifiants des catégories, dans l'ordre affiché (lignes à glisser de la fenêtre « Catégories » ; tableau gardé). */
  get categoryIds(): string[] {
    if (this.categoryIdsOf !== this.categories) {
      this.categoryIdsOf = this.categories;
      this.cachedCategoryIds = this.categories.map((c) => String(c.id));
    }
    return this.cachedCategoryIds;
  }

  /** Glisser-déposer d'une catégorie : nouvel ordre affiché aussitôt, enregistré pour tous en une seule action. */
  reorderCategories(order: string[]): void {
    const byId = new Map(this.categories.map((c) => [String(c.id), c]));
    const categories = order.map((id) => byId.get(id)).filter((c): c is AdminCategory => !!c);
    if (categories.length !== this.categories.length) {
      return;
    }
    this.categories = categories;
    // Une relecture partie avant ce déplacement rendrait l'ordre d'avant
    this.categoriesRequest++;
    this.categoryOrder.push(categories.map((c) => c.id));
  }

  /** Un enregistrement d'ordre à la fois ; flèche tenue enfoncée : seul le dernier ordre demandé part ensuite. */
  private readonly categoryOrder = new LatestWrite<number[], AdminCategory[]>(
    (ids) => this.api.reorderAdminCategories(ids),
    (list) => (this.categories = list ?? []),
    (e) => {
      this.state.onWriteError(e as HttpErrorResponse);
      this.loadCategories();
    }
  );

  /** DELETE /api/admin-categories/{id} : catégorie vide uniquement (bouton désactivé sinon ; vérifié par le serveur). */
  deleteCategory(c: AdminCategory): void {
    if (!confirm(`Supprimer la catégorie « ${c.name} » ?`)) return;
    this.api.deleteAdminCategory(c.id).subscribe({
      error: (e: HttpErrorResponse) => this.state.onWriteError(e),
      next: () => {
        this.loadCategories();
        this.state.showToast('Catégorie supprimée');
      }
    });
  }

  /** POST /api/admin-accounts. */
  submitNewAdmin(): void {
    if (this.newAdminSaving || !this.newAdmin.name?.trim()) return;
    this.newAdminSaving = true;
    this.api.createAdminAccount(this.newAdmin).subscribe({
      error: (e: HttpErrorResponse) => {
        this.newAdminSaving = false;
        this.state.onWriteError(e);
      },
      next: () => {
        this.newAdminSaving = false;
        this.showAddAdminModal = false;
        this.newAdmin = AdminAccountsService.emptyAdmin();
        this.state.loadDashboard();
        this.state.showToast('Entrée ajoutée');
      }
    });
  }

  /** DELETE /api/admin-accounts/{id} (bureau). */
  removeAdmin(a: AdminAccount): void {
    if (!a.id) return;
    this.api.deleteAdminAccount(a.id).subscribe({
      error: (e: HttpErrorResponse) => this.state.onWriteError(e),
      next: () => {
        this.state.loadDashboard();
        this.state.showToast('Entrée supprimée');
      }
    });
  }

  /**
   * Entrées Administratif du sous-onglet choisi et des administrateurs cochés, triées selon l'en-tête choisi (tableau
   * stable pour *ngFor). Parcouru aussi par les flèches précédent / suivant de la fiche (DetailService.detailSiblings).
   */
  get sortedAdminAccounts(): AdminAccount[] {
    const source = this.state.dashboard?.adminAccounts ?? [];
    const query = AdminAccountsService.fold(this.searchQuery.trim());
    const administrators = this.administratorFilter;
    administrators.sync(source);
    const key = `${this.adminSort.key}|${this.adminSort.dir}|${this.selectedCategoryId}|${query}|${administrators.cacheKey}`;
    if (this.adminSortCacheSource !== source || this.adminSortCacheKey !== key) {
      const dir = this.adminSort.dir === 'asc' ? 1 : -1;
      const byName = (a: AdminAccount, b: AdminAccount) =>
        (a.name ?? '').localeCompare(b.name ?? '', 'fr', { sensitivity: 'base' });
      const category = this.selectedCategoryId;
      const shown = source.filter((a) => (category === null || a.categoryId === category) && administrators.matches(a)
        && (!query || AdminAccountsService.fold([a.name, a.contactPerson, a.email, a.phone, a.website, a.identifier, a.administrator]
          .filter(Boolean).join(' ')).includes(query)));
      this.adminSortCache = [...shown].sort((a, b) => {
        if (this.adminSort.key === 'updatedAt') {
          // Entrées jamais modifiées dans l'application toujours en fin de liste
          if (!a.updatedAt || !b.updatedAt) {
            return a.updatedAt ? -1 : b.updatedAt ? 1 : byName(a, b);
          }
          return dir * a.updatedAt.localeCompare(b.updatedAt) || byName(a, b);
        }
        return dir * byName(a, b);
      });
      this.adminSortCacheSource = source;
      this.adminSortCacheKey = key;
    }
    return this.adminSortCache;
  }

  /** Texte comparable : minuscules, sans accents. */
  private static fold(text: string): string {
    return text.normalize('NFD').replace(/[\u0300-\u036f]/g, '').toLowerCase();
  }

  /** Nom de la catégorie d'une entrée (affiché sur sa carte quand toutes les catégories sont listées). */
  categoryName(id: number | null | undefined): string {
    return this.categories.find((c) => c.id === id)?.name ?? '';
  }

  /** Smartphone : choix du tri dans une liste (« name-asc », « updatedAt-desc »…). */
  get adminSortValue(): string {
    return `${this.adminSort.key}-${this.adminSort.dir}`;
  }

  set adminSortValue(value: string) {
    const [key, dir] = value.split('-') as ['name' | 'updatedAt', 'asc' | 'desc'];
    this.adminSort = { key, dir };
  }

  /** La personne figure parmi les propriétaires possibles. */
  hasOwnerOption(username: string): boolean {
    return this.ownerOptions.some((o) => o.username.toLowerCase() === username.toLowerCase());
  }
}
