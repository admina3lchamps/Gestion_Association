import { IconComponent } from '../components/icon.component';
import { ChangeDetectionStrategy, Component, EventEmitter, Output, inject } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { AppStateService } from '../services/app-state.service';
import { NavService, PageId } from '../services/nav.service';
import { normalizeForSearch } from '../utils/text';

interface Question {
  title: string;
  answer: string;
  boardHint?: string;
  target?: [PageId, string];
  role?: 'bureau' | 'admin';
}

const QUESTIONS: Question[] = [
  {
    title: 'Où retrouver mes tâches ?',
    answer: 'Sur l’accueil, « Mes tâches » indique ce qui vous est confié. Dans les listes, cochez « Mes tâches » pour ne voir que les vôtres. Si la case est grisée, demandez à un administrateur de relier votre compte à votre fiche de membre.'
  },
  {
    title: 'Comment voir les tâches par statut ?',
    answer: 'Dans la liste, utilisez le filtre « Statut » pour voir les tâches à faire ou en cours. Sur smartphone, ouvrez d’abord « Filtres ».',
    boardHint: 'Passez de Liste à Tableau pour retrouver aussi les tâches faites ou annulées. Déplacez une carte dans une colonne ou touchez son statut pour le changer.',
    target: ['planning', 'upcoming']
  },
  {
    title: 'Comment suivre une décision ou une action à faire ?',
    answer: 'Choisissez « + Ajouter », indiquez le titre et, si besoin, un responsable et une échéance. Passez à « En cours » quand vous commencez. Pour retrouver une action terminée, cochez « Afficher les tâches terminées » dans la liste.',
    boardHint: 'La vue Tableau montre aussi les actions terminées.',
    target: ['planning', 'todo']
  },
  {
    title: 'Comment indiquer ma présence ?',
    answer: 'Repérez votre ligne et la colonne de l’activité. Choisissez votre réponse dans la case à leur intersection. Pour changer d’avis, choisissez une autre réponse dans cette même case.',
    target: ['people', 'presences']
  },
  {
    title: 'Comment retrouver rapidement une fiche ?',
    answer: 'Utilisez la loupe ou Ctrl + K pour chercher une tâche, une activité ou une personne. Pour garder une fiche à portée de main, touchez son étoile : elle rejoint vos favoris sur l’accueil.'
  },
  {
    title: 'Pourquoi ne puis-je pas modifier une fiche ?',
    answer: 'Vérifiez la saison et les bandeaux en haut de l’écran. Une saison terminée reste consultable. Si une autre personne modifie la fiche, attendez qu’elle la ferme puis choisissez « Actualiser » dans le menu du compte. Certaines actions sont réservées au bureau ou aux administrateurs.'
  },
  {
    title: 'Comment annuler une erreur ?',
    answer: 'La flèche de retour en haut de l’écran propose jusqu’à dix de vos modifications des dernières 24\u00a0heures. Choisissez celle à annuler et confirmez. Si elle n’est plus proposée, par exemple après une modification par quelqu’un d’autre, contactez un administrateur.'
  },
  {
    title: 'Comment partager une fiche dans une conversation ?',
    answer: 'Ouvrez la conversation, choisissez « Joindre » puis le lien vers un élément de l’application. Cherchez la fiche et envoyez le message. Le destinataire conserve ses propres droits de consultation.',
    target: ['comms', 'chat']
  },
  {
    title: 'Comment choisir les notifications à recevoir ?',
    answer: 'Ouvrez les notifications dans vos paramètres. Choisissez les rappels souhaités. Sur téléphone, vérifiez aussi que le système autorise les notifications de l’application.',
    target: ['settings', 'notifications']
  },
  {
    title: 'Comment ajouter un adhérent et noter sa cotisation ?',
    answer: 'Sélectionnez la saison, puis « + Ajouter ». Renseignez la fiche et enregistrez. Cochez la cotisation dans la liste après règlement. Le montant se renseigne dans la fiche.',
    target: ['bureau', 'adherents'], role: 'bureau'
  },
  {
    title: 'Comment annoncer une information à tous les membres ?',
    answer: 'Créez un message du bureau. Choisissez les dates de diffusion et vérifiez le texte avant de l’enregistrer. Les membres le verront à l’ouverture de l’application pendant cette période.',
    target: ['bureau', 'messages'], role: 'bureau'
  },
  {
    title: 'Pourquoi la comptabilité est-elle en consultation seule ?',
    answer: 'Le droit de consulter et celui de modifier sont distincts. Pour saisir des écritures, un administrateur doit vous accorder le droit de modification. Vérifiez aussi que l’exercice choisi est ouvert.',
    target: ['bureau', 'accounting'], role: 'bureau'
  },
  {
    title: 'Comment relier un compte et attribuer un poste au bureau ?',
    answer: 'Vérifiez la saison, retrouvez la ligne du membre, puis associez le compte correspondant et choisissez le poste. Le poste est propre à la saison ; les droits de modification de la comptabilité se règlent séparément par compte.',
    target: ['admin', 'accounts'], role: 'admin'
  },
  {
    title: 'Comment rendre un écran disponible aux membres ?',
    answer: 'Dans « Menus et onglets », choisissez ordinateur ou smartphone, puis affichez l’onglet concerné. Pour ne proposer que la liste, désactivez « Vue Tableau » sous son nom. Le déplacer ou le renommer ne change pas les droits nécessaires pour y accéder.',
    target: ['admin', 'access'], role: 'admin'
  },
  {
    title: 'Comment préparer la saison suivante ?',
    answer: 'Vérifiez les activités et les membres de la saison la plus récente avant de créer la suivante. Les tâches repartent à faire, les présences sont vides et les cotisations sont à nouveau à régler.',
    target: ['admin', 'season'], role: 'admin'
  },
  {
    title: 'Que faire avant de restaurer une sauvegarde ?',
    answer: 'Exportez d’abord une sauvegarde de l’état actuel et conservez-la en lieu sûr. Le fichier contient des données confidentielles. Prévenez les utilisateurs et passez en lecture seule avant de remplacer les données.',
    target: ['admin', 'backup'], role: 'admin'
  }
];

