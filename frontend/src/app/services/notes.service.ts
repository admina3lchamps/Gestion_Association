import { Injectable } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { Subject } from 'rxjs';
import { PlanningApiService } from './planning-api.service';
import { AppStateService } from './app-state.service';
import { NotePage, NoteSection } from '../models/planning.models';
import { LatestWrite } from '../utils/latest-write';
import { formatDateFr, todayIso } from '../utils/dates';

export interface NoteSearchHit {
  section: NoteSection;
  page: NotePage;
}

export interface NotePageNode {
  page: NotePage;
  depth: number;
  hasChildren: boolean;
  collapsed: boolean;
}

/**
 * Onglet « Notes » : bloc-notes partagé organisé en sections colorées, pages et sous-pages,
 * avec éditeur de texte enrichi complet.
 */
@Injectable({ providedIn: 'root' })
export class NotesService {
  readonly colors = ['#2563eb', '#059669', '#d97706', '#dc2626', '#7c3aed', '#0891b2', '#db2777', '#475569'];

  /** Émis chaque fois que la page active change ou est rechargée depuis le serveur (synchronise l'éditeur enrichi). */
  readonly pageLoaded = new Subject<string>();

  sections: NoteSection[] = [];
  loading = false;
  saving = false;
  /** Création d'une section ou d'une page en cours : boutons désactivés (pas de double envoi) */
  sectionSaving = false;
  pageCreating = false;

  activeSectionId?: number;
  activePageId?: number;
  /** Smartphone : true lorsque l'utilisateur consulte / édite une page, false sur la liste des pages */
  mobilePageOpen = false;
  /** Identifiants des pages parentes repliées dans l'arborescence */
  collapsedPageIds = new Set<number>();

  /** Recherche transversale dans toutes les sections et pages */
  searchQuery = '';

  /** Brouillon de la page ouverte */
  pageTitleDraft = '';
  pageBodyDraft = '';
  pageInitialHtml = '';
  pageSectionIdDraft?: number;
  pageParentIdDraft: number | null = null;

  constructor(
    private api: PlanningApiService,
    private state: AppStateService
  ) {}

  get canEdit(): boolean {
    return !!this.state.me && !this.state.readOnlyView && !this.state.readOnlyBlocked;
  }

  get canDelete(): boolean {
    return this.state.isBureau && this.canEdit;
  }

  get activeSection(): NoteSection | undefined {
    return this.sections.find((s) => s.id === this.activeSectionId) ?? this.sections[0];
  }

  get activePage(): NotePage | undefined {
    for (const s of this.sections) {
      const found = s.pages.find((p) => p.id === this.activePageId);
      if (found) {
        return found;
      }
    }
    return undefined;
  }

  /** Pages de la section active. */
  get activePages(): NotePage[] {
    return this.activeSection?.pages ?? [];
  }

  /** Arborescence ordonnée (pages principales + sous-pages indentées) de la section active. */
  get activePageTree(): NotePageNode[] {
    const pages = this.activePages;
    if (!pages.length) {
      return [];
    }
    const idsInSection = new Set(pages.map((p) => p.id));
    const childrenMap = new Map<number | null, NotePage[]>();
    for (const p of pages) {
      const parentKey = p.parentPageId != null && idsInSection.has(p.parentPageId) && p.parentPageId !== p.id
        ? p.parentPageId
        : null;
      const list = childrenMap.get(parentKey) ?? [];
      list.push(p);
      childrenMap.set(parentKey, list);
    }
    const result: NotePageNode[] = [];
    const visited = new Set<number>();
    const walk = (parentId: number | null, depth: number): void => {
      for (const p of childrenMap.get(parentId) ?? []) {
        if (visited.has(p.id)) {
          continue;
        }
        visited.add(p.id);
        const kids = childrenMap.get(p.id) ?? [];
        const collapsed = this.collapsedPageIds.has(p.id);
        result.push({ page: p, depth, hasChildren: kids.length > 0, collapsed });
        if (kids.length > 0 && !collapsed) {
          walk(p.id, depth + 1);
        }
      }
    };
    walk(null, 0);
    // Sécurité contre un cycle éventuel : toute page non visitée est ajoutée à la racine
    for (const p of pages) {
      if (!visited.has(p.id)) {
        result.push({ page: p, depth: 0, hasChildren: false, collapsed: false });
      }
    }
    return result;
  }

