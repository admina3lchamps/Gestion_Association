import { Injectable } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { PlanningApiService } from './planning-api.service';
import { AppStateService } from './app-state.service';
import { AppearanceService } from './appearance.service';
import { StockItem, StockItemPayload } from '../models/planning.models';
import { todayIso } from '../utils/dates';
import { STOCK_CATEGORIES } from '../utils/stock-categories';
import { mergeVisibleOrder } from '../utils/reorder';

export type StockFilterMode = 'all' | 'low' | 'borrowed' | string;

/**
 * Onglet « Stocks » : suivi ultra-simple des stocks et du matériel de l'association.
 * Quantités ajustables, duplication, seuil « à racheter » avec liste de courses copiable,
 * lieu de rangement, suivi des prêts et navigation par geste sur smartphone.
 */
@Injectable({ providedIn: 'root' })
export class StocksService {
  /** Valeur de l'option « Nouvelle catégorie… » / « Nouvelle sous-catégorie… » des listes de la fiche */
  static readonly CUSTOM = '__custom__';
  readonly customValue = StocksService.CUSTOM;
  /** Catégories proposées et leurs sous-catégories (d'autres peuvent être ajoutées depuis la fiche). */
  readonly categoryTree = STOCK_CATEGORIES;
  readonly defaultCategories = this.categoryTree.map((c) => c.name);
  /** Fiche : saisie libre d'une nouvelle catégorie / sous-catégorie à la place de la liste */
  customCategory = false;
  customSubcategory = false;

  items: StockItem[] = [];
  loading = false;
  loaded = false;
  saving = false;

  filterMode: StockFilterMode = 'all';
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

  /** Lien de téléchargement du classeur Excel du stock */
  get exportUrl(): string {
    return this.api.stocksExportUrl;
  }

  exportingToSharePoint = false;

  /**
   * Bureau : dépose le classeur Excel du stock dans le dossier SharePoint « Stocks », après confirmation ; le fichier
   * « Stocks.xlsx » déjà présent est remplacé.
   */
  exportToSharePoint(): void {
    if (!this.canExport || this.exportingToSharePoint) {
      return;
    }
    if (!window.confirm('Exporter le stock vers SharePoint ?\n\n'
      + 'Le fichier « Stocks.xlsx » du dossier « Stocks » sera remplacé s\'il existe déjà.')) {
      return;
    }
    this.exportingToSharePoint = true;
    this.api.exportStocksToSharePoint().subscribe({
      next: (r) => {
        this.exportingToSharePoint = false;
        this.state.showToast(`Export déposé dans SharePoint › ${r.folder} : ${r.name}`);
      },
      error: (e: HttpErrorResponse) => {
        this.exportingToSharePoint = false;
        this.state.onWriteError(e);
      }
    });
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

  /** Catégories de la liste de la fiche : catégories proposées, puis celles déjà utilisées et celle de l'article. */
  get categoryOptions(): string[] {
    const set = new Set<string>(this.defaultCategories);
    for (const c of this.categories) {
      set.add(c);
    }
    if (!this.customCategory && this.draft.category.trim()) {
      set.add(this.draft.category.trim());
    }
    return [...set];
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
    if (value === StocksService.CUSTOM) {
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
    this.customSubcategory = value === StocksService.CUSTOM;
    this.draft.subcategory = this.customSubcategory ? '' : value;
  }

  /** Retour à la liste des catégories (saisie libre abandonnée). */
  cancelCustomCategory(): void {
    this.customCategory = false;
    this.customSubcategory = false;
    this.draft.category = this.defaultCategories[0];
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

  loadStocks(onlyIfEmpty = true): void {
    if (onlyIfEmpty && this.loaded) {
      return;
    }
    this.loading = true;
    this.api.getStocks().subscribe({
      next: (rows) => {
        this.items = rows ?? [];
        this.loaded = true;
        this.loading = false;
        this.invalidate();
      },
      error: (e: HttpErrorResponse) => {
        this.loading = false;
        this.state.onWriteError(e);
      }
    });
  }

  setFilter(mode: StockFilterMode): void {
    this.filterMode = mode;
    this.subFilter = null;
    this.invalidate();
  }

  /** Arrivée sur l'écran : tous les articles, recherche vide. */
  resetFilters(): void {
    this.filterMode = 'all';
    this.subFilter = null;
    this.searchQuery = '';
    this.invalidate();
  }

  setSubFilter(sub: string | null): void {
    this.subFilter = sub;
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
      this.state.org.shortName ? `🛒 Liste à racheter — ${this.state.org.shortName} :` : '🛒 Liste à racheter :',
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
    this.customCategory = false;
    this.customSubcategory = false;
    this.draft = this.categoryFilterActive
      ? { ...this.emptyDraft(), category: this.filterMode, subcategory: this.subFilter ?? '' }
      : this.emptyDraft();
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
      ? this.api.updateStockItem(this.editingId, payload)
      : this.api.createStockItem(payload);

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
          this.state.showToast('Article ajouté au stock');
        }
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
    this.api.createStockItem(payload).subscribe({
      next: (created) => {
        this.saving = false;
        this.items = [...this.items, created];
        this.sortItems();
        this.invalidate();
        this.openEditModal(created);
        this.state.showToast('Article dupliqué');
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
    if (!window.confirm(`Supprimer l'article « ${name} » du stock ?`)) {
      return;
    }
    this.saving = true;
    this.api.deleteStockItem(id).subscribe({
      next: () => {
        this.saving = false;
        this.closeModal();
        this.items = this.items.filter((it) => it.id !== id);
        this.invalidate();
        this.state.showToast('Article supprimé');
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
    this.api.reorderStocks(ids).subscribe({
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
    if (this.categoryFilterActive) {
      const hasCat = this.items.some((it) => it.category === this.filterMode);
      if (!hasCat) {
        this.filterMode = 'all';
      }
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
    this.cachedCategories = [...cats].sort((a, b) => a.localeCompare(b, 'fr', { sensitivity: 'base' }));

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
      category: 'Boissons',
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
