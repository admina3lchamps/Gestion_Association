import { Injectable } from '@angular/core';
import { PlanningApiService } from './planning-api.service';
import { AvatarEntry } from '../models/planning.models';

/** Clé de comparaison d'un nom de personne : minuscules, espaces réduits. */
export function nameKey(name: string | null | undefined): string {
  return (name ?? '').trim().toLowerCase().replace(/\s+/g, ' ');
}

/**
 * Images de profil montrées à tous (injecté sous le nom `avatars`) : la pastille ronde d'une personne porte l'image
 * qu'elle a choisie dans « Mon compte », à la place de ses initiales.
 *  - annuaire « noms → image » lu une fois le compte connu (GET /api/avatars), relu au retour au premier plan et en
 *    changeant d'écran s'il a plus de cinq minutes, et aussitôt après un changement de sa propre image ;
 *  - une personne est reconnue par son nom tel qu'il est affiché : nom du compte, nom choisi par un administrateur ou
 *    nom du membre relié au compte ; un nom porté par deux comptes garde ses initiales (on ne devine pas lequel) ;
 *  - l'image elle-même est chargée par le navigateur (GET /api/avatars/{id}?v=…), qui la garde en cache.
 */
@Injectable({ providedIn: 'root' })
export class AvatarsService {
  private static readonly MAX_AGE_MS = 5 * 60_000;

  private byName = new Map<string, string>();
  private requested = 0;
  private loadedAt = 0;

  constructor(private api: PlanningApiService) {}

  /** Adresse de l'image de la personne affichée sous ce nom ; null : ses initiales. */
  urlOf(name: string | null | undefined): string | null {
    return this.byName.size === 0 ? null : this.byName.get(nameKey(name)) ?? null;
  }

  /** Relit l'annuaire ; seule la dernière réponse s'applique, un échec garde l'annuaire connu. */
  load(): void {
    const request = ++this.requested;
    this.loadedAt = Date.now();
    this.api.getAvatars().subscribe({
      next: (entries) => {
        if (request === this.requested) {
          this.byName = AvatarsService.index(entries, (e) => this.api.avatarUrl(e));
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
  }

  /** Nom affiché → adresse de l'image ; un nom porté par deux comptes n'en reçoit aucune. */
  static index(entries: AvatarEntry[], urlOf: (e: AvatarEntry) => string): Map<string, string> {
    const urls = new Map<string, string>();
    const shared = new Set<string>();
    for (const entry of entries) {
      const url = urlOf(entry);
      for (const name of entry.names) {
        const key = nameKey(name);
        if (!key) {
          continue;
        }
        const known = urls.get(key);
        if (known !== undefined && known !== url) {
          shared.add(key);
        }
        urls.set(key, url);
      }
    }
    shared.forEach((key) => urls.delete(key));
    return urls;
  }
}