  /** Pages pouvant servir de page parente pour la page active (exclut la page elle-même et ses sous-pages). */
  get availableParentPages(): NotePage[] {
    const current = this.activePage;
    const targetSecId = this.pageSectionIdDraft ?? current?.sectionId;
    const sec = this.sections.find((s) => s.id === targetSecId);
    if (!sec) {
      return [];
    }
    if (!current || sec.id !== current.sectionId) {
      return sec.pages;
    }
    const excluded = new Set<number>([current.id]);
    let added = true;
    while (added) {
      added = false;
      for (const p of sec.pages) {
        if (p.parentPageId != null && excluded.has(p.parentPageId) && !excluded.has(p.id)) {
          excluded.add(p.id);
          added = true;
        }
      }
    }
    return sec.pages.filter((p) => !excluded.has(p.id));
  }

  toggleCollapse(pageId: number, event?: Event): void {
    event?.stopPropagation();
    if (this.collapsedPageIds.has(pageId)) {
      this.collapsedPageIds.delete(pageId);
    } else {
      this.collapsedPageIds.add(pageId);
    }
  }

  private hitsCache: { sections: NoteSection[]; query: string; hits: NoteSearchHit[] } = { sections: [], query: '', hits: [] };

  /**
   * Résultats de recherche sur toutes les sections et pages. Le même tableau est rendu tant que ni la recherche ni les
   * notes ne changent : la liste affichée n'est pas recréée à chaque rafraîchissement (clic perdu sous Firefox), et le
   * texte des pages (photos comprises) n'est pas reparcouru.
   */
  get searchHits(): NoteSearchHit[] {
    const q = this.searchQuery.trim().toLowerCase();
    if (!q) {
      return [];
    }
    if (this.hitsCache.sections === this.sections && this.hitsCache.query === q) {
      return this.hitsCache.hits;
    }
    const hits: NoteSearchHit[] = [];
    for (const section of this.sections) {
      for (const page of section.pages) {
        const plainBody = NotesService.stripHtml(page.body ?? '').toLowerCase();
        if (page.title.toLowerCase().includes(q) || plainBody.includes(q) || section.name.toLowerCase().includes(q)) {
          hits.push({ section, page });
        }
      }
    }
    this.hitsCache = { sections: this.sections, query: q, hits };
    return hits;
  }

  /** Indique si le brouillon de la page ouverte comporte des modifications non enregistrées. */
  get pageDirty(): boolean {
    const p = this.activePage;
    if (!p) {
      return false;
    }
    const origParent = p.parentPageId ?? null;
    return this.pageTitleDraft !== p.title
      || this.pageBodyDraft !== this.pageInitialHtml
      || (this.pageSectionIdDraft !== undefined && this.pageSectionIdDraft !== p.sectionId)
      || this.pageParentIdDraft !== origParent;
  }

  /** Identifiants des pages affichées dans l'arborescence (glisser-déposer). */
  get pageTreeIds(): string[] {
    return this.activePageTree.map((n) => String(n.page.id));
  }

  /**
   * Glisser-déposer d'une page sur une autre : elle prend sa place, au même niveau que la page visée (une sous-page
   * lâchée parmi les pages principales devient une page principale, et inversement) ; ses sous-pages la suivent.
   */
  movePage(move: { id: string; targetId: string }): void {
    const section = this.activeSection;
    const tree = this.activePageTree;
    const from = tree.findIndex((n) => n.page.id === Number(move.id));
    const to = tree.findIndex((n) => n.page.id === Number(move.targetId));
    if (!this.canEdit || !section || from < 0 || to < 0 || from === to) {
      return;
    }
    const moved = tree[from].page;
    const target = tree[to].page;
    const inSection = new Set(section.pages.map((p) => p.id));
    const parentOf = (p: NotePage): number | null =>
      p.parentPageId != null && inSection.has(p.parentPageId) ? p.parentPageId : null;
    // Une page ne peut pas être déposée parmi ses propres sous-pages
    for (let p: NotePage | undefined = target; p; p = section.pages.find((x) => x.id === parentOf(p!))) {
      if (p.id === moved.id) {
        this.state.showToast('Une page ne peut pas être déplacée dans ses propres sous-pages');
        return;
      }
    }
    const parentId = parentOf(target);
    const siblings = section.pages.filter((p) => parentOf(p) === parentId && p.id !== moved.id).map((p) => p.id);
    const targetIndex = siblings.indexOf(target.id);
    // Déplacée vers le bas : après la page visée ; vers le haut : avant
    siblings.splice(from < to ? targetIndex + 1 : targetIndex, 0, moved.id);
    this.api.reorderNotePages(section.id, parentId, siblings).subscribe({
      // La page ouverte et son texte en cours de saisie sont conservés ; son niveau suit le déplacement, sauf si la
      // personne l'avait elle-même changé dans la fiche
      next: (sections) => {
        const parentUntouched = this.pageParentIdDraft === (this.activePage?.parentPageId ?? null);
        this.sections = sections;
        if (parentUntouched) {
          this.pageParentIdDraft = this.activePage?.parentPageId ?? null;
        }
      },
      error: (e: HttpErrorResponse) => this.state.onWriteError(e)
    });
  }

