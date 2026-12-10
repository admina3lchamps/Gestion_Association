import { Injectable } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { PlanningApiService } from './planning-api.service';
import { AppStateService } from './app-state.service';
import { AppearanceService } from './appearance.service';
import { StockItem, StockItemPayload, StockReferenceKind } from '../models/planning.models';
import type { StockFilterMode } from './stocks.service';
import { todayIso } from '../utils/dates';
import { STOCK_CATEGORIES } from '../utils/stock-categories';
import { mergeVisibleOrder } from '../utils/reorder';
import { LatestWrite } from '../utils/latest-write';

/**
 * Fête patronale › Stocks : copie de StocksService (Ressources › Stocks) branchée sur le stock de la fête
 * (`/api/festival/stocks`, catégories propres). Lieux et unités : listes communes aux deux stocks. Mêmes droits que le
 * stock général : les membres ajoutent, modifient et ordonnent ; le bureau supprime et exporte (Excel sur l'appareil
 * seulement, pas de dépôt SharePoint). Pas d'étoile de favori. Chargé à la demande avec l'écran de la fête.
 */
@Injectable({ providedIn: 'root' })
export class FestivalStocksService {
  /** Valeur de l'option « Nouvelle catégorie… » / « Nouvelle sous-catégorie… » des listes de la fiche */
  static readonly CUSTOM = '__custom__';
  readonly customValue = FestivalStocksService.CUSTOM;
  /**
   * Catégories d'origine de l'application et leurs sous-catégories : de simples suggestions — noms proposés à la
   * saisie d'une nouvelle catégorie, sous-catégories proposées dans la fiche pour une catégorie de même nom.
   */
  readonly categoryTree = STOCK_CATEGORIES;
  readonly defaultCategories = this.categoryTree.map((c) => c.name);
  /** Fiche : saisie libre d'une nouvelle catégorie / sous-catégorie à la place de la liste */
  customCategory = false;
  customSubcategory = false;

  items: StockItem[] = [];
  /**
   * Catégories dans l'ordre affiché, lues du serveur avec les articles (fenêtre « Catégories… » : ajouter, renommer,
   * ordonner, supprimer) ; null tant qu'elles ne sont pas lues — les catégories sont alors celles des articles.
   */
  managedCategories: string[] | null = null;
  /** Fenêtre « Catégories… » */
  showCategoriesModal = false;
  newCategoryName = '';
  categorySaving = false;
  private categoriesRequest = 0;
  loading = false;
  loaded = false;
  saving = false;

  filterMode: StockFilterMode = 'all';
  locationFilter: string | null = null;
  references: Record<StockReferenceKind, string[]> = { locations: [], units: ['unités'] };
  referenceDialog: StockReferenceKind | null = null;
  referenceDraft = '';
  referenceSaving = false;
  private referenceRequests = { locations: 0, units: 0 };
  /** Sous-catégorie affichée dans la catégorie choisie (null : toutes) */
  subFilter: string | null = null;
  searchQuery = '';

  /** Fenêtre d'ajout / modification d'un article */
  modalOpen = false;
  editingId?: number;
  draft: {
    name: string;
    category: string;
    subcategory: string;
    quantity: number;
    unit: string;
    minQuantity: number;
    location: string;
    borrowedBy: string;
    borrowedSince: string;
    notes: string;
  } = this.emptyDraft();

  private swipeStart?: { x: number; y: number; time: number };
  private cachedVisible: StockItem[] = [];
  private cachedCategories: string[] = [];
  private cachedSuggestions: string[] = [];
  private cachedVisibleIds: string[] = [];
  private cachedSubcategories: { name: string; count: number }[] = [];
  private cachedSubSuggestions: string[] = [];
  private subSuggestionsKey?: string;
  private dirty = true;

  constructor(
    private api: PlanningApiService,
    private state: AppStateService,
    private appearance: AppearanceService
  ) {}

  get canEdit(): boolean {
    return !!this.state.me && !this.state.readOnlyView && !this.state.readOnlyBlocked;
  }

  /** Export Excel : réservé au bureau */
  get canExport(): boolean {
    return this.state.isBureau;
  }

  /** Lien de téléchargement du classeur Excel du stock de la fête */
  get exportUrl(): string {
    return this.api.festivalStocksExportUrl;
  }

