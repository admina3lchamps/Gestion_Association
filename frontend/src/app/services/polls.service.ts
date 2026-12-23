import { plural } from '../utils/typography';
import { Injectable } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { PlanningApiService } from './planning-api.service';
import { AppStateService } from './app-state.service';
import { Poll, PollOption, PollType, PollVoteValue } from '../models/planning.models';
import { scrollBehavior } from '../utils/motion';

export type PollFilterMode = 'open' | 'closed' | 'all';

export interface PollOptionDraft {
  optionDate: string;
  timeHint: string;
  label: string;
}

const WEEKDAYS_FR = ['Dimanche', 'Lundi', 'Mardi', 'Mercredi', 'Jeudi', 'Vendredi', 'Samedi'];
const MONTHS_FR = [
  'janvier', 'février', 'mars', 'avril', 'mai', 'juin',
  'juillet', 'août', 'septembre', 'octobre', 'novembre', 'décembre'
];

/**
 * Onglet « Sondages » : sondages rapides pour fixer une date de réunion (Dispo / Peut-être)
 * ou voter en un clic sur une décision d'équipe.
 */
@Injectable({ providedIn: 'root' })
export class PollsService {
  items: Poll[] = [];
  loading = false;
  loaded = false;
  saving = false;
  votingKeys = new Set<string>();

  filterMode: PollFilterMode = 'open';

  /** Fenêtre de création / modification d'un sondage */
  modalOpen = false;
  editingPollId?: number;
  draftTitle = '';
  draftDescription = '';
  draftType: PollType = 'DATE';
  draftAllowMultiple = true;
  draftOptions: PollOptionDraft[] = [];

  /** Fenêtre de clôture d'un sondage (choix optionnel de la proposition retenue) */
  closingPoll?: Poll;
  closingWinnerId: number | null = null;

  /** Fenêtre d'envoi du sondage par e-mail */
  emailingPoll?: Poll;
  emailMessage = '';
  emailRecipientCount: number | null = null;
  emailWithoutAddress: string[] = [];
  emailSending = false;
  highlightedPollId?: number;

  private cachedVisible: Poll[] = [];
  private dirty = true;

  constructor(
    private api: PlanningApiService,
    private state: AppStateService
  ) {
    // Les sondages sont rattachés à une saison : relus quand une autre saison est choisie
    state.seasonSelected.subscribe(() => {
      if (this.loaded) {
        this.loadPolls(false);
      }
    });
  }

  get canEdit(): boolean {
    return !!this.state.me && this.state.canEditSeason;
  }

  get openCount(): number {
    let n = 0;
    for (const p of this.items) {
      if (!p.closed) n++;
    }
    return n;
  }

  get closedCount(): number {
    return this.items.length - this.openCount;
  }

  get visiblePolls(): Poll[] {
    if (this.dirty) {
      this.dirty = false;
      this.cachedVisible = this.items.filter((p) => {
        if (this.filterMode === 'open') return !p.closed;
        if (this.filterMode === 'closed') return p.closed;
        return true;
      });
    }
    return this.cachedVisible;
  }

  loadPolls(onlyIfEmpty = true): void {
    if (onlyIfEmpty && this.loaded) {
      return;
    }
    this.loading = true;
    this.api.getPolls(this.state.selectedSeasonId ?? this.state.dashboard?.season?.id).subscribe({
      next: (rows) => {
        this.items = rows ?? [];
        this.loaded = true;
        this.loading = false;
        this.dirty = true;
        if (this.filterMode === 'open' && this.openCount === 0 && this.closedCount > 0) {
          this.filterMode = 'all';
          this.dirty = true;
        }
      },
      error: (e: HttpErrorResponse) => {
        this.loading = false;
        this.state.onReadError(e);
      }
    });
  }

  setFilter(mode: PollFilterMode): void {
    this.filterMode = mode;
    this.dirty = true;
  }

  toggleVote(poll: Poll, opt: PollOption, value: PollVoteValue): void {
    if (!this.canEdit || poll.closed) {
      return;
    }
    const key = `${poll.id}:${opt.id}`;
    if (this.votingKeys.has(key)) {
      return;
    }
    const nextValue: PollVoteValue | 'NONE' = opt.myVote === value ? 'NONE' : value;
    this.votingKeys.add(key);
    this.api.votePoll(poll.id, opt.id, nextValue).subscribe({
      next: (updated) => {
        this.votingKeys.delete(key);
        this.replacePoll(updated);
      },
      error: (e: HttpErrorResponse) => {
        this.votingKeys.delete(key);
        this.state.onWriteError(e);
      }
    });
  }

  /** Suite donnée à la création du sondage en cours de saisie (messagerie : envoi dans la conversation) */
  private afterCreate?: (poll: Poll) => void;
  /** Sondage créé depuis la messagerie : la fenêtre rappelle qu'il sera visible de tous dans Sondages */
  fromChat = false;