@Component({
  selector: 'div[app-help-dialog]',
  standalone: true,
  imports: [IconComponent, FormsModule],
  changeDetection: ChangeDetectionStrategy.Eager,
  host: { '(click)': 'closed.emit()' },
  template: `
    <div class="modal-card faq" (click)="$event.stopPropagation()" role="dialog" aria-modal="true" aria-labelledby="faq-title">
      <button type="button" class="modal-close" (click)="closed.emit()" title="Fermer" aria-label="Fermer"><app-icon class="sm" name="x"></app-icon></button>
      <h3 id="faq-title">Aide · Questions fréquentes</h3>
      <p class="hint">Pour votre profil : {{ state.profileLabel }}</p>
      <label class="form-row">Rechercher dans l’aide
        <input type="search" [(ngModel)]="search" placeholder="Ex. : présence, tâche…" />
      </label>
      @for (q of questions; track q.title) {
        <details>
          <summary>{{ q.title }}</summary>
          <p>{{ answer(q) }}</p>
          @if (q.target; as target) {
            <button type="button" class="btn btn-outline" (click)="open(target)">Ouvrir {{ nav.pathLabel(...target) }}</button>
          }
        </details>
      } @empty {
        <p role="status">Aucune réponse trouvée. Essayez un autre mot.</p>
      }
    </div>`,
  styles: [`
    .modal-card.faq { width: min(42rem, 94vw); max-width: none; overflow-wrap: anywhere; }
    .faq details { border-top: 1px solid var(--border); line-height: 1.5; }
    .faq summary { padding: .85rem 0; cursor: pointer; font-weight: 600; }
    .faq details[open] { padding-bottom: 1rem; }
    .faq details[open] summary { color: var(--primary-text); }
    .faq details p { margin: 0 0 .65rem; }
    .faq .btn { max-width: 100%; white-space: normal; }
  `]
})
export class HelpDialogComponent {
  @Output() readonly closed = new EventEmitter<void>();
  protected readonly state = inject(AppStateService);
  protected readonly nav = inject(NavService);
  protected search = '';

  protected answer(q: Question): string {
    return q.boardHint && q.target && this.nav.isBoardVisible(...q.target) ? `${q.answer} ${q.boardHint}` : q.answer;
  }

  protected get questions(): Question[] {
    const query = normalizeForSearch(this.search.trim());
    return QUESTIONS.filter(q => {
      if (q.role === 'admin' && !this.state.isAdmin || q.role === 'bureau' && !this.state.isBureau) return false;
      if (q.target && !this.nav.isVisible(...q.target)) return false;
      return !query || normalizeForSearch(`${q.title} ${this.answer(q)} ${q.target ? this.nav.pathLabel(...q.target) : ''}`).includes(query);
    });
  }

  protected open(target: [PageId, string]): void {
    this.closed.emit();
    this.nav.go(...target);
  }
}