  get canDelete(): boolean {
    return this.state.isBureau && this.canEdit;
  }

  get lowStockCount(): number {
    let n = 0;
    for (const it of this.items) {
      if (it.lowStock) n++;
    }
    return n;
  }

  get borrowedCount(): number {
    let n = 0;
    for (const it of this.items) {
      if (it.borrowedBy?.trim()) n++;
    }
    return n;
  }

  get categories(): string[] {
    this.recomputeIfNeeded();
    return this.cachedCategories;
  }

  /** Catégories de la liste de la fiche : celles de l'écran, dans leur ordre, et celle de l'article. */
  get categoryOptions(): string[] {
    const current = this.draft.category.trim();
    const list = this.categories;
    return this.customCategory || !current || list.includes(current) ? list : [...list, current];
  }

  /** Noms d'origine qui ne sont pas (encore) des catégories : proposés à la saisie d'une nouvelle catégorie. */
  get categorySuggestions(): string[] {
    this.recomputeIfNeeded();
    return this.cachedSuggestions;
  }

  /** Sous-catégories de la liste de la fiche (celle de l'article comprise). */
  get subcategoryOptions(): string[] {
    const sub = this.draft.subcategory.trim();
    const list = this.subcategorySuggestions;
    return this.customSubcategory || !sub || list.includes(sub) ? list : [...list, sub];
  }

  /** Sous-catégories utilisées dans la catégorie filtrée (puces de filtre sous les catégories). */
  get activeSubcategories(): { name: string; count: number }[] {
    this.recomputeIfNeeded();
    return this.cachedSubcategories;
  }

  /** Sous-catégories proposées dans la fiche : celles prévues pour la catégorie saisie, puis celles déjà utilisées. */
  get subcategorySuggestions(): string[] {
    const cat = this.draft.category.trim().toLowerCase();
    const key = `${cat}|${this.items.length}`;
    if (key !== this.subSuggestionsKey) {
      this.subSuggestionsKey = key;
      const set = new Set<string>(this.categoryTree.find((c) => c.name.toLowerCase() === cat)?.subcategories ?? []);
      for (const it of this.items) {
        if (it.subcategory?.trim() && it.category.trim().toLowerCase() === cat) {
          set.add(it.subcategory.trim());
        }
      }
      this.cachedSubSuggestions = [...set];
    }
    return this.cachedSubSuggestions;
  }

  /** Choix d'une catégorie dans la fiche : la sous-catégorie d'une autre catégorie est effacée. */
  onCategorySelect(value: string): void {
    if (value === FestivalStocksService.CUSTOM) {
      this.customCategory = true;
      this.customSubcategory = true;
      this.draft.category = '';
      this.draft.subcategory = '';
      return;
    }
    this.draft.category = value;
    this.customSubcategory = false;
    const sub = this.draft.subcategory.trim().toLowerCase();
    if (sub && !this.subcategorySuggestions.some((s) => s.toLowerCase() === sub)) {
      this.draft.subcategory = '';
    }
  }

  onSubcategorySelect(value: string): void {
    this.customSubcategory = value === FestivalStocksService.CUSTOM;
    this.draft.subcategory = this.customSubcategory ? '' : value;
  }

  /** Retour à la liste des catégories (saisie libre abandonnée). */
  cancelCustomCategory(): void {
    this.customCategory = false;
    this.customSubcategory = false;
    this.draft.category = this.categories[0] ?? '';
    this.draft.subcategory = '';
  }

  cancelCustomSubcategory(): void {
    this.customSubcategory = false;
    this.draft.subcategory = '';
  }

  get visibleItems(): StockItem[] {
    this.recomputeIfNeeded();
    return this.cachedVisible;
  }

  /** Position de l'article ouvert dans la liste filtrée (pour navigation ‹ / › et geste gauche / droite). */
  get editingIndex(): number {
    if (this.editingId == null) {
      return -1;
    }
    return this.visibleItems.findIndex((it) => it.id === this.editingId);
  }

  categoryCount(cat: string): number {
    let n = 0;
    for (const it of this.items) {
      if (it.category === cat) {
        n++;
      }
    }
    return n;
  }

  openSiblingItem(delta: -1 | 1): void {
    const list = this.visibleItems;
    const idx = this.editingIndex;
    if (idx < 0) {
      return;
    }
    const next = list[idx + delta];
    if (next) {
      this.openEditModal(next);
    }
  }

