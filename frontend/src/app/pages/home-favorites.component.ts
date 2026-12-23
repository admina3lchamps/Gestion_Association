import { PluralPipe } from '../components/plural.pipe';
import { ChangeDetectionStrategy, Component, ElementRef, Injector, Input, OnInit, afterNextRender, inject } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { debounceTime } from 'rxjs';
import { CommonModule } from '@angular/common';
import { FavoritesService } from '../services/favorites.service';
import { ItemLinksService, KindDef } from '../services/item-links.service';
import { IconComponent } from '../components/icon.component';
import { FavoriteStarComponent } from '../components/favorite-star.component';
import { FavoriteItem } from '../models/planning.models';
import { formatDateFr, relativeDayLabel, todayIso } from '../utils/dates';
import { itemWritten } from '../utils/item-writes';
import { HOME_DEFAULT_ROWS } from '../utils/home-layout';
import { screenRefresh } from '../utils/screen-refresh';

interface Group {
  def: KindDef;
  label: string;
  items: FavoriteItem[];
}

/**
 * Bloc « Favoris » de l'Accueil (identifiant de disposition : `favorites`) : mes favoris de la saison en cours, groupés
 * par type, du plus récemment ajouté au plus ancien. Un clic ouvre l'élément — sa fiche (tâche, événement, « À faire »,
 * entrée administrative, article du stock), sinon son écran positionné sur lui (note, compte rendu, sondage) — ;
 * l'étoile de la ligne le retire sur place. Un type dont l'onglet n'est pas proposé à la personne sur cet appareil
 * n'est pas affiché (le serveur retire déjà ceux masqués partout). Liste longue : les premières lignes — leur nombre
 * se règle par la poignée du bas du bloc (`rows`, Accueil) —, puis « Tout voir ».
 * Les lignes viennent du serveur (GET /api/me/favorites) : relues à chaque arrivée sur l'Accueil et, tant que le bloc
 * est affiché, après chaque écriture réussie sur un élément (`utils/item-writes.ts`). Le bloc ne change pas de hauteur
 * en attendant : au démarrage l'Accueil attend la première lecture (`FavoritesService.starting`), au retour sur
 * l'Accueil la dernière liste connue reste affichée, et sans liste connue la place de l'état vide est gardée : elle
 * porte « Chargement… » tant qu'une lecture est en route, puis, si elle échoue ou est abandonnée (10 s),
 * « Favoris indisponibles pour le moment. » et « Réessayer » — jamais « Aucun favori » sans l'avoir lu.
 * Clavier : le foyer ne se perd pas quand ce qui le portait quitte le bloc ({@link keepFocus}) — favori retiré depuis sa
 * ligne, liste reçue après « Réessayer » (le bouton reste à sa place, inactif, pendant la relecture qu'il a demandée).
 */
