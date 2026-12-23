import { PluralPipe } from '../components/plural.pipe';
import { IconComponent } from '../components/icon.component';
import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { PersonComponent } from '../components/person.component';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { AppStateService } from '../services/app-state.service';
import { PollsService } from '../services/polls.service';
import { injectChat } from '../../modules';
import { Poll, PollOption } from '../models/planning.models';
import { FavoriteStarComponent } from '../components/favorite-star.component';

/**
 * Onglet « Sondages » : choix rapide d'une date de réunion ou vote d'équipe en un clic.
 * Posé sur <section class="panel bare" app-polls-tab>.
 */
@Component({
  selector: 'section[app-polls-tab]',
  standalone: true,
  imports: [PluralPipe, IconComponent, PersonComponent, FavoriteStarComponent, CommonModule, FormsModule],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './polls-tab.component.html'
})
export class PollsTabComponent {
  protected readonly state = inject(AppStateService);
  protected readonly polls = inject(PollsService);
  protected readonly chat = injectChat();

  trackByPoll(_: number, p: Poll): number {
    return p.id;
  }

  trackByOption(_: number, opt: PollOption): number {
    return opt.id;
  }

  yesNames(opt: PollOption): string {
    return opt.votes
      .filter((v) => v.voteValue === 'YES')
      .map((v) => v.voterName)
      .join(', ');
  }

  maybeNames(opt: PollOption): string {
    return opt.votes
      .filter((v) => v.voteValue === 'MAYBE')
      .map((v) => v.voterName)
      .join(', ');
  }

  barPct(poll: Poll, count: number): number {
    if (poll.totalVoters <= 0 || count <= 0) {
      return 0;
    }
    return Math.min(100, Math.round((count / poll.totalVoters) * 100));
  }

  isLeading(poll: Poll, opt: PollOption): boolean {
    return opt.yesCount > 0 && this.polls.bestOptionId(poll) === opt.id;
  }
}