  onSwipeStart(e: TouchEvent): void {
    const target = e.target as HTMLElement | null;
    const field = target?.closest('input, textarea, select');
    const editing = !!field && field === document.activeElement;
    this.swipeStart = this.appearance.detailSwipe && e.touches.length === 1 && !editing && this.editingId != null
      ? { x: e.touches[0].clientX, y: e.touches[0].clientY, time: Date.now() }
      : undefined;
  }

  onSwipeEnd(e: TouchEvent): void {
    const start = this.swipeStart;
    this.swipeStart = undefined;
    if (!start || e.changedTouches.length === 0) {
      return;
    }
    const dx = e.changedTouches[0].clientX - start.x;
    const dy = e.changedTouches[0].clientY - start.y;
    if (Math.abs(dx) < 70 || Math.abs(dx) < 2 * Math.abs(dy) || Date.now() - start.time > 800) {
      return;
    }
    this.openSiblingItem(dx < 0 ? 1 : -1);
  }

  stepDraftQuantity(delta: number): void {
    if (!this.canEdit) {
      return;
    }
    const current = Math.trunc(Number(this.draft.quantity) || 0);
    this.draft.quantity = Math.max(0, current + delta);
  }

  /** Numéro de la dernière lecture des articles : une réponse d'avant un changement de compte est ignorée */
  private stocksRequest = 0;
  /** Compte et rôle pour lesquels le stock a été lu (FestivalStocksTabComponent) */
  profile?: string;

  /**
   * Changement de compte ou de vue : rien ne reste de l'écran précédent (articles, fenêtres) ; la lecture suivante
   * part de zéro.
   */
  reset(): void {
    this.stocksRequest++;
    this.categoriesRequest++;
    this.items = [];
    this.managedCategories = null;
    this.loaded = this.loading = this.saving = false;
    this.modalOpen = this.showCategoriesModal = false;
    this.referenceDialog = null;
    this.editingId = undefined;
    this.invalidate();
  }

  loadStocks(onlyIfEmpty = true): void {
    if (onlyIfEmpty && this.loaded) {
      return;
    }
    const request = ++this.stocksRequest;
    this.loading = true;
    this.api.getFestivalStocks().subscribe({
      next: (rows) => {
        if (request !== this.stocksRequest) return;
        this.items = rows ?? [];
        this.loaded = true;
        this.loading = false;
        this.invalidate();
      },
      error: (e: HttpErrorResponse) => {
        if (request !== this.stocksRequest) return;
        this.loading = false;
        this.state.onReadError(e);
      }
    });
    this.loadCategories();
    this.loadReferences('locations');
    this.loadReferences('units');
  }

  openReferences(kind: StockReferenceKind): void {
    if (!this.canDelete) return;
    this.referenceDraft = '';
    this.referenceDialog = kind;
    this.loadReferences(kind);
  }

  loadReferences(kind: StockReferenceKind): void {
    const request = ++this.referenceRequests[kind];
    this.api.getStockReferences(kind).subscribe({
      next: (names) => {
        if (request === this.referenceRequests[kind]) this.references[kind] = names;
      },
      error: (e: HttpErrorResponse) => this.state.onReadError(e)
    });
  }

  changeReference(kind: StockReferenceKind, name: string, input?: HTMLInputElement): void {
    const to = (input?.value ?? this.referenceDraft).trim();
    if (!this.canDelete || this.referenceSaving || !to || to === name) {
      if (input) input.value = name;
      return;
    }
    this.referenceSaving = true;
    this.api.saveStockReference(kind, to, input ? name : undefined).subscribe({
      next: (names) => {
        this.referenceSaving = false;
        this.referenceRequests[kind]++;
        this.references[kind] = names;
        if (!input) this.referenceDraft = '';
        const field = kind === 'locations' ? 'location' : 'unit';
        if (input) {
          if (this.draft[field] === name) this.draft[field] = to;
          if (kind === 'locations' && this.locationFilter === name) this.locationFilter = to;
          this.items = this.items.map((item) => item[field] === name ? { ...item, [field]: to } : item);
          this.invalidate();
        }
      },
      error: (e: HttpErrorResponse) => {
        this.referenceSaving = false;
        if (input) input.value = name;
        this.state.onWriteError(e);
      }
    });
  }

