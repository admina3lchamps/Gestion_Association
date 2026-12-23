import { IconComponent } from './icon.component';
import { Component, ElementRef, EventEmitter, Input, Output, ViewChild, forwardRef, ChangeDetectionStrategy } from '@angular/core';
import { ControlValueAccessor, NG_VALUE_ACCESSOR } from '@angular/forms';
import { CalendarPopupComponent } from './calendar-popup.component';

/**
 * Champ de date toujours affiché au format JJ/MM/AAAA, quelle que soit la langue du navigateur
 * (un <input type="date"> suit la langue du navigateur : MM/JJ/AAAA sur un navigateur en anglais).
 * Valeur au format ISO (AAAA-MM-JJ), comme l'API. Le bouton 📅 ouvre le calendrier de l'application
 * (`app-calendar-popup`), avec « Aujourd'hui » en bas : la date du jour d'un clic, avec le même événement qu'une date
 * saisie, calendrier laissé ouvert (le calendrier de Firefox et celui d'Android n'ont pas ce bouton). Un champ où la
 * date du jour n'a pas de sens (date de naissance) s'en passe, `[todayButton]="false"` : son 📅 garde alors le
 * calendrier du navigateur.
 */
@Component({
  selector: 'app-date-input',
  standalone: true,
  imports: [IconComponent, CalendarPopupComponent],
  providers: [{ provide: NG_VALUE_ACCESSOR, useExisting: forwardRef(() => DateInputComponent), multi: true }],
  template: `
    <span class="di" [class.inline]="appearance === 'inline'" [class.invalid]="invalid">
      <span class="di-field">
      <input #text type="text" class="di-text" [value]="display" [disabled]="disabled" placeholder="JJ/MM/AAAA"
             inputmode="numeric" maxlength="10" autocomplete="off" [attr.aria-label]="ariaLabel"
             (input)="onInput(text.value)" (change)="onTyped(text.value)" (blur)="touched()" (keydown.enter)="text.blur()" />
      <button #calBtn type="button" class="di-btn" (click)="openPicker()" [disabled]="disabled"
              [attr.aria-haspopup]="todayButton ? 'dialog' : null" [attr.aria-expanded]="todayButton ? calendarOpen : null"
              title="Choisir dans le calendrier" aria-label="Choisir dans le calendrier"><app-icon class="sm" name="calendar"></app-icon></button>
      @if (todayButton) {
        @defer (when calendarOpen; prefetch on idle) {
          @if (calendarOpen && !disabled) {
            <app-calendar-popup [anchor]="calBtn" [label]="calendarLabel" [value]="value"
                                (picked)="onPicked($event)" (today)="pickToday($event)" (closed)="calendarOpen = false"></app-calendar-popup>
          }
        }
      } @else {
        <input #picker type="date" class="di-picker" tabindex="-1" aria-hidden="true" [value]="value" [disabled]="disabled"
               (change)="onPicked(picker.value)" />
      }
      </span>
    </span>
  `,
  changeDetection: ChangeDetectionStrategy.Eager,
  styles: [`
    :host { display: inline-block; }
    /* Largeur de la cellule (ex. deux dates côte à côte sur smartphone) */
    :host(.fluid) { display: block; width: 100%; min-width: 0; }
    :host(.fluid) .di-text { flex: 1 1 auto; min-width: 0; width: auto; }
    .di { position: relative; display: inline-flex; align-items: center; width: 100%; }
    .di-field { position: relative; display: inline-flex; align-items: center; gap: 0.15rem; flex: 0 1 auto; min-width: 0; }
    :host(.fluid) .di-field { flex: 1 1 auto; }
    .di-text {
      width: 7.2rem; box-sizing: border-box; padding: 0.45rem 0.65rem;
      border: 1px solid var(--border); border-radius: 6px; font: inherit; font-size: 0.88rem;
      background: var(--surface); color: inherit;
    }
    .di.inline .di-text {
      width: 5.7rem; padding: 0.15rem 0.3rem; font-size: 0.82rem;
      border-color: transparent; background: transparent;
    }
    .di.inline .di-text:hover:not(:disabled), .di.inline .di-text:focus { border-color: var(--border); background: var(--surface); outline: none; }
    .di.invalid .di-text { border-color: var(--danger); }
    .di-text:disabled { cursor: not-allowed; opacity: 0.85; }
    .di-btn {
      border: none; background: transparent; cursor: pointer; padding: 0 0.15rem;
      font-size: 0.9rem; line-height: 1;
    }
    .di-btn:disabled { display: none; }
    /* Sélecteur natif invisible : seul son calendrier s'affiche */
    .di-picker {
      position: absolute; right: 0; bottom: 0; width: 1px; height: 1px;
      opacity: 0; pointer-events: none; border: 0; padding: 0;
    }
    @media (max-width: 768px) {
      .di-field { flex: 1 1 9.5rem; }
      .di-text { flex: 1 1 auto; min-width: 0; width: 100%; font-size: 16px; }
    }
  `]
})
export class DateInputComponent implements ControlValueAccessor {
  /** 'form' : champ de formulaire ; 'inline' : cellule de tableau (bordure au survol) */
  @Input() appearance: 'form' | 'inline' = 'form';
  /** Libellé lu par les lecteurs d'écran */
  @Input() ariaLabel = 'Date (JJ/MM/AAAA)';
  /**
   * « Aujourd'hui » (date du jour en un clic), en bas du calendrier de l'application ; false là où elle n'a pas de sens
   * (date de naissance) : calendrier du navigateur.
   */
  @Input() todayButton = true;
  /** Émis après une modification validée par l'utilisateur (équivalent de l'événement « change »). */
  @Output() dateChange = new EventEmitter<string>();