  /** Relectures numérotées : seule la réponse de la dernière s'applique. */
  private notesRequest = 0;

  loadNotes(preserveSelection = true): void {
    const request = ++this.notesRequest;
    this.loading = true;
    this.api.getNotes().subscribe({
      next: (sections) => {
        if (request !== this.notesRequest) {
          return;
        }
        this.loading = false;
        // Ordre des sections en cours d'enregistrement : sa réponse, plus récente, rendra toute la liste (appliquer
        // celle-ci remettrait un instant l'ordre d'avant)
        if (!this.sectionOrder.pending) {
          this.applySections(sections, preserveSelection);
        }
      },
      error: (e: HttpErrorResponse) => {
        if (request !== this.notesRequest) {
          return;
        }
        this.loading = false;
        this.state.onReadError(e);
      }
    });
  }

  private applySections(sections: NoteSection[], preserveSelection: boolean): void {
    // Texte en cours de saisie : conservé si la page reste ouverte (relecture après un changement de section,
    // la suppression d'une autre page, ou en revenant sur l'écran)
    const editing = preserveSelection && this.pageDirty ? this.activePageId : undefined;
    this.sections = sections;
    if (!sections.length) {
      this.activeSectionId = undefined;
      this.activePageId = undefined;
      this.syncPageDraft(undefined);
      return;
    }
    const targetSection = (preserveSelection && sections.find((s) => s.id === this.activeSectionId)) || sections[0];
    this.activeSectionId = targetSection.id;
    const keptPage = preserveSelection ? this.activePage : undefined;
    const targetPage = (keptPage && keptPage.sectionId === targetSection.id ? keptPage : undefined)
      ?? targetSection.pages[0];
    this.activePageId = targetPage?.id;
    if (targetPage && targetPage.id === editing) {
      return;
    }
    this.syncPageDraft(targetPage);
  }

  selectSection(section: NoteSection): void {
    if (!this.confirmDiscardPageChanges()) {
      return;
    }
    this.activeSectionId = section.id;
    const first = section.pages[0];
    this.activePageId = first?.id;
    this.mobilePageOpen = false;
    this.syncPageDraft(first);
  }

  selectPage(page: NotePage, sectionId?: number): void {
    if (page.id === this.activePageId && this.mobilePageOpen) {
      return;
    }
    if (!this.confirmDiscardPageChanges()) {
      return;
    }
    if (sectionId !== undefined) {
      this.activeSectionId = sectionId;
    } else {
      this.activeSectionId = page.sectionId;
    }
    this.activePageId = page.id;
    this.mobilePageOpen = true;
    this.syncPageDraft(page);
  }

  closeMobilePage(): void {
    if (!this.confirmDiscardPageChanges()) {
      return;
    }
    this.mobilePageOpen = false;
  }

  private syncPageDraft(page?: NotePage): void {
    this.pageTitleDraft = page?.title ?? '';
    const html = NotesService.toEditorHtml(page?.body ?? '');
    this.pageBodyDraft = html;
    this.pageInitialHtml = html;
    this.pageSectionIdDraft = page?.sectionId;
    this.pageParentIdDraft = page?.parentPageId ?? null;
    this.pageLoaded.next(html);
  }

  onSectionDraftChange(newSectionId: number): void {
    this.pageSectionIdDraft = newSectionId;
    if (this.activePage && newSectionId !== this.activePage.sectionId) {
      this.pageParentIdDraft = null;
    }
  }

  private confirmDiscardPageChanges(): boolean {
    return !this.pageDirty || window.confirm('Abandonner les modifications non enregistrées de cette page ?');
  }

