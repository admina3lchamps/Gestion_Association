import { Injectable } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { timeout } from 'rxjs';
import { AppStateService } from './app-state.service';
import { PlanningApiService } from './planning-api.service';
import { CurrentUser, FavoriteItem, FavoriteKind, Favorites } from '../models/planning.models';

/**
 * Favoris personnels : l'étoile posée sur une tâche, un événement, un élément « À faire », une entrée administrative,
 * une note, un compte rendu, un article du stock ou un sondage (`<app-favorite-star>`), et les lignes du bloc
 * « Favoris » de l'Accueil (`app-home-favorites`). GET /api/me/favorites, lu une fois par compte et par vue, puis tenu
 * à jour : chaque bascule est appliquée tout de suite, et la réponse du serveur (mes favoris à jour) remplace l'état —
 * seule la réponse de la dernière demande compte. Refus du serveur : l'étoile revient, avec le message habituel.
 *
 * Au démarrage, la première lecture part avec celle des données ({@link start}), sans attendre que le compte soit connu
 * ni que le bloc soit affiché, et l'Accueil l'attend ({@link starting}) : le bloc s'affiche d'emblée à sa taille, au
 * lieu de grandir à l'arrivée de sa réponse en poussant les blocs placés dessous.
 *
 * Lecture en échec, ou sans réponse au bout de {@link READ_TIMEOUT_MS} (abandonnée) : rien n'est affirmé ({@link failed}) —
 * le bloc dit « Favoris indisponibles pour le moment. » avec « Réessayer », les étoiles sont inactives (ni pleines ni
 * vides, aucun clic n'écrit) ; relue au retour sur l'Accueil et par « Réessayer » ({@link retry}), le message passager
 * n'étant dit qu'une fois. La liste d'un autre compte n'est jamais gardée ; celle du même compte, déjà lue, reste.
 *
 * Personnels : rien en « Vue comme une personne » ({@link available}), où l'étoile n'est pas affichée. Compte en train
 * de changer (`AppStateService.accountLeft`) : tout est oublié, rien n'est lu ni écrit avant que le suivant soit connu.
 */
@Injectable({ providedIn: 'root' })
export class FavoritesService {
  /** Lignes du bloc de l'Accueil (saison en cours), par type puis du plus récent au plus ancien : tableau remplacé à chaque réponse */
  items: FavoriteItem[] = [];
  /** Première lecture reçue (le bloc n'affiche pas son état vide avant, les étoiles ne disent rien avant) */
  loaded = false;
  /** Dernière lecture en échec ou abandonnée : sans liste connue ({@link loaded}), le bloc le dit et propose « Réessayer » */
  failed = false;
  /** Message passager de l'échec déjà dit : il n'est pas répété à chaque retour sur l'Accueil */
  private told = false;

  private keys = new Map<string, Set<number>>();
  /** Compte et vue pour lesquels les favoris ont été lus */
  private seenMe?: CurrentUser;
  private seenKey = '';
  /** Numéro de la dernière demande : une réponse plus ancienne est ignorée */
  private request = 0;
  /** Une lecture est en route : l'arrivée sur l'Accueil n'en lance pas une seconde ({@link refresh}) ; sans liste connue, le bloc dit « Chargement… » */
  reading = false;
  /** La lecture en route a été demandée par « Réessayer » : le bouton du bloc reste à sa place (et garde le foyer du clavier) jusqu'à la réponse */
  retried = false;
  /** Lecture de démarrage ({@link start}) en route ou reçue : elle vaut pour le premier compte connu, sans relecture */
  private early = false;
  /** Lecture de démarrage pas encore répondue : l'Accueil l'attend pour s'afficher, {@link START_WAIT_MS} au plus */
  starting = false;
  private startTimer?: ReturnType<typeof setTimeout>;
  /** Attente la plus longue de l'Accueil pour la lecture de démarrage (au-delà : le bloc garde la place de son état vide) */
  private static readonly START_WAIT_MS = 2000;
  /** Une lecture sans réponse est abandonnée au bout de ce délai, et traitée comme un échec */
  private static readonly READ_TIMEOUT_MS = 10000;

  constructor(private api: PlanningApiService, private state: AppStateService) {}

  /** L'étoile est proposée : compte connu, et pas en « Vue comme une personne » (les favoris d'un autre ne se voient pas). */
  get available(): boolean {
    this.sync();
    return !!this.state.me && !this.state.me.viewAsUser;
  }

  /** Cet élément est dans mes favoris. */
  has(kind: FavoriteKind, id: number | undefined): boolean {
    this.sync();
    return id !== undefined && !!this.keys.get(kind)?.has(id);
  }

  /** Démarrage de l'application (AppComponent) : première lecture, lancée en même temps que celle des données. */
  start(): void {
    this.early = true;
    this.wait();
    this.read(true);
  }

  /** L'Accueil attend la lecture en route, {@link START_WAIT_MS} au plus (une seule minuterie : la précédente est annulée). */
  private wait(): void {
    this.starting = true;
    clearTimeout(this.startTimer);
    this.startTimer = setTimeout(() => (this.starting = false), FavoritesService.START_WAIT_MS);
  }

