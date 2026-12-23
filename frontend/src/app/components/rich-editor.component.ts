import { IconComponent } from './icon.component';
import { AfterViewInit, Component, ElementRef, EventEmitter, HostListener, Input, OnChanges, Output, ViewChild, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { formatDateFr, todayIso } from '../utils/dates';
import { localPrefs } from '../utils/storage';

/**
 * Éditeur de texte mis en forme : même barre d'outils que les Notes (styles, police, taille, gras, couleurs, listes,
 * retrait, lien, séparateur, date) et zone de saisie. Utilisé par l'e-mail groupé du bureau ; le texte (HTML) est nettoyé
 * par le serveur avant l'envoi. `[(html)]` : contenu ; le vider de l'extérieur vide la zone de saisie.
 */
@Component({
  selector: 'app-rich-editor',
  standalone: true,
  imports: [IconComponent, CommonModule, FormsModule],
  template: `
    <div class="rte-collapsed">
      <button type="button" class="note-rte-btn rte-toggle" (click)="toggleToolbar()" [attr.aria-expanded]="toolbarOpen">
        <span aria-hidden="true">Aa</span> Mise en forme <span aria-hidden="true"><app-icon class="sm" [name]="toolbarOpen ? 'chev-up' : 'chev-down'"></app-icon></span></button>
    </div>
    <div class="note-rte-toolbar" *ngIf="toolbarOpen" role="toolbar" aria-label="Mise en forme du texte">
      <div class="note-rte-group">
        <button type="button" class="note-rte-btn" (mousedown)="exec('undo', $event)" title="Annuler (Ctrl+Z)" aria-label="Annuler"><app-icon class="sm" name="undo"></app-icon></button>
        <button type="button" class="note-rte-btn" (mousedown)="exec('redo', $event)" title="Rétablir (Ctrl+Y)" aria-label="Rétablir"><app-icon class="sm" name="redo"></app-icon></button>
      </div>
      <div class="note-rte-group">
        <select class="note-rte-select" [(ngModel)]="block" (focus)="saveSelection()" (ngModelChange)="exec('formatBlock', undefined, '<' + $event + '>')"
                aria-label="Style de paragraphe" title="Style de paragraphe">
          <option *ngFor="let b of blockFormats" [value]="b.value">{{ b.label }}</option>
        </select>
        <select class="note-rte-select" [(ngModel)]="font" (focus)="saveSelection()" (ngModelChange)="exec('fontName', undefined, $event || 'inherit')"
                aria-label="Police d'écriture" title="Police d'écriture">
          <option *ngFor="let f of fontFamilies" [value]="f.value">{{ f.label }}</option>
        </select>
        <select class="note-rte-select note-rte-select-sm" [(ngModel)]="size" (focus)="saveSelection()" (ngModelChange)="exec('fontSize', undefined, $event, false)"
                aria-label="Taille du texte" title="Taille du texte">
          <option *ngFor="let sz of fontSizes" [value]="sz.value">{{ sz.label }}</option>
        </select>
      </div>
      <div class="note-rte-group">
        <button type="button" class="note-rte-btn" (mousedown)="exec('bold', $event)" title="Gras (Ctrl+B)" aria-label="G Gras"><strong>G</strong></button>
        <button type="button" class="note-rte-btn" (mousedown)="exec('italic', $event)" title="Italique (Ctrl+I)" aria-label="I Italique"><em>I</em></button>
        <button type="button" class="note-rte-btn" (mousedown)="exec('underline', $event)" title="Souligné (Ctrl+U)" aria-label="S Souligné"><u>S</u></button>
        <button type="button" class="note-rte-btn" (mousedown)="exec('strikeThrough', $event)" title="Barré" aria-label="B Barré"><s>B</s></button>
      </div>
      <div class="note-rte-group">
        <div class="note-color-dropdown" *ngFor="let kind of colorKinds">
          <button type="button" class="note-rte-btn note-rte-color-btn" (mousedown)="toggleColors(kind, $event)"
                  [title]="kind === 'text' ? 'Couleur du texte' : 'Surligner le texte'" [attr.aria-label]="kind === 'text' ? 'A Couleur du texte' : 'ab Surligner le texte'">
            <ng-container *ngIf="kind === 'text'"><span class="note-color-letter">A</span><span class="note-color-bar" [style.background]="textColor" aria-hidden="true"></span></ng-container>
            <span class="note-highlight-sample" *ngIf="kind === 'highlight'" [style.background]="highlightColor">ab</span>
          </button>
          <div class="note-color-popover" *ngIf="colorsOpen === kind">
            <div class="note-color-grid">
              <button type="button" *ngFor="let c of kind === 'text' ? textColors : highlightColors" class="note-color-dot" [style.background]="c"
                      (mousedown)="applyColor(kind, c, $event)" [attr.aria-label]="'Couleur ' + c"></button>
            </div>
            <div class="note-color-actions">
              <button type="button" class="btn-link-reset" (mousedown)="applyColor(kind, null, $event)">{{ kind === 'text' ? 'Par défaut' : 'Aucun' }}</button>
            </div>
          </div>
        </div>
      </div>
      <div class="note-rte-group">
        <button type="button" class="note-rte-btn" (mousedown)="exec('justifyLeft', $event)" title="Aligner à gauche" aria-label="Aligner à gauche"><span aria-hidden="true"><app-icon class="sm" name="align-left"></app-icon></span></button>
        <button type="button" class="note-rte-btn" (mousedown)="exec('justifyCenter', $event)" title="Centrer" aria-label="Centrer"><span aria-hidden="true"><app-icon class="sm" name="align-center"></app-icon></span></button>
        <button type="button" class="note-rte-btn" (mousedown)="exec('insertUnorderedList', $event)" title="Liste à puces" aria-label="• Liste à puces">• Liste</button>
        <button type="button" class="note-rte-btn" (mousedown)="exec('insertOrderedList', $event)" title="Liste numérotée" aria-label="1. Liste numérotée">1. Liste</button>
        <button type="button" class="note-rte-btn" (mousedown)="exec('outdent', $event)" title="Diminuer le retrait" aria-label="Diminuer le retrait"><span aria-hidden="true"><app-icon class="sm" name="outdent"></app-icon></span></button>
        <button type="button" class="note-rte-btn" (mousedown)="exec('indent', $event)" title="Augmenter le retrait" aria-label="Augmenter le retrait"><span aria-hidden="true"><app-icon class="sm" name="indent"></app-icon></span></button>
      </div>
      <div class="note-rte-group">
        <button type="button" class="note-rte-btn" (mousedown)="insertLink($event)" title="Insérer un lien" aria-label="Insérer un lien"><span aria-hidden="true"><app-icon class="sm" name="link"></app-icon></span></button>
        <button type="button" class="note-rte-btn" (mousedown)="exec('unlink', $event)" title="Supprimer le lien" aria-label="Supprimer le lien"><span aria-hidden="true"><app-icon class="sm" name="unlink"></app-icon></span></button>
        <button type="button" class="note-rte-btn" (mousedown)="exec('insertHorizontalRule', $event)" title="Ligne de séparation" aria-label="Ligne de séparation"><span aria-hidden="true"><app-icon class="sm" name="minus"></app-icon></span></button>
        <button type="button" class="note-rte-btn" (mousedown)="insertDate($event)" title="Insérer la date du jour" aria-label="Date du jour"><span aria-hidden="true"><app-icon class="sm" name="calendar"></app-icon></span></button>
        <button type="button" class="note-rte-btn" (mousedown)="exec('removeFormat', $event)" title="Effacer la mise en forme" aria-label="Effacer la mise en forme"><span aria-hidden="true"><app-icon class="sm" name="erase"></app-icon></span></button>
      </div>
    </div>
    <div #editor class="notes-rich-editor rich-editor-area" contenteditable="true" role="textbox" aria-multiline="true" [attr.aria-label]="ariaLabel"
         [attr.data-placeholder]="placeholder" (input)="onInput()" (keyup)="saveSelection()" (mouseup)="saveSelection()" (blur)="saveSelection()"></div>`,
  changeDetection: ChangeDetectionStrategy.Eager,
  styles: [`:host { display: block; }`]
})
export class RichEditorComponent implements AfterViewInit, OnChanges {
  @Input() html = '';
  @Output() readonly htmlChange = new EventEmitter<string>();
  @Input() ariaLabel = 'Texte';
  @Input() placeholder = '';
  @ViewChild('editor') editorRef?: ElementRef<HTMLDivElement>;

  readonly blockFormats = [
    { label: 'Paragraphe', value: 'P' }, { label: 'Titre 1', value: 'H1' }, { label: 'Titre 2', value: 'H2' },
    { label: 'Sous-titre', value: 'H3' }, { label: 'Citation', value: 'BLOCKQUOTE' }
  ];
  readonly fontFamilies = [
    { label: 'Police par défaut', value: '' }, { label: 'Sans-serif (Arial)', value: 'Arial, Helvetica, sans-serif' },
    { label: 'Moderne (Verdana)', value: 'Verdana, Geneva, sans-serif' }, { label: 'Classique (Georgia)', value: 'Georgia, serif' },
    { label: 'Sérif (Times)', value: 'Times New Roman, Times, serif' }, { label: 'Code (Courier)', value: 'Courier New, monospace' }
  ];
  readonly fontSizes = [
    { label: 'Petite', value: '2' }, { label: 'Normale', value: '3' }, { label: 'Moyenne', value: '4' },
    { label: 'Grande', value: '5' }, { label: 'Très grande', value: '6' }
  ];
  readonly textColors = ['#0f172a', '#2563eb', '#059669', '#d97706', '#dc2626', '#7c3aed', '#0891b2', '#db2777', '#64748b'];
  readonly highlightColors = ['#fef08a', '#bbf7d0', '#bfdbfe', '#fbcfe8', '#fed7aa', '#ddd6fe'];
  readonly colorKinds: ('text' | 'highlight')[] = ['text', 'highlight'];

  /** Barre de mise en forme dépliée (repliée par défaut ; choix mémorisé sur l'appareil, commun aux Notes et à l'e-mail groupé) */
  toolbarOpen = localPrefs.get('rteOpen') === '1';

  toggleToolbar(): void {
    this.toolbarOpen = !this.toolbarOpen;
    localPrefs.set('rteOpen', this.toolbarOpen ? '1' : '0');
  }

  block = 'P';
  font = '';
  size = '3';
  textColor = '#2563eb';
  highlightColor = '#fef08a';
  colorsOpen: 'text' | 'highlight' | null = null;
  private savedRange: Range | null = null;
  /** Dernier contenu émis : un `html` différent vient de l'extérieur (ex. remise à zéro après l'envoi) */
  private emitted = '';

  ngAfterViewInit(): void {
    this.sync();
  }

  ngOnChanges(): void {
    this.sync();
  }

  private sync(): void {
    const el = this.editorRef?.nativeElement;
    if (el && this.html !== this.emitted) {
      el.innerHTML = this.html || '';
      this.emitted = this.html;
      this.savedRange = null;
    }
  }

  onInput(): void {
    const el = this.editorRef?.nativeElement;
    if (!el) {
      return;
    }
    // Zone vidée : pas de « <br> » résiduel (le message est alors considéré comme vide)
    this.emitted = el.textContent?.trim() || el.querySelector('hr, li') ? el.innerHTML : '';
    this.htmlChange.emit(this.emitted);
    this.saveSelection();
  }

  saveSelection(): void {
    const sel = window.getSelection();
    const el = this.editorRef?.nativeElement;
    if (sel && sel.rangeCount > 0 && el?.contains(sel.getRangeAt(0).commonAncestorContainer)) {
      this.savedRange = sel.getRangeAt(0).cloneRange();
    }
  }

  private restoreSelection(): void {
    const el = this.editorRef?.nativeElement;
    if (!el) {
      return;
    }
    el.focus();
    if (this.savedRange && el.contains(this.savedRange.commonAncestorContainer)) {
      const sel = window.getSelection();
      sel?.removeAllRanges();
      sel?.addRange(this.savedRange);
    }
  }

  exec(command: string, event?: Event, value?: string, withCss = true): void {
    event?.preventDefault();
    this.restoreSelection();
    document.execCommand('styleWithCSS', false, withCss ? 'true' : 'false');
    document.execCommand(command, false, value);
    this.onInput();
  }

  toggleColors(kind: 'text' | 'highlight', event: Event): void {
    event.preventDefault();
    event.stopPropagation();
    this.saveSelection();
    this.colorsOpen = this.colorsOpen === kind ? null : kind;
  }

  applyColor(kind: 'text' | 'highlight', color: string | null, event: Event): void {
    event.preventDefault();
    event.stopPropagation();
    this.colorsOpen = null;
    if (kind === 'text') {
      this.textColor = color ?? this.textColor;
      this.exec('foreColor', undefined, color ?? 'inherit');
    } else {
      this.highlightColor = color ?? this.highlightColor;
      this.restoreSelection();
      document.execCommand('styleWithCSS', false, 'true');
      if (!document.execCommand('hiliteColor', false, color ?? 'transparent')) {
        document.execCommand('backColor', false, color ?? 'transparent');
      }
      this.onInput();
    }
  }

  @HostListener('document:click', ['$event'])
  onDocumentClick(event: MouseEvent): void {
    if (this.colorsOpen && !(event.target as HTMLElement | null)?.closest('.note-color-dropdown')) {
      this.colorsOpen = null;
    }
  }

  insertDate(event: Event): void {
    this.exec('insertHTML', event, `<strong>${formatDateFr(todayIso())}</strong> `);
  }

  insertLink(event: Event): void {
    event.preventDefault();
    this.saveSelection();
    const url = (window.prompt('Adresse du lien (https://… ou mailto:…) :', 'https://') ?? '').trim();
    if (!url || url === 'https://') {
      return;
    }
    if (!/^(https?:\/\/|mailto:)/i.test(url)) {
      window.alert('L’adresse doit commencer par https://, http:// ou mailto:');
      return;
    }
    this.restoreSelection();
    const sel = window.getSelection();
    if (sel && !sel.isCollapsed) {
      this.exec('createLink', undefined, url);
    } else {
      const safe = url.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
      this.exec('insertHTML', undefined, `<a href="${safe}">${safe}</a>`);
    }
  }
}