  @ViewChild('text') private textInput?: ElementRef<HTMLInputElement>;
  @ViewChild('picker') private pickerInput?: ElementRef<HTMLInputElement>;

  value = '';
  /** Calendrier de l'application ouvert (champ avec « Aujourd'hui ») */
  calendarOpen = false;
  private committedValue = '';
  disabled = false;
  invalid = false;

  private onChange: (value: string) => void = () => undefined;
  private onTouched: () => void = () => undefined;

  get display(): string {
    return DateInputComponent.toDisplay(this.value);
  }

  /** « 2026-03-05 » → « 05/03/2026 » */
  static toDisplay(iso: string): string {
    const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(iso ?? '');
    return m ? `${m[3]}/${m[2]}/${m[1]}` : '';
  }

  /** « 5/3/2026 », « 05.03.26 », « 05-03-2026 »… → « 2026-03-05 » (null si la date n'existe pas). */
  static parse(text: string): string | null {
    const m = /^\s*(\d{1,2})[\/.\-\s](\d{1,2})[\/.\-\s](\d{2}|\d{4})\s*$/.exec(text);
    if (!m) {
      return null;
    }
    const day = Number(m[1]);
    const month = Number(m[2]);
    const year = m[3].length === 2 ? 2000 + Number(m[3]) : Number(m[3]);
    const date = new Date(Date.UTC(year, month - 1, day));
    if (date.getUTCFullYear() !== year || date.getUTCMonth() !== month - 1 || date.getUTCDate() !== day) {
      return null;
    }
    const pad = (n: number) => String(n).padStart(2, '0');
    return `${year}-${pad(month)}-${pad(day)}`;
  }

  /** Synchronise immédiatement ngModel dès qu'une date complète JJ/MM/AAAA valide (ou vide) est saisie, sans déclencher dateChange avant la sortie du champ. */
  onInput(text: string): void {
    if (!text.trim()) {
      this.invalid = false;
      if (this.value !== '') {
        this.value = '';
        this.onChange('');
      }
      return;
    }
    if (!/^\s*\d{1,2}[\/.\-\s]\d{1,2}[\/.\-\s]\d{4}\s*$/.test(text)) {
      return;
    }
    const iso = DateInputComponent.parse(text);
    if (iso !== null && iso !== this.value) {
      this.invalid = false;
      this.value = iso;
      this.onChange(iso);
    }
  }

  onTyped(text: string): void {
    if (!text.trim()) {
      this.commit('');
      return;
    }
    const iso = DateInputComponent.parse(text);
    if (iso === null) {
      // Saisie invalide : on rétablit la date précédente
      this.invalid = true;
      this.value = this.committedValue;
      this.onChange(this.committedValue);
      if (this.textInput) {
        this.textInput.nativeElement.value = this.display;
      }
      setTimeout(() => (this.invalid = false), 1500);
      return;
    }
    this.commit(iso);
  }

  /** Nom du calendrier pour un lecteur d'écran : « Choisir la date : Date de début ». */
  get calendarLabel(): string {
    return `Choisir la date : ${this.ariaLabel.replace(/\s*\(JJ\/MM\/AAAA\)\s*$/, '')}`;
  }

  /** « Aujourd'hui » du calendrier : la date du jour, enregistrée comme une date saisie (ngModel et dateChange). */
  pickToday(iso: string): void {
    this.commit(iso);
    this.onTouched();
  }

  onPicked(iso: string): void {
    if (iso) {
      this.commit(iso);
    }
  }

  openPicker(): void {
    if (this.todayButton) {
      this.calendarOpen = !this.calendarOpen;
      return;
    }
    const picker = this.pickerInput?.nativeElement;
    if (!picker) {
      return;
    }
    picker.value = this.value;
    try {
      picker.showPicker();
    } catch {
      picker.focus();
      picker.click();
    }
  }

  touched(): void {
    this.onTouched();
  }

  private commit(iso: string): void {
    this.invalid = false;
    if (this.textInput) {
      this.textInput.nativeElement.value = DateInputComponent.toDisplay(iso);
    }
    if (iso !== this.value) {
      this.value = iso;
      this.onChange(iso);
    }
    if (iso !== this.committedValue) {
      this.committedValue = iso;
      this.dateChange.emit(iso);
    }
  }

  writeValue(value: string | null): void {
    this.value = value ?? '';
    this.committedValue = this.value;
  }

  registerOnChange(fn: (value: string) => void): void {
    this.onChange = fn;
  }

  registerOnTouched(fn: () => void): void {
    this.onTouched = fn;
  }

  setDisabledState(disabled: boolean): void {
    this.disabled = disabled;
    if (disabled) {
      this.calendarOpen = false;
    }
  }
}