  /** @param afterCreate appelé avec le sondage une fois publié (création depuis la messagerie) */
  openNewModal(afterCreate?: (poll: Poll) => void): void {
    if (!this.canEdit) {
      return;
    }
    this.afterCreate = afterCreate;
    this.fromChat = !!afterCreate;
    this.editingPollId = undefined;
    this.draftTitle = '';
    this.draftDescription = '';
    this.draftType = 'DATE';
    this.draftAllowMultiple = true;
    this.draftOptions = [
      { optionDate: '', timeHint: '20h30', label: '' },
      { optionDate: '', timeHint: '20h30', label: '' }
    ];
    this.modalOpen = true;
  }

  openEditModal(poll: Poll): void {
    if (!this.canEdit || !poll.canManage) {
      return;
    }
    this.editingPollId = poll.id;
    this.draftTitle = poll.title;
    this.draftDescription = poll.description || '';
    this.draftType = poll.pollType;
    this.draftAllowMultiple = poll.allowMultiple;
    this.draftOptions = [];
    this.modalOpen = true;
  }

  closeModal(): void {
    this.modalOpen = false;
    this.editingPollId = undefined;
    this.afterCreate = undefined;
    this.fromChat = false;
  }

  onTypeChange(type: PollType): void {
    this.draftType = type;
    this.draftAllowMultiple = type === 'DATE';
  }

  addOptionRow(): void {
    this.draftOptions.push({
      optionDate: '',
      timeHint: this.draftType === 'DATE' ? '20h30' : '',
      label: ''
    });
  }

  removeOptionRow(index: number): void {
    const minRows = this.editingPollId ? 0 : 2;
    if (this.draftOptions.length > minRows) {
      this.draftOptions.splice(index, 1);
    }
  }

  buildOptionPayload(row: PollOptionDraft): { label: string; optionDate: string | null } | null {
    if (this.draftType === 'DATE') {
      const iso = row.optionDate?.trim();
      const custom = row.label?.trim();
      const time = row.timeHint?.trim();
      if (iso) {
        const pretty = PollsService.formatLongDateFr(iso);
        const fullLabel = custom || (time ? `${pretty} — ${time}` : pretty);
        return { label: fullLabel, optionDate: iso };
      }
      if (custom) {
        return { label: custom, optionDate: null };
      }
      return null;
    }
    const label = row.label?.trim();
    return label ? { label, optionDate: null } : null;
  }

  get canSubmitModal(): boolean {
    if (!this.draftTitle.trim() || this.saving) {
      return false;
    }
    if (this.editingPollId) {
      return true;
    }
    const valid = this.draftOptions.map((r) => this.buildOptionPayload(r)).filter(Boolean);
    return valid.length >= 2;
  }

  saveModal(): void {
    if (!this.canEdit || !this.canSubmitModal) {
      return;
    }
    this.saving = true;
    const validOptions = this.draftOptions
      .map((r) => this.buildOptionPayload(r))
      .filter((x): x is { label: string; optionDate: string | null } => x !== null);

    if (this.editingPollId != null) {
      this.api.updatePoll(this.editingPollId, {
        title: this.draftTitle.trim(),
        description: this.draftDescription.trim(),
        allowMultiple: this.draftAllowMultiple,
        newOptions: validOptions
      }).subscribe({
        next: (updated) => {
          this.saving = false;
          this.closeModal();
          this.replacePoll(updated);
          this.state.showToast('Sondage mis à jour');
        },
        error: (e: HttpErrorResponse) => {
          this.saving = false;
          this.state.onWriteError(e);
        }
      });
      return;
    }

    this.api.createPoll({
      title: this.draftTitle.trim(),
      description: this.draftDescription.trim(),
      pollType: this.draftType,
      allowMultiple: this.draftAllowMultiple,
      options: validOptions
    }, this.state.selectedSeasonId ?? this.state.dashboard?.season?.id).subscribe({
      next: (created) => {
        this.saving = false;
        const after = this.afterCreate;
        this.closeModal();
        this.filterMode = 'open';
        this.items = [created, ...this.items];
        this.dirty = true;
        this.state.showToast('Sondage publié');
        after?.(created);
      },
      error: (e: HttpErrorResponse) => {
        this.saving = false;
        this.state.onWriteError(e);
      }
    });
  }

  openCloseDialog(poll: Poll): void {
    if (!this.canEdit || !poll.canManage) {
      return;
    }
    this.closingPoll = poll;
    const best = this.bestOptionId(poll);
    this.closingWinnerId = best ?? null;
  }

  cancelCloseDialog(): void {
    this.closingPoll = undefined;
    this.closingWinnerId = null;
  }

  confirmClosePoll(): void {
    const poll = this.closingPoll;
    if (!poll || this.saving) {
      return;
    }
    this.saving = true;
    this.api.updatePollStatus(poll.id, true, this.closingWinnerId).subscribe({
      next: (updated) => {
        this.saving = false;
        this.cancelCloseDialog();
        this.replacePoll(updated);
        this.state.showToast('Sondage clôturé');
      },
      error: (e: HttpErrorResponse) => {
        this.saving = false;
        this.state.onWriteError(e);
      }
    });
  }

