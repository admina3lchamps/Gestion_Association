import { PluralPipe } from '../components/plural.pipe';
import { Component, Input, OnChanges, inject, ChangeDetectionStrategy } from '@angular/core';
import { PersonComponent } from '../components/person.component';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { AppStateService } from '../services/app-state.service';
import { MessagesService } from '../services/messages.service';
import { injectChat } from '../../modules';
import { NavService } from '../services/nav.service';
import { IconComponent } from '../components/icon.component';
import { DateInputComponent } from '../components/date-input.component';
import { BureauEmailComponent } from '../components/bureau-email.component';
import { AutoGrowDirective } from '../components/auto-grow.directive';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { screenRefresh } from '../utils/screen-refresh';

/**
 * Messages : historique personnel (Échanges › Messages), gestion des messages du bureau (Espace bureau › Messages) et
 * e-mail à tous les membres (Espace bureau › E-mail groupé). État et appels au serveur : MessagesService.
 */
@Component({
  selector: 'section[app-messages-page]',
  standalone: true,
  imports: [PluralPipe, PersonComponent, CommonModule, FormsModule, IconComponent, DateInputComponent, BureauEmailComponent, AutoGrowDirective],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './messages-page.component.html'
})
export class MessagesPageComponent implements OnChanges {
  @Input() view: 'inbox' | 'manage' | 'email' = 'inbox';
  protected readonly state = inject(AppStateService);

  /** Gestion des messages : pas en « Vue comme », ni en lecture seule (le serveur refuserait). */
  get canWrite(): boolean {
    return !this.state.readOnlyView && !this.state.readOnlyBlocked;
  }
  protected readonly messages = inject(MessagesService);
  protected readonly chat = injectChat();
  protected readonly nav = inject(NavService);

  constructor() {
    // Écran actualisé (tiré vers le bas, « Actualiser » du menu du compte) : la liste affichée est relue, le brouillon gardé
    screenRefresh.pipe(takeUntilDestroyed()).subscribe(() => this.messages.showMessagesView(this.view));
  }

  ngOnChanges(): void {
    this.messages.messageDraft = undefined;
    this.messages.showMessagesView(this.view);
  }
}
