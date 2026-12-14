import { Component, Input, ChangeDetectionStrategy, inject } from '@angular/core';
import { CommonModule } from '@angular/common';
import { initialsOf } from '../utils/text';
import { AvatarsService } from '../services/avatars.service';

const UNASSIGNED = ['', 'à définir', 'a definir', 'non attribué'];

/** Teinte stable déduite du nom (pastille d'initiales). */
export function hueOf(name: string): number {
  let h = 0;
  for (const c of name) {
    h = (h * 31 + c.charCodeAt(0)) % 360;
  }
  return h;
}

/**
 * Personne : pastille ronde et nom ; « Non attribué » en rouge si personne n'est désigné. La pastille porte l'image
 * de profil choisie par la personne (visible de tous, `AvatarsService`), à défaut ses initiales colorées. L'image se
 * retrouve uniquement par le compte (`account` : clé `…Key` de la réponse) ou la personne (`person` : `personId`
 * d'un membre, d'un adhérent relié) ; sans l'un ni l'autre, ses initiales — jamais par le nom affiché. Un responsable
 * qui est un membre désactivé garde son nom, suivi de « (désactivé) » (`inactive`).
 */
@Component({
  selector: 'app-person',
  standalone: true,
  imports: [CommonModule],
  changeDetection: ChangeDetectionStrategy.Eager,
  template: `
    <span class="person" [class.unassigned]="unassigned" [class.person-inline]="inline" [class.inactive]="off">
      <span class="avatar sm" [class.none]="unassigned" [style.--h]="hue" aria-hidden="true">
        <img *ngIf="image as src; else initialsTpl" [src]="src" alt="" loading="lazy" (error)="failed = src" />
        <ng-template #initialsTpl>{{ unassigned ? '?' : initials }}</ng-template></span>
      <span class="person-name" *ngIf="!compact">{{ unassigned ? 'Non attribué' : name }}<span class="person-off" *ngIf="off"> (désactivé)</span></span>
      <span class="visually-hidden" *ngIf="compact">{{ unassigned ? 'Non attribué' : name }}{{ off ? ' (désactivé)' : '' }}</span>
    </span>`
})
export class PersonComponent {
  @Input() name?: string | null;
  /** Compte de la personne : clé de son image (`createdByKey`, `avatarKey`, `senderKey`…) */
  @Input() account?: string | null;
  /** Personne parmi les membres (`personId`) */
  @Input() person?: number | null;
  /** Pastille seule (le nom reste lu par les lecteurs d'écran) */
  @Input() compact = false;
  /** Dans une phrase ou une ligne de détail : la taille du texte est celle du texte qui l'entoure */
  @Input() inline = false;
  /**
   * Responsable qui est un membre désactivé (`state.isInactiveMember(nom)`) : « (désactivé) » suit son nom ; pastille
   * seule : elle est grisée, et la mention est lue.
   */
  @Input() inactive = false;
  /** Adresse d'une image qui n'a pas pu être chargée : les initiales reviennent */
  protected failed: string | null = null;
  private readonly avatars = inject(AvatarsService);

  /** Image de profil de la personne, si elle en a choisi une. */
  get image(): string | null {
    const url = this.unassigned ? null : this.avatars.urlFor({ account: this.account, person: this.person });
    return url && url !== this.failed ? url : null;
  }

  get unassigned(): boolean {
    return UNASSIGNED.includes((this.name ?? '').trim().toLowerCase());
  }

  /** Membre désactivé à signaler (jamais « Non attribué »). */
  get off(): boolean {
    return this.inactive && !this.unassigned;
  }

  get initials(): string {
    return initialsOf(this.name);
  }

  get hue(): number {
    return hueOf(this.name ?? '');
  }
}
