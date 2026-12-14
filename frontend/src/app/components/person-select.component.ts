import { Component, EventEmitter, Input, Output, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { AppStateService } from '../services/app-state.service';
import { PersonChoice } from '../models/planning.models';

/**
 * Liste native du choix d'un responsable (fiche d'une tâche, d'un événement, d'un « À faire », référent de
 * l'Administratif, fenêtres d'ajout, tableau d'« À venir ») : chaque option porte l'identité de la personne du membre
 * (`PersonChoice`, membres de la saison affichée), et c'est elle que le choix émet avec le nom (`chosen`) — jamais un
 * nom à rapprocher d'un membre. Le responsable enregistré qui n'est pas proposé (membre désactivé, d'une autre saison,
 * nom seul) reste montré par une option de secours, marquée « (désactivé) » s'il y a lieu ; la choisir ne change rien.
 * Les options sont gardées d'une passe à l'autre (`trackBy`).
 */
@Component({
  selector: 'app-person-select',
  standalone: true,
  imports: [CommonModule, FormsModule],
  changeDetection: ChangeDetectionStrategy.Eager,
  template: `
    <select [ngModel]="key" (ngModelChange)="pick($event)" [disabled]="disabled" [attr.aria-label]="ariaLabel || null"
            [ngClass]="selectClass">
      <option *ngIf="emptyLabel !== null" value="n">{{ emptyLabel }}</option>
      <option *ngIf="!offered" [value]="key">{{ state.personLabel(name) }}</option>
      <option *ngFor="let c of choices; trackBy: state.trackChoice" [value]="state.choiceKey(c.name, c.personId)">{{ c.name }}</option>
    </select>`,
  styles: [`:host { display: contents; }`]
})
export class PersonSelectComponent {
  protected readonly state = inject(AppStateService);

  /** Choix proposés : `state.responsibleChoices` ou `state.globalResponsibleChoices` */
  @Input({ required: true }) choices: PersonChoice[] = [];
  /** Responsable enregistré : nom et identité de sa personne (null : « À définir », aucun, nom seul) */
  @Input() name: string | null | undefined;
  @Input() person: number | null | undefined;
  @Input() disabled = false;
  @Input() ariaLabel = '';
  /** Choix « aucun responsable » en tête de liste (référent de l'Administratif : « — ») ; null : pas de tel choix */
  @Input() emptyLabel: string | null = null;
  @Input() selectClass = '';
  /** Choix fait : nom et identité de la personne (null : « À définir », « All », aucun) */
  @Output() readonly chosen = new EventEmitter<PersonChoice>();

  get key(): string {
    return this.state.choiceKey(this.emptyLabel !== null && !this.name ? '' : this.name, this.person);
  }

  /** Le responsable enregistré est l'un des choix (ou « aucun », quand la liste le propose). */
  get offered(): boolean {
    return (this.emptyLabel !== null && this.key === 'n') || this.state.offersChoice(this.choices, this.name, this.person);
  }

  pick(key: string): void {
    const current: PersonChoice = { name: this.name ?? '', personId: this.person ?? null };
    const choice = key === 'n' && this.emptyLabel !== null ? { name: '', personId: null }
      : this.state.choiceOf(this.choices, key, current);
    if (this.state.choiceKey(choice.name, choice.personId) !== this.state.choiceKey(current.name, current.personId)) {
      this.chosen.emit(choice);
    }
  }
}