  removeReference(kind: StockReferenceKind, name: string): void {
    if (!this.canDelete || this.referenceSaving || !window.confirm(`Supprimer « ${name} » de la liste ?`)) return;
    this.referenceSaving = true;
    this.api.deleteStockReference(kind, name).subscribe({
      next: () => {
        this.referenceSaving = false;
        this.references[kind] = this.references[kind].filter((value) => value !== name);
        if (kind === 'locations' && this.locationFilter === name) this.setLocationFilter(null);
        this.loadReferences(kind);
      },
      error: (e: HttpErrorResponse) => {
        this.referenceSaving = false;
        this.state.onWriteError(e);
      }
    });
  }

  /** Relit les catégories (ordre choisi, catégories sans article) ; seule la réponse de la dernière demande s'applique. */
  loadCategories(): void {
    const request = ++this.categoriesRequest;
    this.api.getFestivalStockCategories().subscribe({
      next: (names) => {
        // Pas pendant l'enregistrement d'un ordre : sa réponse, plus récente, rendra la liste
        if (request === this.categoriesRequest && !this.categoryOrder.pending) {
          this.managedCategories = names ?? [];
          this.invalidate();
        }
      },
      // Sans la liste, les catégories restent celles des articles : rien à signaler de plus que l'échec des articles
      error: () => undefined
    });
  }

  private applyCategories(names: string[] | null): void {
    this.categoriesRequest++;
    this.managedCategories = names ?? [];
    this.invalidate();
  }

  // ===== Fenêtre « Catégories… » : ajouter, renommer, ordonner en glissant, supprimer (comme « Sections » des Notes) =====

  openCategories(): void {
    this.newCategoryName = '';
    this.showCategoriesModal = true;
    this.loadCategories();
  }

  /** Ajoute une catégorie en fin de liste. */
  addCategory(): void {
    const name = this.newCategoryName.trim();
    if (!name || this.categorySaving || !this.canEdit) {
      return;
    }
    this.categorySaving = true;
    this.api.addFestivalStockCategory(name).subscribe({
      next: (names) => {
        this.categorySaving = false;
        this.newCategoryName = '';
        this.applyCategories(names);
      },
      error: (e: HttpErrorResponse) => {
        this.categorySaving = false;
        this.state.onWriteError(e);
      }
    });
  }

  /** Renomme une catégorie à la sortie de son champ ; ses articles suivent. Champ vidé ou refus : l'ancien nom revient. */
  renameCategory(name: string, input: HTMLInputElement): void {
    const to = input.value.trim();
    if (!to || to === name || !this.canEdit) {
      input.value = name;
      return;
    }
    this.api.renameFestivalStockCategory(name, to).subscribe({
      next: (names) => {
        this.items = this.items.map((it) => (it.category === name ? { ...it, category: to } : it));
        if (this.filterMode === name) {
          this.filterMode = to;
        }
        this.applyCategories(names);
      },
      error: (e: HttpErrorResponse) => {
        input.value = name;
        this.state.onWriteError(e);
        // Refus : la liste affichée n'est peut-être plus celle du serveur (catégorie renommée ou supprimée par un autre)
        this.loadCategories();
      }
    });
  }

  /** Glisser-déposer d'une catégorie : nouvel ordre affiché aussitôt, enregistré pour tous. */
  reorderCategories(order: string[]): void {
    if (!this.canEdit) {
      return;
    }
    this.applyCategories(order);
    this.categoryOrder.push(order);
  }

  /** Un enregistrement d'ordre à la fois ; flèche tenue enfoncée : seul le dernier ordre demandé part ensuite. */
  private readonly categoryOrder = new LatestWrite<string[], string[]>(
    (names) => this.api.reorderFestivalStockCategories(names),
    (names) => this.applyCategories(names),
    (e) => {
      this.state.onWriteError(e as HttpErrorResponse);
      this.loadCategories();
    }
  );

