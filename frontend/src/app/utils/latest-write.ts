import { Observable } from 'rxjs';

/**
 * Enregistrement d'un état choisi par gestes successifs (ordre d'une liste glissée, ou déplacée aux flèches), UN appel à
 * la fois : une demande faite pendant qu'une autre s'enregistre attend la fin de celle-ci, et seule la dernière
 * demandée part. Le serveur reçoit donc les demandes dans l'ordre où elles ont été faites, et seule la réponse de la
 * dernière est appliquée — celle d'une demande dépassée remettrait un instant l'état d'avant à l'écran (ligne qui
 * recule, focus perdu au clavier quand une flèche est tenue enfoncée), et deux appels simultanés pourraient être
 * traités dans le désordre.
 *
 * Emploi (sections des Notes, catégories des Stocks) : le service applique d'abord le nouvel état à l'écran, puis
 * `push(état)` ; `done` reçoit la réponse du serveur quand plus rien n'attend, `failed` l'échec d'un appel (les
 * demandes en attente sont alors abandonnées : au service de relire l'état du serveur).
 */
export class LatestWrite<T, R> {
  private busy = false;
  private waiting?: { value: T };

  constructor(
    private readonly send: (value: T) => Observable<R>,
    private readonly done: (result: R) => void,
    private readonly failed: (error: unknown) => void
  ) {}

  /** Un enregistrement est en route : l'état affiché est en avance sur celui du serveur. */
  get pending(): boolean {
    return this.busy;
  }

  push(value: T): void {
    if (this.busy) {
      this.waiting = { value };
      return;
    }
    this.busy = true;
    this.send(value).subscribe({
      next: (result) => {
        this.busy = false;
        const next = this.waiting;
        this.waiting = undefined;
        if (next) {
          this.push(next.value);
        } else {
          this.done(result);
        }
      },
      error: (error: unknown) => {
        this.busy = false;
        this.waiting = undefined;
        this.failed(error);
      }
    });
  }
}
