import { PluralPipe } from '../components/plural.pipe';
import { TileReorderDirective } from '../components/tile-reorder.directive';
import { RowSortDirective } from '../components/row-sort.directive';
import { AfterViewChecked, Component, ElementRef, HostListener, OnDestroy, OnInit, ViewChild, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { Subscription } from 'rxjs';
import { AppStateService } from '../services/app-state.service';
import { AppearanceService } from '../services/appearance.service';
import { NotePageNode, NotesService } from '../services/notes.service';
import { IconComponent } from '../components/icon.component';
import { FavoriteStarComponent } from '../components/favorite-star.component';
import { formatDateFr, todayIso } from '../utils/dates';
import { resizePhoto } from '../utils/photo';
import { localPrefs } from '../utils/storage';

/**
 * Onglet « Notes » : bloc-notes collaboratif intégré (sections colorées, pages, sous-pages et éditeur enrichi).
 */
@Component({
  selector: 'section[app-notes-tab]',
  host: { class: 'panel' },
  standalone: true,
  imports: [PluralPipe, FavoriteStarComponent, CommonModule, FormsModule, IconComponent, TileReorderDirective, RowSortDirective],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './notes-tab.component.html'
})
export class NotesTabComponent implements OnInit, AfterViewChecked, OnDestroy {
  protected readonly state = inject(AppStateService);
  protected readonly appearance = inject(AppearanceService);
  protected readonly notes = inject(NotesService);

  @ViewChild('richEditor') richEditorRef?: ElementRef<HTMLDivElement>;

  /** Nom d'une section d'après son identifiant (annonce de sa nouvelle place, fenêtre « Sections »). */
  readonly sectionLabel = (id: string): string => this.notes.sections.find((s) => String(s.id) === id)?.name ?? '';

  readonly fontFamilies = [
    { label: 'Police par défaut', value: '' },
    { label: 'Sans-serif (Arial)', value: 'Arial, Helvetica, sans-serif' },
    { label: 'Moderne (Verdana)', value: 'Verdana, Geneva, sans-serif' },
    { label: 'Compacte (Trebuchet)', value: 'Trebuchet MS, sans-serif' },
    { label: 'Classique (Georgia)', value: 'Georgia, serif' },
    { label: 'Sérif (Times)', value: 'Times New Roman, Times, serif' },
    { label: 'Code (Courier)', value: 'Courier New, monospace' }
  ];

  readonly blockFormats = [
    { label: 'Paragraphe', value: 'P' },
    { label: 'Titre 1', value: 'H1' },
    { label: 'Titre 2', value: 'H2' },
    { label: 'Sous-titre', value: 'H3' },
    { label: 'Citation', value: 'BLOCKQUOTE' },
    { label: 'Bloc de code', value: 'PRE' }
  ];

  readonly fontSizes = [
    { label: 'Petite', value: '2' },
    { label: 'Normale', value: '3' },
    { label: 'Moyenne', value: '4' },
    { label: 'Grande', value: '5' },
    { label: 'Très grande', value: '6' }
  ];

  readonly textColors = [
    '#0f172a', '#2563eb', '#059669', '#d97706', '#dc2626', '#7c3aed', '#0891b2', '#db2777', '#64748b'
  ];

  readonly highlightColors = [
    '#fef08a', '#bbf7d0', '#bfdbfe', '#fbcfe8', '#fed7aa', '#ddd6fe'
  ];

  selectedFont = '';
  selectedBlock = 'P';
  selectedSize = '3';
  activeTextColor = '#2563eb';
  activeHighlightColor = '#fef08a';
  colorPickerOpen: 'text' | 'highlight' | null = null;

  private savedRange: Range | null = null;
  private pageSub?: Subscription;
  private loadVersion = 1;
  private lastSyncedVersion = 0;
  private lastSyncedEl?: HTMLDivElement;

  ngOnInit(): void {
    this.pageSub = this.notes.pageLoaded.subscribe(() => {
      this.loadVersion++;
      this.savedRange = null;
    });
    if (this.notes.sections.length === 0 && !this.notes.loading) {
      this.notes.loadNotes();
    }
  }

  ngAfterViewChecked(): void {
    const el = this.richEditorRef?.nativeElement;
    if (!el) {
      this.lastSyncedEl = undefined;
      return;
    }
    if (el !== this.lastSyncedEl || this.lastSyncedVersion !== this.loadVersion) {
      el.innerHTML = this.notes.pageBodyDraft || '';
      this.lastSyncedEl = el;
      this.lastSyncedVersion = this.loadVersion;
    }
  }

  ngOnDestroy(): void {
    this.pageSub?.unsubscribe();
  }

  trackByNodeId = (_i: number, node: NotePageNode): number => node.page.id;

  /** Liste déroulante des sections (smartphone) : affiche la section choisie et quitte la recherche. */
  selectSectionById(id: number): void {
    const section = this.notes.sections.find((s) => s.id === id);
    if (section) {
      this.notes.searchQuery = '';
      this.notes.selectSection(section);
    }
  }

  @HostListener('document:click', ['$event'])
  onDocumentClick(event: MouseEvent): void {
    if (!this.colorPickerOpen) {
      return;
    }
    const target = event.target as HTMLElement | null;
    if (!target?.closest('.note-color-dropdown')) {
      this.colorPickerOpen = null;
    }
  }

  saveSelection(): void {
    const sel = window.getSelection();
    const editor = this.richEditorRef?.nativeElement;
    if (!sel || sel.rangeCount === 0 || !editor) {
      return;
    }
    const range = sel.getRangeAt(0);
    if (editor.contains(range.commonAncestorContainer)) {
      this.savedRange = range.cloneRange();
    }
  }

  private restoreSelection(): void {
    const editor = this.richEditorRef?.nativeElement;
    if (!editor) {
      return;
    }
    editor.focus();
    if (this.savedRange && editor.contains(this.savedRange.commonAncestorContainer)) {
      const sel = window.getSelection();
      if (sel) {
        sel.removeAllRanges();
        sel.addRange(this.savedRange);
      }
    }
  }

  onEditorInput(): void {
    const el = this.richEditorRef?.nativeElement;
    if (!el) {
      return;
    }
    this.notes.pageBodyDraft = el.innerHTML;
    this.saveSelection();
  }

  onEditorClick(event: MouseEvent): void {
    this.saveSelection();
    if (!this.notes.canEdit) {
      return;
    }
    const target = event.target as HTMLElement | null;
    const checkItem = target?.closest('.note-check-item') as HTMLElement | null;
    if (!checkItem) {
      return;
    }
    const rect = checkItem.getBoundingClientRect();
    if (event.clientX - rect.left <= 34) {
      event.preventDefault();
      const wasChecked = checkItem.getAttribute('data-checked') === 'true' || checkItem.classList.contains('note-checked');
      const nextChecked = !wasChecked;
      checkItem.setAttribute('data-checked', String(nextChecked));
      checkItem.classList.toggle('note-checked', nextChecked);
      const html = checkItem.innerHTML.replace(/^\s*(☐|☑)/, nextChecked ? '☑' : '☐');
      checkItem.innerHTML = html === checkItem.innerHTML ? `${nextChecked ? '☑' : '☐'} ${html}` : html;
      this.onEditorInput();
    }
  }

  onEditorKeydown(event: KeyboardEvent): void {
    if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 's') {
      event.preventDefault();
      if (this.notes.pageDirty) {
        this.notes.savePage();
      }
      return;
    }
    if (event.key === 'Enter' && !event.shiftKey) {
      const sel = window.getSelection();
      const node = sel?.anchorNode;
      const el = node instanceof HTMLElement ? node : node?.parentElement;
      const checkItem = el?.closest('.note-check-item') as HTMLElement | null;
      if (checkItem) {
        event.preventDefault();
        const plain = (checkItem.textContent ?? '').replace(/^[☐☑]\s*/, '').trim();
        if (!plain) {
          const p = document.createElement('p');
          p.innerHTML = '<br>';
          checkItem.replaceWith(p);
          this.placeCaretAtStart(p);
        } else {
          const next = document.createElement('div');
          next.className = 'note-check-item';
          next.setAttribute('data-checked', 'false');
          next.textContent = '☐ ';
          checkItem.after(next);
          this.placeCaretAtEnd(next);
        }
        this.onEditorInput();
      }
    }
  }

  private placeCaretAtStart(el: HTMLElement): void {
    const range = document.createRange();
    range.selectNodeContents(el);
    range.collapse(true);
    const sel = window.getSelection();
    sel?.removeAllRanges();
    sel?.addRange(range);
    this.savedRange = range.cloneRange();
  }

  private placeCaretAtEnd(el: HTMLElement): void {
    const range = document.createRange();
    range.selectNodeContents(el);
    range.collapse(false);
    const sel = window.getSelection();
    sel?.removeAllRanges();
    sel?.addRange(range);
    this.savedRange = range.cloneRange();
  }

  /** Barre de mise en forme dépliée (repliée par défaut ; choix mémorisé sur l'appareil, commun aux Notes et à l'e-mail groupé) */
  toolbarOpen = localPrefs.get('rteOpen') === '1';

  toggleToolbar(): void {
    this.toolbarOpen = !this.toolbarOpen;
    localPrefs.set('rteOpen', this.toolbarOpen ? '1' : '0');
  }

  private static readonly MAX_PAGE_BODY = 3_000_000;

  /**
   * Insère une photo de l'appareil à l'emplacement du curseur : réduite à 1280 px et convertie en JPEG, elle est incluse
   * dans le texte de la page (aucun fichier séparé).
   */
  insertPhoto(input: HTMLInputElement): void {
    const file = input.files?.[0];
    input.value = '';
    if (!file || !this.notes.canEdit) {
      return;
    }
    const page = this.notes.activePageId;
    resizePhoto(file).then((data) => {
      if (!this.richEditorRef?.nativeElement.isConnected || page !== this.notes.activePageId || !this.notes.canEdit) {
        return;
      }
      if ((this.notes.pageBodyDraft || '').length + data.length > NotesTabComponent.MAX_PAGE_BODY) {
        this.state.showToast('Cette page contient déjà trop de photos : ajoutez-la dans une autre page');
        return;
      }
      this.restoreSelection();
      document.execCommand('insertHTML', false, `<img src="${data}" alt="Photo"><p><br></p>`);
      this.onEditorInput();
    }, () => this.state.showToast('Cette image ne peut pas être lue'));
  }

  exec(command: string, value?: string, event?: Event): void {
    event?.preventDefault();
    if (!this.notes.canEdit) {
      return;
    }
    this.restoreSelection();
    document.execCommand('styleWithCSS', false, 'true');
    document.execCommand(command, false, value);
    this.onEditorInput();
  }

  applyFontFamily(font: string): void {
    if (!this.notes.canEdit) {
      return;
    }
    this.restoreSelection();
    document.execCommand('styleWithCSS', false, 'true');
    document.execCommand('fontName', false, font || 'inherit');
    this.onEditorInput();
  }

  applyBlockFormat(tag: string): void {
    if (!this.notes.canEdit) {
      return;
    }
    this.restoreSelection();
    document.execCommand('formatBlock', false, `<${tag}>`);
    this.onEditorInput();
  }

  applyFontSize(size: string): void {
    if (!this.notes.canEdit) {
      return;
    }
    this.restoreSelection();
    document.execCommand('styleWithCSS', false, 'false');
    document.execCommand('fontSize', false, size);
    this.onEditorInput();
  }

  toggleColorMenu(kind: 'text' | 'highlight', event: MouseEvent): void {
    event.preventDefault();
    event.stopPropagation();
    this.saveSelection();
    this.colorPickerOpen = this.colorPickerOpen === kind ? null : kind;
  }

  applyTextColor(color: string | null, event?: Event): void {
    event?.preventDefault();
    event?.stopPropagation();
    if (!this.notes.canEdit) {
      return;
    }
    this.restoreSelection();
    document.execCommand('styleWithCSS', false, 'true');
    if (color) {
      this.activeTextColor = color;
      document.execCommand('foreColor', false, color);
    } else {
      document.execCommand('foreColor', false, 'inherit');
    }
    this.colorPickerOpen = null;
    this.onEditorInput();
  }

  applyHighlight(color: string | null, event?: Event): void {
    event?.preventDefault();
    event?.stopPropagation();
    if (!this.notes.canEdit) {
      return;
    }
    this.restoreSelection();
    document.execCommand('styleWithCSS', false, 'true');
    if (color) {
      this.activeHighlightColor = color;
      if (!document.execCommand('hiliteColor', false, color)) {
        document.execCommand('backColor', false, color);
      }
    } else if (!document.execCommand('hiliteColor', false, 'transparent')) {
      document.execCommand('backColor', false, 'transparent');
    }
    this.colorPickerOpen = null;
    this.onEditorInput();
  }

  insertChecklist(event?: Event): void {
    event?.preventDefault();
    if (!this.notes.canEdit) {
      return;
    }
    this.restoreSelection();
    const sel = window.getSelection();
    const selectedText = sel?.toString().trim() || 'Élément à cocher';
    const html = `<div class="note-check-item" data-checked="false">☐ ${this.escapeHtml(selectedText)}</div>`;
    document.execCommand('insertHTML', false, html);
    this.onEditorInput();
  }

  insertTodayDate(event?: Event): void {
    event?.preventDefault();
    if (!this.notes.canEdit) {
      return;
    }
    this.restoreSelection();
    document.execCommand('insertHTML', false, `<strong>${formatDateFr(todayIso())}</strong> `);
    this.onEditorInput();
  }

  insertLink(event?: Event): void {
    event?.preventDefault();
    if (!this.notes.canEdit) {
      return;
    }
    this.saveSelection();
    const raw = window.prompt('Adresse du lien (https://… ou mailto:…) :', 'https://');
    if (!raw || !raw.trim() || raw.trim() === 'https://') {
      return;
    }
    const url = raw.trim();
    if (!/^(https?:\/\/|mailto:)/i.test(url)) {
      window.alert('L’adresse doit commencer par https://, http:// ou mailto:');
      return;
    }
    this.restoreSelection();
    const sel = window.getSelection();
    if (sel && !sel.isCollapsed) {
      document.execCommand('createLink', false, url);
    } else {
      const safe = this.escapeHtml(url);
      document.execCommand('insertHTML', false, `<a href="${safe}" target="_blank" rel="noopener noreferrer">${safe}</a>`);
    }
    this.onEditorInput();
  }

  private escapeHtml(text: string): string {
    return text
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;');
  }
}
