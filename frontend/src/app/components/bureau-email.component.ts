import { PluralPipe } from './plural.pipe';
import { IconComponent } from './icon.component';
import { Component, EventEmitter, Input, OnInit, Output, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { HttpErrorResponse } from '@angular/common/http';
import { PlanningApiService } from '../services/planning-api.service';
import { AppStateService } from '../services/app-state.service';
import { SharePointConfig, SharePointItem } from '../models/planning.models';
import { DOCUMENT_FILE_TYPES, formatFileSize } from '../utils/files';
import { SharePointBrowserComponent } from './sharepoint-browser.component';

/** Taille totale des pièces jointes envoyées (limite de Microsoft 365 pour un envoi direct). */
const MAX_BYTES = 3 * 1024 * 1024;
/** Nombre maximal de pièces jointes (appareil + SharePoint). */
const MAX_FILES = 10;

import { RichEditorComponent } from './rich-editor.component';
import { NBSP, plural } from '../utils/typography';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { screenRefresh } from '../utils/screen-refresh';

/**
 * Espace bureau › E-mail groupé : e-mail à tous les membres ayant une adresse personnelle (copie cachée), avec pièces
 * jointes de l'appareil ou de la bibliothèque SharePoint. Les réponses vont à la personne qui envoie.
 */
@Component({
  selector: 'app-bureau-email',
  standalone: true,
  imports: [PluralPipe, IconComponent, CommonModule, FormsModule, SharePointBrowserComponent, RichEditorComponent],
  template: `
    <div class="be">
      <p class="be-hint" *ngIf="recipients">
        Envoyé <ng-container *ngIf="state.org.mailSender">depuis {{ state.org.mailSender }} </ng-container>à <strong>{{ recipients.count | plural:'membre' }}</strong> (vous compris, en copie cachée) ;
        les réponses vous parviennent directement.
        <ng-container *ngIf="recipients.withoutEmail.length">
          Sans adresse e-mail personnelle, ne le recevront pas : {{ recipients.withoutEmail.join(', ') }}.
        </ng-container>
      </p>
      <label class="be-label">Objet
        <input type="text" [(ngModel)]="subject" maxlength="200" placeholder="Ex. : Assemblée générale le 12 décembre" />
      </label>
      <div class="be-label"><span>Message</span>
        <app-rich-editor [(html)]="body" ariaLabel="Message" placeholder="Votre message…"></app-rich-editor>
      </div>

      <div class="be-files">
        <span class="be-label-text">Pièces jointes et liens SharePoint <small *ngIf="files.length">({{ size(deviceBytes) }} / 3&nbsp;Mo)</small></span>
        <ul *ngIf="files.length || spFiles.length">
          <li *ngFor="let f of files; let i = index"><app-icon class="sm" name="clip"></app-icon> {{ f.name }} <small>{{ size(f.size) }}</small>
            <button type="button" (click)="files.splice(i, 1)" title="Retirer" aria-label="Retirer"><app-icon class="sm" name="x"></app-icon></button></li>
          <li *ngFor="let f of spFiles; let i = index"><app-icon class="sm" name="link"></app-icon> {{ f.name }} <small>lien SharePoint</small>
            <button type="button" (click)="spFiles.splice(i, 1)" title="Retirer" aria-label="Retirer"><app-icon class="sm" name="x"></app-icon></button></li>
        </ul>
        <div class="be-actions">
          <!-- Smartphone : gestionnaire de fichiers (types de documents) plutôt que l'enregistreur ou la galerie -->
          <button type="button" class="btn" [disabled]="count >= maxFiles" (click)="file.click()"><app-icon class="sm" name="folder"></app-icon> {{ touch ? 'Fichiers…' : "Depuis l'appareil…" }}</button>
          <input #file type="file" multiple hidden [disabled]="count >= maxFiles" [attr.accept]="touch ? documentTypes : null"
                 (change)="addFiles(file)" />
          <button type="button" class="btn" *ngIf="touch" [disabled]="count >= maxFiles" (click)="media.click()"><app-icon class="sm" name="image"></app-icon> Photos…</button>
          <input #media type="file" multiple hidden [disabled]="count >= maxFiles" accept="image/*" (change)="addFiles(media)" />
          <button type="button" class="btn" *ngIf="sharePoint?.enabled" [disabled]="count >= maxFiles"
                  (click)="showPicker = !showPicker"><app-icon class="sm" name="link"></app-icon> Depuis SharePoint…</button>
        </div>
        <p class="be-hint">Les documents SharePoint sont toujours ajoutés sous forme de lien dans l'e-mail (jamais en pièce jointe).</p>
        <div class="be-picker" *ngIf="showPicker">
          <p class="be-hint">Touchez un document pour insérer son lien dans l'e-mail.</p>
          <app-sharepoint-browser [config]="sharePoint" [canWrite]="false" [pickMode]="true" (picked)="pick($event)"></app-sharepoint-browser>
        </div>
      </div>

      <p class="be-error" *ngIf="error">{{ error }}</p>
      <div class="be-send">
        <button type="button" class="btn" (click)="cancel.emit()">Annuler</button>
        <button type="button" class="btn primary" [disabled]="sending || !subject.trim() || !body.trim() || !recipients?.count"
                (click)="send()"><app-icon class="sm" name="send"></app-icon>{{ sending ? 'Envoi…' : 'Envoyer à tous les membres' }}</button>
      </div>
    </div>
  `,
  changeDetection: ChangeDetectionStrategy.Eager,
  styles: [`
    .be { display: flex; flex-direction: column; gap: 0.6rem; }
    .be-hint { margin: 0; font-size: 0.85rem; opacity: .8; }
    .be-label { display: flex; flex-direction: column; gap: 0.25rem; font-weight: 600; font-size: 0.9rem; }
    .be-label input { font: inherit; font-weight: normal; padding: 0 10px; min-height: var(--control-h); border: 1px solid var(--border);
      border-radius: var(--radius-sm); background: var(--surface); color: inherit; }
    .be-label-text { font-weight: 600; font-size: 0.9rem; }
    .be-files ul { list-style: none; margin: 0.3rem 0; padding: 0; }
    .be-files li { display: flex; gap: 0.4rem; align-items: center; padding: 0.2rem 0; overflow-wrap: anywhere; }
    .be-files li small { opacity: .7; }
    .be-files li button { margin-left: auto; border: none; background: none; color: inherit; cursor: pointer; font-size: 1rem; }
    .be-actions { display: flex; gap: 0.4rem; flex-wrap: wrap; margin: 0.3rem 0; }
    .be-picker { border: 1px dashed rgba(128,128,128,.5); border-radius: 8px; padding: 0.5rem; margin-top: 0.4rem; }
    .be-error { color: var(--danger); margin: 0; }
    .be-send { display: flex; justify-content: flex-end; gap: 0.5rem; flex-wrap: wrap; }
  `]
})
export class BureauEmailComponent implements OnInit {
  /** Bibliothèque SharePoint (bouton « 📁 Depuis SharePoint… » si elle est configurée) */
  @Input() sharePoint: SharePointConfig | null = null;
  /** E-mail envoyé : message de confirmation à afficher (toast) */
  @Output() sent = new EventEmitter<string>();
  /** Bouton « Annuler » */
  @Output() cancel = new EventEmitter<void>();

  readonly maxFiles = MAX_FILES;
  /** Écran tactile (smartphone, tablette) */
  readonly touch = typeof matchMedia !== 'undefined' && matchMedia('(pointer: coarse)').matches;
  /** Types de documents : Android ouvre alors le gestionnaire de fichiers. */
  readonly documentTypes = DOCUMENT_FILE_TYPES;
  recipients?: { count: number; withoutEmail: string[] };
  subject = '';
  body = '';
  files: File[] = [];
  spFiles: SharePointItem[] = [];
  showPicker = false;
  sending = false;
  error = '';

  constructor(private api: PlanningApiService, protected state: AppStateService) {
    // Écran actualisé (tiré vers le bas, « Actualiser » du menu du compte) : les destinataires sont recomptés, le texte gardé
    screenRefresh.pipe(takeUntilDestroyed()).subscribe(() => this.loadRecipients());
  }

  ngOnInit(): void {
    this.loadRecipients();
  }

  /** Message affiché pour une lecture des destinataires en échec (vide : aucun) */
  private recipientsError = '';

  private loadRecipients(): void {
    this.api.getBureauEmailRecipients().subscribe({
      next: (r) => {
        this.recipients = r;
        // L'erreur d'une lecture précédente n'a plus lieu d'être ; une autre erreur affichée entre-temps reste
        if (this.recipientsError && this.error === this.recipientsError) {
          this.error = '';
        }
        this.recipientsError = '';
      },
      error: (e: HttpErrorResponse) => {
        this.recipientsError = this.state.serverMessage(e) || 'Destinataires indisponibles';
        this.error = this.recipientsError;
      }
    });
  }

  get count(): number {
    return this.files.length + this.spFiles.length;
  }

  get deviceBytes(): number {
    return this.files.reduce((t, f) => t + f.size, 0);
  }

  addFiles(input: HTMLInputElement): void {
    const added = Array.from(input.files ?? []);
    input.value = '';
    this.error = '';
    for (const f of added) {
      if (this.count >= MAX_FILES) {
        this.error = `Pas plus de ${MAX_FILES} pièces jointes.`;
        break;
      }
      if (this.deviceBytes + f.size > MAX_BYTES) {
        this.error = `« ${f.name} » dépasse la taille autorisée (3${NBSP}Mo au total). Déposez-le dans SharePoint puis joignez-le depuis SharePoint.`;
        continue;
      }
      this.files.push(f);
    }
  }

  pick(item: SharePointItem): void {
    if (this.spFiles.some((f) => f.id === item.id) || this.count >= MAX_FILES) {
      return;
    }
    this.spFiles.push(item);
    this.showPicker = false;
  }

  send(): void {
    if (!window.confirm(`Envoyer « ${this.subject.trim()} » à ${plural(this.recipients?.count ?? 0, 'membre')} ?`)) {
      return;
    }
    this.sending = true;
    this.error = '';
    this.api.sendBureauEmail(this.subject.trim(), this.body, this.files, this.spFiles.map((f) => f.id)).subscribe({
      next: (r) => {
        this.sending = false;
        this.sent.emit(`E-mail envoyé à ${plural(r.sent, 'membre')}` + (r.linkedFiles.length ? ` (${plural(r.linkedFiles.length, 'fichier')} en lien)` : ''));
      },
      error: (e: HttpErrorResponse) => {
        this.sending = false;
        this.error = this.state.serverMessage(e) || "Erreur lors de l'envoi";
      }
    });
  }

  /** Taille affichée d'une pièce jointe (« 0 o » si inconnue). */
  size(bytes?: number | null): string {
    return formatFileSize(bytes || 0);
  }
}