  // ===== Fenêtre « Sections » : ajouter, renommer, colorer, ordonner en glissant, supprimer =====

  showSectionsModal = false;
  newSectionName = '';

  /** Ajoute une section en fin de liste (couleur suivante de la palette). */
  addSection(): void {
    const name = this.newSectionName.trim();
    if (!name || this.sectionSaving) {
      return;
    }
    this.sectionSaving = true;
    this.api.createNoteSection({ name, color: this.colors[this.sections.length % this.colors.length] }).subscribe({
      next: () => {
        this.sectionSaving = false;
        this.newSectionName = '';
        this.loadNotes(true);
      },
      error: (e: HttpErrorResponse) => {
        this.sectionSaving = false;
        this.state.onWriteError(e);
      }
    });
  }

  /** Renomme une section à la sortie du champ (nom vide ou inchangé : rien). */
  renameSection(section: NoteSection, input: HTMLInputElement): void {
    const name = input.value.trim();
    if (!name || name === section.name) {
      input.value = section.name;
      return;
    }
    this.api.updateNoteSection(section.id, { name, color: section.color }).subscribe({
      next: () => this.loadNotes(true),
      error: (e: HttpErrorResponse) => {
        input.value = section.name;
        this.state.onWriteError(e);
      }
    });
  }

  /** Couleur suivante de la palette pour la section. */
  cycleSectionColor(section: NoteSection): void {
    const color = this.colors[(this.colors.indexOf(section.color) + 1) % this.colors.length];
    this.api.updateNoteSection(section.id, { name: section.name, color }).subscribe({
      next: () => this.loadNotes(true),
      error: (e: HttpErrorResponse) => this.state.onWriteError(e)
    });
  }

  /** Identifiants des sections, dans l'ordre affiché (lignes à glisser de la fenêtre « Sections » ; tableau gardé). */
  get sectionIds(): string[] {
    if (this.sectionIdsOf !== this.sections) {
      this.sectionIdsOf = this.sections;
      this.cachedSectionIds = this.sections.map((s) => String(s.id));
    }
    return this.cachedSectionIds;
  }

  private sectionIdsOf?: NoteSection[];
  private cachedSectionIds: string[] = [];

  /** Glisser-déposer d'une section : nouvel ordre affiché aussitôt, enregistré pour tous en une seule action. */
  reorderSections(order: string[]): void {
    if (!this.canEdit) {
      return;
    }
    const byId = new Map(this.sections.map((s) => [String(s.id), s]));
    const sections = order.map((id) => byId.get(id)).filter((s): s is NoteSection => !!s);
    if (sections.length !== this.sections.length) {
      return;
    }
    this.sections = sections;
    // Une relecture partie avant ce déplacement rendrait l'ordre d'avant
    this.notesRequest++;
    this.sectionOrder.push(sections.map((s) => s.id));
  }

  /** Un enregistrement d'ordre à la fois ; flèche tenue enfoncée : seul le dernier ordre demandé part ensuite. */
  private readonly sectionOrder = new LatestWrite<number[], NoteSection[]>(
    (ids) => this.api.reorderNoteSections(ids),
    (rows) => this.applySections(rows ?? [], true),
    (e) => {
      this.state.onWriteError(e as HttpErrorResponse);
      this.loadNotes(true);
    }
  );

  deleteSection(section: NoteSection): void {
    const count = section.pages.length;
    const msg = count > 0
      ? `Supprimer la section « ${section.name} » et ses ${count} page(s) ?`
      : `Supprimer la section « ${section.name} » ?`;
    if (!window.confirm(msg)) {
      return;
    }
    this.api.deleteNoteSection(section.id).subscribe({
      next: () => {
        if (this.activeSectionId === section.id) {
          this.activeSectionId = undefined;
          this.activePageId = undefined;
        }
        this.state.showToast('Section supprimée');
        this.loadNotes(false);
      },
      error: (e: HttpErrorResponse) => this.state.onWriteError(e)
    });
  }

  // ===== Pages & sous-pages =====

