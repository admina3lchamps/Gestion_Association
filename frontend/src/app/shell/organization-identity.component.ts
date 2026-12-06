import { Component, OnInit, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { HttpErrorResponse } from '@angular/common/http';
import { PlanningApiService } from '../services/planning-api.service';
import { AppStateService } from '../services/app-state.service';
import { IconComponent } from '../components/icon.component';
import { OrganizationCustom, OrganizationIdentity, OrganizationIdentityResult } from '../models/planning.models';
import { NBSP } from '../utils/typography';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { screenRefresh } from '../utils/screen-refresh';

/** Textes de l'identité saisis dans le formulaire. */
type IdentityTexts = Pick<OrganizationCustom, 'name' | 'shortName' | 'appName' | 'since' | 'welcome'>;

/**
 * Administration › Identité, carte « Identité de l'association » (administrateurs seulement ; le serveur refuse les
 * autres) : nom complet, sigle, nom de l'application, année de création, texte d'accueil et logo, au-dessus de la
 * configuration du serveur. Un champ laissé vide reprend la valeur de la configuration, montrée dans le champ et
 * dans son explication. Les textes s'enregistrent ensemble (bouton « Enregistrer ») ; le logo et l'interrupteur de
 * l'année s'appliquent tout de suite. L'identité en vigueur est dans AppStateService.org, mise à jour à chaque réponse.
 */
@Component({
  selector: 'section[app-organization-identity]',
  standalone: true,
  imports: [CommonModule, FormsModule, IconComponent],
  templateUrl: './organization-identity.component.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  host: { class: 'card set-card org-identity' }
})
export class OrganizationIdentityComponent implements OnInit {
  protected readonly state = inject(AppStateService);
  private readonly api = inject(PlanningApiService);

  /** Taille maximale du logo envoyé (la même que celle vérifiée par le serveur) */
  private static readonly MAX_LOGO_BYTES = 1024 * 1024;

  /** Réglages enregistrés et valeurs de la configuration ; null tant qu'ils n'ont pas été lus */
  protected identity: OrganizationIdentity | null = null;
  /** Lecture échouée : la carte propose de réessayer */
  protected loadFailed = false;
  /** Textes en cours de saisie */
  protected draft: IdentityTexts = { name: '', shortName: '', appName: '', since: '', welcome: '' };
  /** Enregistrement des textes, envoi ou retrait du logo en cours */
  protected saving = false;
  protected logoBusy = false;
  protected readonly currentYear = new Date().getFullYear();

  constructor() {
    // Écran actualisé (tiré vers le bas, « Actualiser » du menu du compte) : ce qui est enregistré est relu — pas
    // pendant une saisie, que la relecture remplacerait
    screenRefresh.pipe(takeUntilDestroyed()).subscribe(() => {
      if (!this.dirty && !this.saving && !this.logoBusy) {
        this.load();
      }
    });
  }

  ngOnInit(): void {
    this.load();
  }

  /** GET /api/settings/organization : réglages enregistrés et valeurs de la configuration. */
  protected load(): void {
    this.loadFailed = false;
    this.api.getOrganizationIdentity().subscribe({
      next: (identity) => {
        // Texte saisi pendant la lecture : gardé
        const typing = this.dirty;
        this.identity = identity;
        if (!typing) {
          this.draft = this.textsOf(identity);
        }
      },
      error: () => (this.loadFailed = true)
    });
  }

  /**
   * Valeur appliquée à chaque champ s'il est laissé vide : celle de la configuration ; le nom de l'application suit
   * alors le sigle saisi, et le texte d'accueil le nom saisi.
   */
  protected get fallback(): IdentityTexts {
    const c = this.identity?.configured;
    const name = c?.name ?? '';
    const shortName = c?.shortName ?? '';
    return {
      name,
      shortName,
      appName: c?.appName || this.draft.shortName.trim() || shortName,
      since: c?.since ? String(c.since) : '',
      welcome: c?.welcome || `${this.draft.name.trim() || name}. Bienvenue !`
    };
  }

  /** Un texte saisi diffère de ce qui est enregistré. */
  protected get dirty(): boolean {
    const saved = this.identity ? this.textsOf(this.identity) : this.draft;
    return (Object.keys(saved) as (keyof IdentityTexts)[]).some((k) => this.draft[k].trim() !== saved[k]);
  }

  /** Année montrée dans « À propos » avec ce qui est saisi (vide : aucune). */
  protected get shownSince(): string {
    return this.draft.since.trim() || this.fallback.since;
  }

  /** PUT /api/settings/organization : enregistre les cinq textes (vide : retour à la configuration). */
  protected save(): void {
    if (!this.dirty || this.saving) {
      return;
    }
    const since = this.draft.since.trim();
    if (since && !/^[1-9]\d{3}$/.test(since)) {
      this.state.showToast('Année de création : une année sur quatre chiffres (ex. 1986), ou rien', 6000);
      return;
    }
    this.saving = true;
    this.state.settingsEdited();
    this.api.updateOrganizationIdentity({
      name: this.draft.name.trim(), shortName: this.draft.shortName.trim(), appName: this.draft.appName.trim(), since,
      welcome: this.draft.welcome.trim()
    }).subscribe({
      next: (result) => {
        this.saving = false;
        this.apply(result, true);
        this.state.showToast('Identité de l\'association enregistrée');
      },
      error: (e: HttpErrorResponse) => {
        this.saving = false;
        this.state.onWriteError(e);
      }
    });
  }

  /** Abandonne la saisie : retour aux réglages enregistrés. */
  protected cancel(): void {
    if (this.identity) {
      this.draft = this.textsOf(this.identity);
    }
  }

  /** Affiche ou masque l'année de création dans « À propos », tout de suite (l'année réglée est gardée). */
  protected setSinceHidden(box: HTMLInputElement): void {
    const hidden = !box.checked;
    this.state.settingsEdited();
    this.api.updateOrganizationIdentity({ sinceHidden: hidden }).subscribe({
      next: (result) => {
        this.apply(result, false);
        this.state.showToast(hidden ? 'Année de création masquée dans « À propos »' : 'Année de création affichée dans « À propos »');
      },
      error: (e: HttpErrorResponse) => {
        // L'interrupteur revient à l'état enregistré
        box.checked = !this.identity?.custom.sinceHidden;
        this.state.onWriteError(e);
      }
    });
  }

  /** POST /api/settings/organization/logo : envoie l'image choisie, qui devient le logo de l'association. */
  protected pickLogo(input: HTMLInputElement): void {
    const file = input.files?.[0];
    input.value = '';
    if (!file || this.logoBusy) {
      return;
    }
    if (file.size > OrganizationIdentityComponent.MAX_LOGO_BYTES) {
      this.state.showToast(`Logo : image de 1${NBSP}Mo au plus`, 6000);
      return;
    }
    this.logoBusy = true;
    this.state.settingsEdited();
    this.api.uploadOrganizationLogo(file, file.name).subscribe({
      next: (result) => {
        this.logoBusy = false;
        this.apply(result, false);
        this.state.showToast('Logo de l\'association remplacé');
      },
      error: (e: HttpErrorResponse) => {
        this.logoBusy = false;
        this.state.onWriteError(e);
      }
    });
  }

  /** DELETE /api/settings/organization/logo : retour au logo d'origine, après confirmation. */
  protected removeLogo(): void {
    if (this.logoBusy || !window.confirm('Rétablir le logo d\'origine de l\'application ?\n\nLe logo choisi sera retiré.')) {
      return;
    }
    this.logoBusy = true;
    this.state.settingsEdited();
    this.api.removeOrganizationLogo().subscribe({
      next: (result) => {
        this.logoBusy = false;
        this.apply(result, false);
        this.state.showToast('Logo d\'origine rétabli');
      },
      error: (e: HttpErrorResponse) => {
        this.logoBusy = false;
        this.state.onWriteError(e);
      }
    });
  }

  /** Applique la réponse du serveur ; la saisie en cours n'est remplacée que si ce sont les textes qui ont été enregistrés. */
  private apply(result: OrganizationIdentityResult, texts: boolean): void {
    this.identity = result.identity;
    if (texts) {
      this.draft = this.textsOf(result.identity);
    }
    this.state.applySettings(result.settings);
  }

  private textsOf(identity: OrganizationIdentity): IdentityTexts {
    const { name, shortName, appName, since, welcome } = identity.custom;
    return { name, shortName, appName, since, welcome };
  }
}
