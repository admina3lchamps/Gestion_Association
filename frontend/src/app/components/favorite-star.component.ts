import { ChangeDetectionStrategy, Component, Input } from '@angular/core';
import { FavoritesService } from '../services/favorites.service';
import { FavoriteKind } from '../models/planning.models';
import { IconComponent } from './icon.component';

/**
 * Étoile à bascule « favori » d'un élément, à poser dans sa ligne et dans sa fiche :
 * `<app-favorite-star kind="task" [id]="task.id" [label]="task.description"></app-favorite-star>`.
 * Le clic ne remonte pas à la ligne (elle ne s'ouvre pas, ne se replie pas). Rien n'est affiché pour un élément pas
 * encore enregistré (sans identifiant) ni en « Vue comme une personne ». Tant que mes favoris ne sont pas connus
 * (lecture en route, en échec ou abandonnée), l'étoile garde sa place mais ne dit rien — ni pleine ni vide, atténuée,
 * sans `aria-pressed` — et n'écrit rien : après un échec, un clic relit les favoris. Styles : bloc « Favoris » de redesign.css.
 */
@Component({
  selector: 'app-favorite-star',
  standalone: true,
  imports: [IconComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  // Repère de l'élément dans la page : le bloc « Favoris » de l'Accueil s'y positionne (compte rendu)
  host: { '[attr.data-fav]': "kind + '-' + id" },
  template: `@if (id !== undefined && id !== null && favorites.available) {
    @if (favorites.loaded) {
    <button type="button" class="fav-star" [class.on]="on" [attr.aria-pressed]="on" [title]="on ? 'Retirer des favoris' : 'Ajouter aux favoris'"
            [attr.aria-label]="(on ? 'Retirer des favoris' : 'Ajouter aux favoris') + (label ? ' : ' + label : '')"
            (click)="toggle($event)"><app-icon class="sm" name="star"></app-icon></button>
    } @else {
    <button type="button" class="fav-star unknown" [attr.aria-disabled]="favorites.unavailable ? null : 'true'" [title]="unknown" [attr.aria-label]="unknown"
            (click)="retry($event)"><app-icon class="sm" name="star"></app-icon></button>
    }
  }`
})
export class FavoriteStarComponent {
  @Input({ required: true }) kind!: FavoriteKind;
  /** Identifiant de l'élément (absent : élément en cours de création, pas d'étoile) */
  @Input() id?: number | null;
  /** Nom de l'élément, lu après « Ajouter aux favoris » par les lecteurs d'écran */
  @Input() label?: string | null;

  constructor(protected favorites: FavoritesService) {}

  get on(): boolean {
    return this.favorites.has(this.kind, this.id ?? undefined);
  }

  /** Favoris pas connus : ce que dit l'étoile à la place de « Ajouter » / « Retirer » */
  get unknown(): string {
    return this.favorites.unavailable ? 'Favoris indisponibles pour le moment : réessayer' : 'Favoris en cours de chargement';
  }

  toggle(e: Event): void {
    e.stopPropagation();
    this.favorites.toggle(this.kind, this.id as number);
  }

  retry(e: Event): void {
    e.stopPropagation();
    if (this.favorites.unavailable) {
      this.favorites.retry();
    }
  }
}