  createNewPage(parentPageId: number | null = null, event?: Event): void {
    event?.stopPropagation();
    const section = this.activeSection;
    if (!section || !this.canEdit || this.pageCreating) {
      return;
    }
    if (!this.confirmDiscardPageChanges()) {
      return;
    }
    if (parentPageId != null) {
      this.collapsedPageIds.delete(parentPageId);
    }
    // Retiré seulement une fois la liste relue : jusque-là, la nouvelle page n'est pas encore affichée
    this.pageCreating = true;
    const title = parentPageId != null
      ? `Nouvelle sous-page (${formatDateFr(todayIso())})`
      : `Nouvelle page (${formatDateFr(todayIso())})`;
    this.api.createNotePage({ sectionId: section.id, parentPageId, title, body: '' }).subscribe({
      next: (created) => {
        this.activeSectionId = section.id;
        this.activePageId = created.id;
        this.mobilePageOpen = true;
        this.api.getNotes().subscribe({
          next: (sections) => {
            this.pageCreating = false;
            this.sections = sections;
            this.activeSectionId = created.sectionId;
            this.activePageId = created.id;
            this.syncPageDraft(created);
            this.state.showToast(parentPageId != null ? 'Sous-page ajoutée' : 'Page ajoutée');
          },
          error: (e: HttpErrorResponse) => {
            this.pageCreating = false;
            this.state.onReadError(e);
          }
        });
      },
      error: (e: HttpErrorResponse) => {
        this.pageCreating = false;
        this.state.onWriteError(e);
      }
    });
  }

  savePage(): void {
    const page = this.activePage;
    if (!page || !this.canEdit || this.saving) {
      return;
    }
    const title = this.pageTitleDraft.trim();
    if (!title) {
      this.state.showToast('Indiquez un titre pour la page');
      return;
    }
    this.saving = true;
    const targetSectionId = this.pageSectionIdDraft ?? page.sectionId;
    const parentPageId = targetSectionId !== page.sectionId ? null : this.pageParentIdDraft;
    this.api.updateNotePage(page.id, {
      sectionId: targetSectionId,
      parentPageId,
      clearParent: parentPageId == null,
      title,
      body: this.pageBodyDraft
    }).subscribe({
      next: (updated) => {
        this.saving = false;
        this.activeSectionId = updated.sectionId;
        this.activePageId = updated.id;
        this.api.getNotes().subscribe({
          next: (sections) => {
            this.sections = sections;
            this.syncPageDraft(updated);
            this.state.showToast('Note enregistrée');
          },
          error: (e: HttpErrorResponse) => this.state.onReadError(e)
        });
      },
      error: (e: HttpErrorResponse) => {
        this.saving = false;
        this.state.onWriteError(e);
      }
    });
  }

  deletePage(page: NotePage): void {
    const hasSubPages = this.activePages.some((p) => p.parentPageId === page.id);
    const msg = hasSubPages
      ? `Supprimer la page « ${page.title} » et toutes ses sous-pages ?`
      : `Supprimer la page « ${page.title} » ?`;
    if (!window.confirm(msg)) {
      return;
    }
    this.api.deleteNotePage(page.id).subscribe({
      next: () => {
        if (this.activePageId === page.id) {
          this.activePageId = undefined;
          this.mobilePageOpen = false;
        }
        this.state.showToast('Page supprimée');
        this.loadNotes(true);
      },
      error: (e: HttpErrorResponse) => this.state.onWriteError(e)
    });
  }

  /** Convertit un texte brut historique en HTML pour l'éditeur enrichi, ou retourne le HTML déjà formaté. */
  static toEditorHtml(raw: string): string {
    if (!raw) {
      return '';
    }
    if (/<\/?[a-z][\s\S]*>/i.test(raw)) {
      return raw;
    }
    return raw.split('\n').map((line) => {
      const checkMatch = /^\s*(?:[-*•]\s+)?(☐|☑|\[ \]|\[x\]|\[X\])\s*(.*)$/.exec(line);
      if (checkMatch) {
        const checked = checkMatch[1] === '☑' || checkMatch[1].toLowerCase() === '[x]';
        const text = NotesService.escapeHtml(checkMatch[2]);
        return `<div class="note-check-item${checked ? ' note-checked' : ''}" data-checked="${checked}">${checked ? '☑' : '☐'} ${text}</div>`;
      }
      const escaped = NotesService.escapeHtml(line);
      return `<p>${escaped || '<br>'}</p>`;
    }).join('');
  }

  static stripHtml(raw: string): string {
    if (!raw) {
      return '';
    }
    return raw.replace(/<[^>]+>/g, ' ').replace(/\s+/g, ' ').trim();
  }

  private static escapeHtml(text: string): string {
    return text
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;');
  }
}