@Component({
  selector: 'app-home-favorites',
  standalone: true,
  imports: [PluralPipe, CommonModule, IconComponent, FavoriteStarComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  host: { class: 'home-favorites' },
  template: `
    <section class="card" *ngIf="favorites.available">
      <div class="card-head"><h3 tabindex="-1">Favoris<span class="head-count" *ngIf="count > 0"> · {{ count }}</span></h3>
        <button type="button" class="link" *ngIf="count > rows" (click)="expanded = !expanded" [attr.aria-expanded]="expanded">
          {{ expanded ? 'Réduire' : 'Tout voir' }}</button></div>
      <!-- Lecture pas encore reçue (changement de compte ou de vue, démarrage trop lent) ou en échec : la place de l'état
           vide est gardée (son contenu, invisible, donne la hauteur) et porte l'état de la lecture -->
      <div class="empty small" *ngIf="count === 0" [class.fav-waiting]="!favorites.loaded">
        <div class="empty-ill"><app-icon name="star"></app-icon></div><h3>Aucun favori pour le moment</h3>
        <p>Touchez l'étoile d'une tâche, d'une note, d'un compte rendu… pour la retrouver ici.</p>
        <div class="fav-note" aria-live="polite" *ngIf="!favorites.loaded">
          <p>{{ favorites.unavailable ? 'Favoris indisponibles pour le moment.' : 'Chargement…' }}</p>
          <button type="button" class="btn" *ngIf="favorites.unavailable || favorites.retried" [attr.aria-disabled]="favorites.retried ? 'true' : null"
                  (click)="favorites.retry()">Réessayer</button>
        </div>
      </div>
      <ng-container *ngFor="let g of groups; trackBy: trackGroup">
        <h4 class="fav-group"><app-icon class="sm" [name]="g.def.icon"></app-icon>{{ g.label }}</h4>
        <div class="row tappable my-row fav-row" *ngFor="let f of g.items; trackBy: trackItem" [class.done]="(f.done || f.cancelled) && f.kind !== 'poll'"
             (click)="links.open(f.kind, f.id)" [title]="'Ouvrir : ' + f.label">
          <span class="row-desc">{{ f.label }}<small *ngIf="f.sub">{{ f.sub }}</small></span>
          <span class="row-rel" [class.late]="late(f)">{{ info(f) }}</span>
          <app-favorite-star [kind]="f.kind" [id]="f.id" [label]="f.label"></app-favorite-star>
        </div>
      </ng-container>
      <p class="card-more" *ngIf="!expanded && count > rows">et {{ count - rows | plural:'autre' }}</p>
    </section>`
})
export class HomeFavoritesComponent implements OnInit {
  protected readonly favorites = inject(FavoritesService);
  protected readonly links = inject(ItemLinksService);
  private readonly host: HTMLElement = inject(ElementRef).nativeElement;
  private readonly injector = inject(Injector);
  private readonly today = todayIso();

  private rowsValue: number = HOME_DEFAULT_ROWS.favorites;
  protected expanded = false;

  /**
   * Lignes montrées tant que « Tout voir » n'a pas été choisi : réglé par la poignée du bas du bloc (Accueil). Un
   * nouveau nombre fait quitter « Tout voir » : le bloc montre ce qui vient d'être réglé (sans cela, un bloc resté
   * déplié alors qu'il n'avait plus rien à déplier ne suivrait pas sa poignée).
   */
  @Input() set rows(count: number) {
    if (count !== this.rowsValue) {
      this.rowsValue = count;
      this.expanded = false;
    }
  }

  get rows(): number {
    return this.rowsValue;
  }

  private total = 0;

  private groupsCache: Group[] = [];
  private groupsKey = '';
  private groupsSource?: FavoriteItem[];

  constructor() {
    // Relu aussi dès qu'un élément change dans l'application pendant que le bloc est affiché (fiche ouverte depuis
    // l'Accueil : tâche passée à « Fait », libellé, date, suppression) : une lecture après la dernière écriture d'une rafale
    itemWritten.pipe(debounceTime(150), takeUntilDestroyed()).subscribe(() => this.favorites.load());
    // … et quand l'écran est actualisé (tiré vers le bas, « Actualiser » du menu du compte)
    screenRefresh.pipe(takeUntilDestroyed()).subscribe(() => this.favorites.refresh());
  }

  ngOnInit(): void {
    // Relu à chaque arrivée sur l'Accueil : un élément supprimé, terminé ou masqué entre-temps
    this.favorites.refresh();
  }

  /** Favoris affichés, par type (tableaux gardés tant que rien ne change : les lignes ne sont pas recréées). */
  get groups(): Group[] {
    const visible = this.links.visible();
    // Nom de l'onglet tel qu'affiché (les administrateurs peuvent le renommer)
    const labels = visible.map((k) => this.links.label(k));
    const key = `${this.expanded}|${this.rows}|${labels.join('|')}`;
    if (this.favorites.items !== this.groupsSource || key !== this.groupsKey) {
      const before = this.groupsCache.flatMap((g) => g.items);
      this.groupsSource = this.favorites.items;
      this.groupsKey = key;
      const shown = this.favorites.items.filter((i) => visible.some((k) => k.kind === i.kind));
      this.total = shown.length;
      const rows = this.expanded ? shown : shown.slice(0, this.rows);
      this.groupsCache = visible.map((def, i) => ({ def, label: labels[i], items: rows.filter((r) => r.kind === def.kind) }))
        .filter((g) => g.items.length > 0);
      this.keepFocus(before);
    }
    return this.groupsCache;
  }

  /**
   * Clavier : appelé quand les lignes changent, avant que la page les montre (`before` : celles encore affichées). Le
   * foyer était dans une ligne qui s'en va (favori retiré) : il ira à l'étoile de la ligne qui prend sa place, sinon de
   * la dernière, sinon au titre du bloc. Il était sur « Réessayer » et la liste arrive : à la première ligne, sinon au
   * titre. Jamais pris à qui est ailleurs : seulement si, la page rendue, il n'est allé nulle part.
   */
  private keepFocus(before: FavoriteItem[]): void {
    const active = document.activeElement;
    if (!active || !this.host.contains(active)) {
      return;
    }
    const row = active.closest('.fav-row');
    const rank = row ? Array.from(this.host.querySelectorAll('.fav-row')).indexOf(row) : -1;
    const left = before[rank];
    const removed = !!left && !this.groupsCache.some((g) => g.items.some((f) => f.kind === left.kind && f.id === left.id));
    if (!removed && !(this.favorites.loaded && active.matches('.fav-note button'))) {
      return;
    }
    afterNextRender(() => {
      if (document.activeElement && document.activeElement !== document.body) {
        return;
      }
      const rows = this.host.querySelectorAll<HTMLElement>('.fav-row');
      const next = rows[Math.min(Math.max(rank, 0), rows.length - 1)];
      ((removed ? next?.querySelector<HTMLElement>('.fav-star') : next) ?? this.host.querySelector<HTMLElement>('.card-head h3'))?.focus();
    }, { injector: this.injector });
  }

  /** Nombre de favoris affichables (au-delà de {@link rows} : « Tout voir »). */
  protected get count(): number {
    return this.groups && this.total;
  }

  /** Lignes que la poignée du bas du bloc peut régler : toutes — aucune tant que « Tout voir » les montre toutes. */
  get resizableLines(): number {
    return this.expanded && this.count > this.rows ? 0 : this.count;
  }

  protected trackGroup(_i: number, g: Group): string {
    return g.def.kind;
  }

  protected trackItem(_i: number, f: FavoriteItem): string {
    return `${f.kind}:${f.id}`;
  }

  /** Précision de droite : échéance (« En retard… » comme ailleurs), date, « Fait », « Annulé », « Ouvert » / « Clos ». */
  protected info(f: FavoriteItem): string {
    if (f.kind === 'poll') {
      return f.done ? 'Clos' : 'Ouvert';
    }
    if (f.kind === 'task' || f.kind === 'todo') {
      return f.cancelled ? 'Annulé' : f.done ? 'Fait' : f.date ? relativeDayLabel(f.date, this.today) : '';
    }
    return f.date ? formatDateFr(f.date) : '';
  }

  protected late(f: FavoriteItem): boolean {
    return (f.kind === 'task' || f.kind === 'todo') && !f.done && !f.cancelled && !!f.date && f.date < this.today;
  }
}
