import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { AppStateService } from '../services/app-state.service';
import { IconComponent } from '../components/icon.component';
import { SharePointBrowserComponent } from '../components/sharepoint-browser.component';

/**
 * Ressources › Documents : explorateur de la bibliothèque SharePoint de l'association quand elle est configurée, sinon lien
 * vers le site SharePoint (sans lien connu : l'écran dit que SharePoint n'est pas configuré). Sur smartphone, le geste
 * « retour » remonte d'abord au dossier parent (AppComponent).
 */
@Component({
  selector: 'section[app-docs-page]',
  standalone: true,
  imports: [CommonModule, IconComponent, SharePointBrowserComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  template: `
    <app-sharepoint-browser *ngIf="state.sharePointConfig?.enabled; else linkOnly" [config]="state.sharePointConfig"
                            [canWrite]="!state.readOnlyBlocked && !state.readOnlyView"></app-sharepoint-browser>
    <ng-template #linkOnly>
      <div class="empty">
        <div class="empty-ill"><app-icon name="cloud"></app-icon></div>
        <h3>Documents de l'association</h3>
        <p *ngIf="state.sharepointUrl">Les documents partagés sont rangés dans SharePoint.</p>
        <p *ngIf="!state.sharepointUrl">Aucune bibliothèque de documents n'est reliée à l'application : SharePoint n'est pas configuré.</p>
        <a class="btn primary" *ngIf="state.sharepointUrl" [href]="state.sharepointUrl" target="_blank" rel="noopener"><app-icon class="sm" name="link"></app-icon>Ouvrir SharePoint</a>
      </div>
    </ng-template>`
})
export class DocsPageComponent {
  protected readonly state = inject(AppStateService);
}