  /**
   * Changement de compte abouti (AppComponent) : les favoris du compte d'arrivée sont lus tout de suite, et l'Accueil
   * les attend comme au démarrage ({@link starting}) — il ne s'affiche pas d'abord sans eux.
   */
  arrive(): void {
    this.sync();
    if (this.reading) {
      this.wait();
    }
  }

  /** Relit mes favoris (élément modifié, changement de compte ou de vue). */
  load(): void {
    if (!this.state.me || this.state.accountLeft) {
      return;
    }
    this.read();
  }

  /** Arrivée sur l'Accueil : relit mes favoris, sauf si une lecture est déjà en route (celle du démarrage). */
  refresh(): void {
    if (!this.reading) {
      this.load();
    }
  }

  /**
   * Mes favoris ne sont pas connus et leur dernière lecture a échoué ou a été abandonnée : « indisponibles ». Pas connus
   * sans échec : en cours de chargement (lecture en route, ou compte en train de changer — elle part à son arrivée).
   */
  get unavailable(): boolean {
    return !this.loaded && this.failed && !this.reading;
  }

  /** « Réessayer » (bloc de l'Accueil, étoile inactive) : relecture demandée par la personne — un nouvel échec est dit. */
  retry(): void {
    if (!this.reading) {
      this.told = false;
      this.load();
      this.retried = this.reading;
    }
  }

  private read(startup = false): void {
    const request = ++this.request;
    this.reading = true;
    this.api.getFavorites().pipe(timeout(FavoritesService.READ_TIMEOUT_MS)).subscribe({
      next: (f) => this.apply(f, request),
      error: (e: unknown) => {
        if (request !== this.request) {
          return;
        }
        this.settled();
        if (startup && !this.seenMe) {
          // Personne n'en a encore besoin — sans message (compte sans droit, session expirée) : relu, erreur dite, dès
          // qu'un compte connu en a besoin
          this.early = false;
          this.seenKey = '';
        } else {
          // Rien n'est affirmé : ni « aucun favori », ni étoile vide. La liste déjà lue pour ce compte reste affichée.
          this.failed = true;
          if (!this.told) {
            this.told = true;
            // Sans réponse dans le délai : dit comme une connexion coupée
            this.state.onReadError(e instanceof HttpErrorResponse ? e : new HttpErrorResponse({ status: 0 }));
          }
        }
      }
    });
  }

  /** Plus aucune lecture attendue : répondue, ou remplacée par une demande plus récente. */
  private settled(): void {
    this.reading = false;
    this.starting = false;
    this.retried = false;
  }

  /** Pose ou retire l'étoile : effet immédiat, annulé si le serveur refuse. */
  toggle(kind: FavoriteKind, id: number): void {
    // Favoris pas connus (lecture en route ou en échec) : rien n'est écrit sur la foi d'une étoile qui ne sait pas
    if (this.state.accountLeft || !this.loaded) {
      return;
    }
    const on = !this.has(kind, id);
    this.mark(kind, id, on);
    const before = this.items;
    if (!on) {
      this.items = this.items.filter((i) => i.kind !== kind || i.id !== id);
    }
    const request = ++this.request;
    this.settled();
    this.api.setFavorite(kind, id, on).subscribe({
      next: (f) => this.apply(f, request),
      error: (e: HttpErrorResponse) => {
        this.mark(kind, id, !on);
        if (request === this.request) {
          this.items = before;
        }
        this.state.onWriteError(e);
      }
    });
  }

  private mark(kind: FavoriteKind, id: number, on: boolean): void {
    const ids = this.keys.get(kind) ?? new Set<number>();
    on ? ids.add(id) : ids.delete(id);
    this.keys.set(kind, ids);
  }

  private apply(f: Favorites, request: number): void {
    if (request !== this.request) {
      return;
    }
    this.settled();
    this.keys = new Map(Object.entries(f.keys ?? {}).map(([kind, ids]) => [kind, new Set(ids)]));
    this.items = f.items ?? [];
    this.loaded = true;
    this.failed = false;
    this.told = false;
  }

  /** Compte ou vue changés depuis la dernière lecture : tout est oublié et relu. */
  private sync(): void {
    // Compte en train de changer : comme sans compte — la lecture attend le suivant (la réponse à une demande partie
    // pendant la bascule peut être celle du compte quitté)
    const me = this.state.accountLeft ? undefined : this.state.me;
    if (me === this.seenMe) {
      return;
    }
    this.seenMe = me;
    const key = me ? `${me.username}|${me.profile}|${me.viewAsUser?.username ?? ''}` : '';
    if (key !== this.seenKey) {
      this.seenKey = key;
      // Premier compte connu : la lecture de démarrage, partie avec la même session, est la sienne
      const early = this.early && !!me && !me.viewAsUser;
      this.early = false;
      if (early) {
        return;
      }
      this.keys = new Map();
      this.items = [];
      this.loaded = false;
      this.failed = false;
      this.told = false;
      // Une réponse encore en route appartient au compte ou à la vue d'avant : elle est ignorée
      this.request++;
      this.settled();
      this.load();
    }
  }
}