  /** Supprime une catégorie sans article (bureau), après confirmation. */
  deleteCategory(name: string): void {
    if (!this.canDelete || this.categoryCount(name) > 0 || !window.confirm(`Supprimer la catégorie « ${name} » ?`)) {
      return;
    }
    this.api.deleteFestivalStockCategory(name).subscribe({
      next: () => {
        this.applyCategories((this.managedCategories ?? []).filter((c) => c !== name));
        this.loadCategories();
      },
      error: (e: HttpErrorResponse) => {
        this.state.onWriteError(e);
        this.loadCategories();
      }
    });
  }

  /** Bouton de suppression d'une catégorie : ce qui l'empêche, sinon « Supprimer ». */
  categoryDeleteHint(name: string): string {
    const count = this.categoryCount(name);
    if (!this.canDelete) {
      return 'Suppression réservée au bureau';
    }
    return count > 0 ? `Contient encore ${count} article${count > 1 ? 's' : ''} : déplacez-le${count > 1 ? 's' : ''} d'abord` : 'Supprimer';
  }

  setFilter(mode: StockFilterMode): void {
    this.filterMode = mode;
    this.subFilter = null;
    this.invalidate();
  }

  /** Arrivée sur l'écran : tous les articles, recherche vide. */
  resetFilters(): void {
    this.filterMode = 'all';
    this.locationFilter = null;
    this.subFilter = null;
    this.searchQuery = '';
    this.invalidate();
  }

  setSubFilter(sub: string | null): void {
    this.subFilter = sub;
    this.invalidate();
  }

  setLocationFilter(location: string | null): void {
    this.locationFilter = location;
    this.invalidate();
  }

  private get categoryFilterActive(): boolean {
    return this.filterMode !== 'all' && this.filterMode !== 'low' && this.filterMode !== 'borrowed';
  }

  onSearchChange(q: string): void {
    this.searchQuery = q;
    this.invalidate();
  }

  copyShoppingList(): void {
    const low = this.items.filter((it) => it.lowStock);
    if (low.length === 0) {
      this.state.showToast('Aucun article à racheter');
      return;
    }
    const lines = [
      this.state.org.shortName ? `🛒 Liste à racheter pour la fête — ${this.state.org.shortName} :` : '🛒 Liste à racheter pour la fête :',
      ...low.map((it) => `• ${it.name} : reste ${it.quantity} ${it.unit} (seuil : ${it.minQuantity})`)
    ];
    const text = lines.join('\n');
    if (navigator.clipboard?.writeText) {
      navigator.clipboard.writeText(text).then(
        () => this.state.showToast('Liste de courses copiée dans le presse-papiers'),
        () => this.state.showToast('Impossible de copier automatiquement')
      );
    } else {
      this.state.showToast('Liste prête (' + low.length + ' articles)');
    }
  }

  openNewModal(): void {
    if (!this.canEdit) {
      return;
    }
    this.editingId = undefined;
    this.draft = this.categoryFilterActive
      ? { ...this.emptyDraft(), category: this.filterMode, subcategory: this.subFilter ?? '' }
      : { ...this.emptyDraft(), category: this.categories[0] ?? '' };
    this.draft.location = this.locationFilter ?? '';
    // Aucune catégorie encore : la fiche demande d'en saisir une (les noms d'origine sont proposés)
    this.customCategory = !this.draft.category;
    this.customSubcategory = this.customCategory;
    this.modalOpen = true;
  }

  openEditModal(item: StockItem): void {
    this.editingId = item.id;
    this.customCategory = false;
    this.customSubcategory = false;
    this.draft = {
      name: item.name,
      category: item.category || 'Autre',
      subcategory: item.subcategory || '',
      quantity: item.quantity,
      unit: item.unit || 'unités',
      minQuantity: item.minQuantity,
      location: item.location || '',
      borrowedBy: item.borrowedBy || '',
      borrowedSince: item.borrowedSince || '',
      notes: item.notes || ''
    };
    this.modalOpen = true;
  }

  closeModal(): void {
    this.modalOpen = false;
    this.editingId = undefined;
  }

  onBorrowedByChange(val: string): void {
    this.draft.borrowedBy = val;
    if (val.trim() && !this.draft.borrowedSince) {
      this.draft.borrowedSince = todayIso();
    } else if (!val.trim()) {
      this.draft.borrowedSince = '';
    }
  }

