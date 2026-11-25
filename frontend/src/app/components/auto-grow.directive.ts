import { AfterViewChecked, Directive, ElementRef, HostListener } from '@angular/core';

/**
 * Zone de texte qui s'agrandit au fil de la saisie, et lorsqu'on clique dedans si elle contient déjà un long texte
 * (hauteur limitée à 60 % de l'écran, défilement au-delà). Zone non modifiable (consultation) : texte entier affiché
 * directement, puisqu'elle ne peut pas recevoir le clic.
 */
@Directive({
  selector: 'textarea[appAutoGrow]',
  standalone: true
})
export class AutoGrowDirective implements AfterViewChecked {
  private sizedValue?: string;

  constructor(private el: ElementRef<HTMLTextAreaElement>) {}

  ngAfterViewChecked(): void {
    const t = this.el.nativeElement;
    if (t.disabled && t.value !== this.sizedValue) {
      this.sizedValue = t.value;
      this.resize();
    }
  }

  @HostListener('focus')
  @HostListener('input')
  resize(): void {
    const t = this.el.nativeElement;
    if (!t.offsetParent) {
      return;
    }
    const borders = t.offsetHeight - t.clientHeight;
    const initial = t.offsetHeight;
    t.style.height = 'auto';
    const max = Math.round(window.innerHeight * 0.6);
    const wanted = t.scrollHeight + borders;
    // Jamais plus petite que la taille initiale (nombre de lignes de la zone)
    t.style.height = `${Math.min(Math.max(wanted, initial), max)}px`;
    t.style.overflowY = wanted > max ? 'auto' : 'hidden';
  }
}