  reopenPoll(poll: Poll): void {
    if (!this.canEdit || !poll.canManage) {
      return;
    }
    this.api.updatePollStatus(poll.id, false, null).subscribe({
      next: (updated) => {
        this.replacePoll(updated);
        this.state.showToast('Sondage rouvert');
      },
      error: (e: HttpErrorResponse) => this.state.onWriteError(e)
    });
  }

  deletePoll(poll: Poll): void {
    if (!this.canEdit || !poll.canManage) {
      return;
    }
    if (!window.confirm(`Supprimer le sondage « ${poll.title} » et tous ses votes ?`)) {
      return;
    }
    this.api.deletePoll(poll.id).subscribe({
      next: () => {
        this.items = this.items.filter((p) => p.id !== poll.id);
        this.dirty = true;
        this.state.showToast('Sondage supprimé');
      },
      error: (e: HttpErrorResponse) => this.state.onWriteError(e)
    });
  }

  openEmailDialog(poll: Poll): void {
    if (!this.canEdit || !poll.canManage) {
      return;
    }
    this.emailingPoll = poll;
    this.emailMessage = '';
    this.emailRecipientCount = null;
    this.emailWithoutAddress = [];
    this.api.getPollEmailRecipients().subscribe({
      next: (info) => {
        this.emailRecipientCount = info.count;
        this.emailWithoutAddress = info.withoutEmail ?? [];
      },
      error: () => {
        this.emailRecipientCount = null;
      }
    });
  }

  /** Bureau : envoie le même e-mail uniquement à sa propre adresse, pour le vérifier avant l'envoi à tous. */
  sendTestPollEmail(): void {
    const poll = this.emailingPoll;
    if (!poll || this.emailSending || !this.state.isBureau) {
      return;
    }
    this.emailSending = true;
    this.api.sendPollTestEmail(poll.id, this.emailMessage.trim()).subscribe({
      next: (r) => {
        this.emailSending = false;
        this.state.showToast(`E-mail de test envoyé à ${r.sentTo}`);
      },
      error: (e: HttpErrorResponse) => {
        this.emailSending = false;
        this.state.onWriteError(e);
      }
    });
  }

  cancelEmailDialog(): void {
    this.emailingPoll = undefined;
    this.emailMessage = '';
    this.emailRecipientCount = null;
    this.emailWithoutAddress = [];
    this.emailSending = false;
  }

  confirmSendPollEmail(): void {
    const poll = this.emailingPoll;
    if (!poll || this.emailSending || this.emailRecipientCount === 0) {
      return;
    }
    this.emailSending = true;
    this.api.sendPollEmail(poll.id, this.emailMessage.trim()).subscribe({
      next: (res) => {
        this.emailSending = false;
        this.cancelEmailDialog();
        this.state.showToast(`Sondage envoyé par e-mail à ${plural(res.sent, 'membre')}`);
      },
      error: (e: HttpErrorResponse) => {
        this.emailSending = false;
        this.state.onWriteError(e);
      }
    });
  }

  focusPoll(pollId: number): void {
    this.highlightedPollId = pollId;
    const apply = () => {
      const target = this.items.find((p) => p.id === pollId);
      if (target && target.closed && this.filterMode === 'open') {
        this.filterMode = 'all';
        this.dirty = true;
      }
      setTimeout(() => {
        document.querySelector<HTMLElement>(`[data-poll-id="${pollId}"]`)?.scrollIntoView({ behavior: scrollBehavior(), block: 'center' });
      }, 80);
    };
    if (this.loaded) {
      apply();
    } else {
      this.api.getPolls(this.state.selectedSeasonId ?? this.state.dashboard?.season?.id).subscribe({
        next: (rows) => {
          this.items = rows ?? [];
          this.loaded = true;
          this.dirty = true;
          apply();
        }
      });
    }
  }

  bestOptionId(poll: Poll): number | null {
    let bestId: number | null = null;
    let bestScore = 0;
    for (const opt of poll.options) {
      const score = opt.yesCount * 100 + opt.maybeCount;
      if (score > bestScore) {
        bestScore = score;
        bestId = opt.id;
      }
    }
    return bestId;
  }

  private replacePoll(updated: Poll): void {
    this.items = this.items
      .map((p) => (p.id === updated.id ? updated : p))
      .sort((a, b) => Number(a.closed) - Number(b.closed) || b.id - a.id);
    this.dirty = true;
  }

  static formatLongDateFr(iso: string): string {
    const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(iso);
    if (!m) {
      return iso;
    }
    const d = new Date(Number(m[1]), Number(m[2]) - 1, Number(m[3]));
    if (isNaN(d.getTime())) {
      return iso;
    }
    return `${WEEKDAYS_FR[d.getDay()]} ${d.getDate()} ${MONTHS_FR[d.getMonth()]} ${d.getFullYear()}`;
  }
}