  saveDraft(): void {
    if (!this.canEdit || this.saving || !this.draft.name.trim()) {
      return;
    }
    this.saving = true;
    const payload: StockItemPayload = {
      name: this.draft.name.trim(),
      category: this.draft.category.trim() || 'Autre',
      subcategory: this.draft.subcategory.trim(),
      quantity: Math.max(0, Math.trunc(Number(this.draft.quantity) || 0)),
      unit: this.draft.unit.trim() || 'unités',
      minQuantity: Math.max(0, Math.trunc(Number(this.draft.minQuantity) || 0)),
      location: this.draft.location.trim(),
      borrowedBy: this.draft.borrowedBy.trim(),
      borrowedSince: this.draft.borrowedBy.trim() ? (this.draft.borrowedSince || todayIso()) : null,
      notes: this.draft.notes.trim()
    };

    const req$ = this.editingId != null
      ? this.api.updateFestivalStockItem(this.editingId, payload)
      : this.api.createFestivalStockItem(payload);

    req$.subscribe({
      next: (saved) => {
        this.saving = false;
        const wasEdit = this.editingId != null;
        this.closeModal();
        if (wasEdit) {
          this.replaceItem(saved);
          this.state.showToast('Article enregistré');
        } else {
          this.items = [...this.items, saved];
          this.sortItems();
          this.invalidate();
          this.state.showToast('Article ajouté au stock de la fête');
        }
        this.loadCategories();
      },
      error: (e: HttpErrorResponse) => {
        this.saving = false;
        this.state.onWriteError(e);
      }
    });
  }

  duplicateCurrent(): void {
    if (this.editingId == null || !this.canEdit || this.saving) {
      return;
    }
    const baseName = this.draft.name.trim();
    if (!baseName) {
      return;
    }
    this.saving = true;
    const payload: StockItemPayload = {
      name: `${baseName} (copie)`,
      category: this.draft.category.trim() || 'Autre',
      subcategory: this.draft.subcategory.trim(),
      quantity: Math.max(0, Math.trunc(Number(this.draft.quantity) || 0)),
      unit: this.draft.unit.trim() || 'unités',
      minQuantity: Math.max(0, Math.trunc(Number(this.draft.minQuantity) || 0)),
      location: this.draft.location.trim(),
      borrowedBy: '',
      borrowedSince: null,
      notes: this.draft.notes.trim()
    };
    this.api.createFestivalStockItem(payload).subscribe({
      next: (created) => {
        this.saving = false;
        this.items = [...this.items, created];
        this.sortItems();
        this.invalidate();
        this.openEditModal(created);
        this.state.showToast('Article dupliqué');
        this.loadCategories();
      },
      error: (e: HttpErrorResponse) => {
        this.saving = false;
        this.state.onWriteError(e);
      }
    });
  }

  deleteCurrent(): void {
    if (this.editingId == null || !this.canDelete) {
      return;
    }
    const id = this.editingId;
    const name = this.draft.name;
    if (!window.confirm(`Supprimer l'article « ${name} » du stock de la fête ?`)) {
      return;
    }
    this.saving = true;
    this.api.deleteFestivalStockItem(id).subscribe({
      next: () => {
        this.saving = false;
        this.closeModal();
        this.items = this.items.filter((it) => it.id !== id);
        this.invalidate();
        this.state.showToast('Article supprimé');
        this.loadCategories();
      },
      error: (e: HttpErrorResponse) => {
        this.saving = false;
        this.state.onWriteError(e);
      }
    });
  }

  private replaceItem(updated: StockItem): void {
    this.items = this.items.map((it) => (it.id === updated.id ? updated : it));
    this.sortItems();
    this.invalidate();
  }

  /** Identifiants des articles affichés (glisser-déposer de la liste). */
  get visibleIds(): string[] {
    this.recomputeIfNeeded();
    return this.cachedVisibleIds;
  }

  /** Glisser-déposer : nouvel ordre des articles affichés, enregistré pour tous. */
  reorderVisible(order: string[]): void {
    if (!this.canEdit) {
      return;
    }
    const ids = mergeVisibleOrder(this.items.map((it) => it.id), order.map(Number));
    const byId = new Map(this.items.map((it) => [it.id, it]));
    // Affichage immédiat ; la liste du serveur confirme ensuite
    this.items = ids.map((id) => byId.get(id)!).filter(Boolean);
    this.invalidate();
    this.api.reorderFestivalStocks(ids).subscribe({
      next: (rows) => {
        this.items = rows ?? [];
        this.invalidate();
      },
      error: (e: HttpErrorResponse) => {
        this.state.onWriteError(e);
        this.loadStocks(false);
      }
    });
  }

