import { AsyncPipe, NgComponentOutlet } from '@angular/common';
import { ChangeDetectionStrategy, Component, Input, Type } from '@angular/core';
import { screenLoader } from '../../modules';

/** AsyncPipe écarte la réponse de l'écran précédent si l'utilisateur a déjà changé de rubrique. */
@Component({
  selector: 'app-module-page',
  standalone: true,
  imports: [AsyncPipe, NgComponentOutlet],
  changeDetection: ChangeDetectionStrategy.Eager,
  styles: [':host { display: contents; }'],
  template: `
    @let page = loading | async;
    @if (page === false) {
      <p class="panel" role="alert">Impossible de charger cet écran. Rechargez la page.</p>
    } @else if (page) {
      <ng-container *ngComponentOutlet="page"></ng-container>
    } @else {
      <div class="loading-box" role="status">Chargement…</div>
    }`
})
export class ModulePageComponent {
  protected loading?: Promise<Type<unknown> | false>;

  @Input({ required: true }) set screen(key: string) {
    const load = screenLoader(key);
    this.loading = load ? load().catch(() => false as const) : Promise.resolve(false);
  }
}
