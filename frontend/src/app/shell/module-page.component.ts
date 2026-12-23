import { IconComponent } from '../components/icon.component';
import { AsyncPipe, NgComponentOutlet } from '@angular/common';
import { ChangeDetectionStrategy, Component, EventEmitter, Input, Output, Type } from '@angular/core';
import { screenLoader } from '../../modules';

/** AsyncPipe écarte la réponse de l'écran précédent si l'utilisateur a déjà changé de rubrique. */
@Component({
  selector: 'app-module-page',
  standalone: true,
  imports: [IconComponent, AsyncPipe, NgComponentOutlet],
  changeDetection: ChangeDetectionStrategy.Eager,
  styles: [':host { display: contents; }'],
  template: `
    @let page = loading | async;
    @if (page === false && dialog) {
      <div class="modal-backdrop" (click)="dismiss.emit()">
        <div class="modal-card" role="alertdialog" aria-label="Fenêtre indisponible" (click)="$event.stopPropagation()">
          <button type="button" class="modal-close" (click)="dismiss.emit()" title="Fermer" aria-label="Fermer"><app-icon class="sm" name="x"></app-icon></button>
          <p>Cette fenêtre n'a pas pu être chargée. Rechargez la page, puis réessayez.</p>
        </div>
      </div>
    } @else if (page === false) {
      <p class="panel" role="alert">Impossible de charger cet écran. Rechargez la page.</p>
    } @else if (page) {
      <ng-container *ngComponentOutlet="page"></ng-container>
    } @else if (!dialog) {
      <div class="loading-box" role="status">Chargement…</div>
    }`
})
export class ModulePageComponent {
  @Output() readonly dismiss = new EventEmitter<void>();
  protected dialog = false;
  protected loading?: Promise<Type<unknown> | false>;

  @Input({ required: true }) set screen(key: string) {
    this.dialog = key.startsWith('dialog:');
    const load = screenLoader(key);
    this.loading = load ? load().catch(() => false as const) : Promise.resolve(false);
  }
}
