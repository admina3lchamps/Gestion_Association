import { Injectable } from '@angular/core';
import { PlanningApiService } from './planning-api.service';
import { AvatarEntry } from '../models/planning.models';

/** Clé de comparaison d'un nom de personne : minuscules, espaces réduits. */
export function nameKey(name: string | null | undefined): string {
  return (name ?? '').trim().toLowerCase().replace(/\s+/g, ' ');
}

/**
 * Ce qui désigne une personne affichée, du plus sûr au moins sûr : le compte (clé de son image, `…Key` des réponses
 * du serveur : auteur d'un commentaire, d'une modification, d'un message…), la personne parmi les membres
 * (`personId`, stable d'une saison à l'autre), puis le nom tel qu'il est affiché.
 */
export interface AvatarRef {
  account?: string | null;
  person?: number | null;
  name?: string | null;
}

/**
 * Images de profil montrées à tous (injecté sous le nom `avatars`) : la pastille ronde d'une personne porte l'image
 * qu'elle a choisie dans « Mon compte », à la place de ses initiales.
 *  - annuaire lu une fois le compte connu (GET /api/avatars), relu au retour au premier plan et en changeant d'écran
 *    s'il a plus de cinq minutes, et aussitôt après un changement de sa propre image ;
 *  - une personne est reconnue d'abord par un identifiant (`urlFor`) : le compte (clé de l'image, que portent les
 *    réponses qui nomment un compte), sinon la personne reliée au compte par un administrateur (`personId` d'un
 *    membre ; plusieurs comptes de la même personne : celui ouvert le plus récemment). Un nom seul passe d'abord par
 *    les membres de la saison affichée (`setMembers` : nom porté par un seul membre → sa personne), puis par les noms
 *    de l'annuaire (nom du compte, nom choisi par un administrateur, nom du membre relié) ; un nom porté par les
 *    comptes de deux personnes différentes garde ses initiales (on ne devine pas laquelle) ;
 *  - l'image elle-même est chargée par le navigateur (GET /api/avatars/{id}?v=…), qui la garde en cache.
 */
@Injectable({ providedIn: 'root' })
export class AvatarsService {
  private static readonly MAX_AGE_MS = 5 * 60_000;

  private byName = new Map<string, string>();
  private byAccount = new Map<string, string>();
  private byPerson = new Map<number, string>();
  /** Nom d'un membre de la saison affichée → sa personne (un nom porté par deux personnes n'y est pas) */
  private memberPersons = new Map<string, number>();
  private requested = 0;
  private loadedAt = 0;

  constructor(private api: PlanningApiService) {}

  /** Adresse de l'image de la personne affichée sous ce nom ; null : ses initiales. */
  urlOf(name: string | null | undefined): string | null {
    return this.urlFor({ name });
  }

  /** Adresse de l'image de la personne désignée (compte, puis personne, puis nom) ; null : ses initiales. */
  urlFor(ref: AvatarRef): string | null {
    if (this.byAccount.size === 0) {
      return null;
    }
    const byAccount = ref.account ? this.byAccount.get(ref.account) : undefined;
    if (byAccount !== undefined) {
      return byAccount;
    }
    const byPerson = ref.person != null ? this.byPerson.get(ref.person) : undefined;
    if (byPerson !== undefined) {
      return byPerson;
    }
    const key = nameKey(ref.name);
    if (!key) {
      return null;
    }
    const member = this.memberPersons.get(key);
    return (member !== undefined ? this.byPerson.get(member) : undefined) ?? this.byName.get(key) ?? null;
  }

  /** Membres de la saison affichée (Présences) : un nom porté par un seul membre désigne sa personne. */
  setMembers(rows: { name: string; personId?: number | null }[]): void {
    const persons = new Map<string, number>();
    const shared = new Set<string>();
    for (const row of rows) {
      const key = nameKey(row.name);
      if (!key || row.personId == null) {
        continue;
      }
      const known = persons.get(key);
      if (known !== undefined && known !== row.personId) {
        shared.add(key);
      }
      persons.set(key, row.personId);
    }
    shared.forEach((key) => persons.delete(key));
    this.memberPersons = persons;
  }

  /** Relit l'annuaire ; seule la dernière réponse s'applique, un échec garde l'annuaire connu. */
  load(): void {
    const request = ++this.requested;
    this.loadedAt = Date.now();
    this.api.getAvatars().subscribe({
      next: (entries) => {
        if (request === this.requested) {
          const urlOf = (e: AvatarEntry) => this.api.avatarUrl(e);
          this.byAccount = new Map(entries.map((e) => [e.id, urlOf(e)]));
          this.byPerson = AvatarsService.persons(entries, urlOf);
          this.byName = AvatarsService.index(entries, urlOf);
        }
      },
      error: () => undefined
    });
  }

  /** Relit l'annuaire s'il date de plus de cinq minutes. */
  refreshIfOld(): void {
    if (Date.now() - this.loadedAt > AvatarsService.MAX_AGE_MS) {
      this.load();
    }
  }

  /** Oublie l'annuaire (changement de compte : le suivant le relit). */
  clear(): void {
    this.requested++;
    this.byName = new Map();
    this.byAccount = new Map();
    this.byPerson = new Map();
  }

  /** Personne → adresse de l'image : le premier de ses comptes dans l'annuaire (ouvert le plus récemment). */
  static persons(entries: AvatarEntry[], urlOf: (e: AvatarEntry) => string): Map<number, string> {
    const urls = new Map<number, string>();
    for (const entry of entries) {
      if (entry.person != null && !urls.has(entry.person)) {
        urls.set(entry.person, urlOf(entry));
      }
    }
    return urls;
  }

  /**
   * Nom affiché → adresse de l'image. Un nom porté par plusieurs comptes de la même personne prend l'image de cette
   * personne ; porté par les comptes de personnes différentes (ou sans personne reliée), il n'en reçoit aucune.
   */
  static index(entries: AvatarEntry[], urlOf: (e: AvatarEntry) => string): Map<string, string> {
    const persons = AvatarsService.persons(entries, urlOf);
    const owners = new Map<string, AvatarEntry[]>();
    for (const entry of entries) {
      for (const name of entry.names) {
        const key = nameKey(name);
        if (key) {
          owners.set(key, [...(owners.get(key) ?? []), entry]);
        }
      }
    }
    const urls = new Map<string, string>();
    owners.forEach((list, key) => {
      const distinct = new Set(list.map(urlOf));
      if (distinct.size === 1) {
        urls.set(key, urlOf(list[0]));
        return;
      }
      const person = list[0].person;
      if (person != null && list.every((e) => e.person === person)) {
        urls.set(key, persons.get(person)!);
      }
    });
    return urls;
  }
}
