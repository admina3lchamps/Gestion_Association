import { Injectable } from '@angular/core';
import { PlanningApiService } from './planning-api.service';
import { AvatarEntry } from '../models/planning.models';

/**
 * Ce qui désigne une personne affichée, par un identifiant seulement : le compte (clé de son image, `…Key` des
 * réponses du serveur : auteur d'un commentaire, d'une modification, d'un message…), sinon la personne parmi les
 * membres (`personId` d'un membre, d'un adhérent relié par le bureau…, stable d'une saison à l'autre). Jamais un nom.
 */
export interface AvatarRef {
  account?: string | null;
  person?: number | null;
}

/**
 * Images de profil montrées à tous (injecté sous le nom `avatars`) : la pastille ronde d'une personne porte l'image
 * qu'elle a choisie dans « Mon compte », à la place de ses initiales.
 *  - annuaire lu une fois le compte connu (GET /api/avatars), relu au retour au premier plan et en changeant d'écran
 *    s'il a plus de cinq minutes, et aussitôt après un changement de sa propre image ;
 *  - une personne est reconnue **uniquement par un identifiant** (`urlFor`) : le compte (clé de l'image, que portent
 *    les réponses qui nomment un compte), sinon la personne reliée au compte par un administrateur (`personId` ;
 *    plusieurs comptes de la même personne : celui ouvert le plus récemment). Une pastille qui ne connaît qu'un nom
 *    garde ses initiales : aucune image n'est jamais retrouvée par un nom affiché ;
 *  - l'image elle-même est chargée par le navigateur (GET /api/avatars/{id}?v=…), qui la garde en cache.
 */
@Injectable({ providedIn: 'root' })
export class AvatarsService {
  private static readonly MAX_AGE_MS = 5 * 60_000;

  private byAccount = new Map<string, string>();
  private byPerson = new Map<number, string>();
  private requested = 0;
  private loadedAt = 0;

  constructor(private api: PlanningApiService) {}

  /** Adresse de l'image de la personne désignée (compte, puis personne) ; null : ses initiales. */
  urlFor(ref: AvatarRef): string | null {
    const byAccount = ref.account ? this.byAccount.get(ref.account) : undefined;
    if (byAccount !== undefined) {
      return byAccount;
    }
    return (ref.person != null ? this.byPerson.get(ref.person) : undefined) ?? null;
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
}
