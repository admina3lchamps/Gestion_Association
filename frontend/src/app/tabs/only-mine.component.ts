import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { MyTasksService } from '../services/my-tasks.service';

/**
 * Case « Mes tâches » (Planning, À venir, À faire) : uniquement les tâches dont la personne connectée est responsable
 * (MyTasksService.onlyMine, décochée à chaque arrivée sur un écran).
 * Posé sur <label class="toggle-gantt only-mine" app-only-mine>.
 */
@Component({
  selector: 'label[app-only-mine]',
  standalone: true,
  imports: [FormsModule],
  host: {
    '[class.disabled]': '!myTasks.myMemberName',
    '[title]': "myTasks.myMemberName ? 'Seulement les tâches dont ' + myTasks.myMemberName + ' est responsable' : 'Votre compte n\\'est relié à aucun membre (fenêtre « Mes tâches » ou administrateur)'"
  },
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './only-mine.component.html'
})
export class OnlyMineComponent {
  protected readonly myTasks = inject(MyTasksService);
}