  /** Ordre choisi par glisser-déposer d'abord, sinon par catégorie, sous-catégorie puis nom (comme le serveur). */
  private sortItems(): void {
    this.items.sort((a, b) =>
      Number(a.displayOrder == null) - Number(b.displayOrder == null)
      || (a.displayOrder ?? 0) - (b.displayOrder ?? 0)
      || a.category.localeCompare(b.category, 'fr', { sensitivity: 'base' })
      || (a.subcategory ?? '').localeCompare(b.subcategory ?? '', 'fr', { sensitivity: 'base' })
      || a.name.localeCompare(b.name, 'fr', { sensitivity: 'base' })
      || a.id - b.id
    );
  }

  private invalidate(): void {
    this.dirty = true;
    this.subSuggestionsKey = undefined;
    // Une catégorie de la liste reste un filtre même sans article ; une catégorie disparue ramène à « Tous »
    if (this.categoryFilterActive && !(this.managedCategories?.includes(this.filterMode)
        || this.items.some((it) => it.category === this.filterMode))) {
      this.filterMode = 'all';
    }
    if (this.subFilter !== null
        && !(this.categoryFilterActive && this.items.some((it) => it.category === this.filterMode && it.subcategory === this.subFilter))) {
      this.subFilter = null;
    }
  }

  private recomputeIfNeeded(): void {
    if (!this.dirty) {
      return;
    }
    this.dirty = false;
    const cats = new Set<string>();
    for (const it of this.items) {
      if (it.category?.trim()) {
        cats.add(it.category.trim());
      }
    }
    const used = [...cats].sort((a, b) => a.localeCompare(b, 'fr', { sensitivity: 'base' }));
    // Catégories de la liste du serveur, dans leur ordre ; puis celles d'articles écrits depuis (ordre alphabétique)
    const managed = this.managedCategories;
    this.cachedCategories = managed ? [...managed, ...used.filter((c) => !managed.includes(c))] : used;
    const listed = new Set(this.cachedCategories.map((c) => c.toLowerCase()));
    this.cachedSuggestions = this.defaultCategories.filter((c) => !listed.has(c.toLowerCase()));

    const subCounts = new Map<string, number>();
    if (this.categoryFilterActive) {
      for (const it of this.items) {
        if (it.category === this.filterMode && it.subcategory?.trim()) {
          subCounts.set(it.subcategory, (subCounts.get(it.subcategory) ?? 0) + 1);
        }
      }
    }
    this.cachedSubcategories = [...subCounts.entries()]
      .map(([name, count]) => ({ name, count }))
      .sort((a, b) => a.name.localeCompare(b.name, 'fr', { sensitivity: 'base' }));

    const q = this.searchQuery.trim().toLowerCase();
    this.cachedVisible = this.items.filter((it) => {
      if (this.locationFilter !== null && (it.location ?? '') !== this.locationFilter) return false;
      if (this.filterMode === 'low' && !it.lowStock) return false;
      if (this.filterMode === 'borrowed' && !it.borrowedBy?.trim()) return false;
      if (this.categoryFilterActive && it.category !== this.filterMode) {
        return false;
      }
      if (this.subFilter !== null && it.subcategory !== this.subFilter) return false;
      if (!q) return true;
      return (
        it.name.toLowerCase().includes(q) ||
        it.category.toLowerCase().includes(q) ||
        (it.subcategory ?? '').toLowerCase().includes(q) ||
        it.location.toLowerCase().includes(q) ||
        it.borrowedBy.toLowerCase().includes(q) ||
        it.notes.toLowerCase().includes(q)
      );
    });
    this.cachedVisibleIds = this.cachedVisible.map((it) => String(it.id));
  }

  private emptyDraft() {
    return {
      name: '',
      // Choisie à l'ouverture de la fiche (openNewModal) : catégorie filtrée, sinon première de la liste
      category: '',
      subcategory: '',
      quantity: 1,
      unit: 'unités',
      minQuantity: 0,
      location: '',
      borrowedBy: '',
      borrowedSince: '',
      notes: ''
    };
  }
}
