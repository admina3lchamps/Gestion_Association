import { PluralPipe } from '../components/plural.pipe';
import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { AppStateService } from '../services/app-state.service';
import { MyTasksService } from '../services/my-tasks.service';
import { DetailService } from '../services/detail.service';
import { NavService } from '../services/nav.service';
import { IconComponent } from '../components/icon.component';
import { PersonComponent } from '../components/person.component';
import { MyTasks } from '../models/planning.models';

/**
 * Fenêtre « Mes tâches à venir » (à l'ouverture de l'application, après les messages du bureau) : tâches non terminées
 * de la personne connectée (MyTasksService). Toucher une tâche ouvre sa fiche
 * (DetailService.openMyTask). Posé sur <div class="modal-backdrop message-backdrop" app-my-tasks-dialog>.
 */
@Component({
  selector: 'div[app-my-tasks-dialog]',
  standalone: true,
  imports: [PluralPipe, CommonModule, IconComponent, PersonComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './my-tasks-dialog.component.html'
})
export class MyTasksDialogComponent {
  protected readonly state = inject(AppStateService);
  protected readonly myTasks = inject(MyTasksService);
  protected readonly detail = inject(DetailService);
  protected readonly nav = inject(NavService);

  /** « Mes tâches » (la fenêtre n'existe qu'une fois la liste reçue) */
  protected get mine(): MyTasks {
    return this.myTasks.data!;
  }
}
