import { Directive, ElementRef, EventEmitter, Input, NgZone, OnDestroy, OnInit, Output } from '@angular/core';

/**
 * Geste « glisser vers le bas » au doigt sur un bouton (image du compte : changer de compte, comme dans les applications
 * Google). Le bouton suit le doigt ; relâché au-delà du seuil, `swipedDown` est émis, sinon il revient en place. Un
 * simple toucher garde son action habituelle (`click`). Classes posées pendant le geste : `swiping`, puis `swipe-ready`
 * une fois le seuil atteint.
 */
@Directive({
  selector: '[appSwipeDown]',
  standalone: true
})
export class SwipeDownDirective implements OnInit, OnDestroy {
  /** Distance (px) à parcourir vers le bas pour déclencher l'action */
  private static readonly THRESHOLD = 44;
  /** Déplacement maximal du bouton sous le doigt */
  private static readonly MAX_SHIFT = 34;

  @Input('appSwipeDown') enabled: boolean | '' = true;
  @Output() swipedDown = new EventEmitter<void>();

  private startX = 0;
  private startY = 0;
  private tracking = false;
  private swiping = false;
  private distance = 0;
  private ignoreClickUntil = 0;

  private readonly onStart = (e: TouchEvent) => {
    if (this.enabled === false || e.touches.length !== 1) {
      return;
    }
    this.tracking = true;
    this.swiping = false;
    this.distance = 0;
    this.startX = e.touches[0].clientX;
    this.startY = e.touches[0].clientY;
  };

  private readonly onMove = (e: TouchEvent) => {
    if (!this.tracking || e.touches.length !== 1) {
      return;
    }
    const dx = e.touches[0].clientX - this.startX;
    const dy = e.touches[0].clientY - this.startY;
    if (!this.swiping) {
      if (Math.abs(dx) > 12 && Math.abs(dx) > Math.abs(dy)) {
        this.tracking = false;
        return;
      }
      if (dy < 8) {
        return;
      }
      this.swiping = true;
      this.host.classList.add('swiping');
    }
    // Le geste ne doit ni faire défiler la page ni déclencher l'actualisation par tirage du navigateur
    e.preventDefault();
    this.distance = Math.max(0, dy);
    const shift = Math.min(SwipeDownDirective.MAX_SHIFT, this.distance * 0.6);
    this.host.style.transform = `translateY(${shift}px)`;
    this.host.classList.toggle('swipe-ready', this.distance >= SwipeDownDirective.THRESHOLD);
  };

  private readonly onEnd = (e: TouchEvent) => {
    if (!this.tracking) {
      return;
    }
    this.tracking = false;
    const done = this.swiping && e.type === 'touchend' && this.distance >= SwipeDownDirective.THRESHOLD;
    if (this.swiping) {
      // Le relâchement d'un glissement n'est pas un toucher : pas d'ouverture du menu
      this.ignoreClickUntil = Date.now() + 500;
      e.preventDefault();
    }
    this.swiping = false;
    this.host.classList.remove('swiping', 'swipe-ready');
    this.host.style.transform = '';
    if (done) {
      this.zone.run(() => this.swipedDown.emit());
    }
  };

  private readonly onClick = (e: MouseEvent) => {
    if (Date.now() < this.ignoreClickUntil) {
      e.preventDefault();
      e.stopImmediatePropagation();
    }
  };

  constructor(private el: ElementRef<HTMLElement>, private zone: NgZone) {}

  private get host(): HTMLElement {
    return this.el.nativeElement;
  }

  ngOnInit(): void {
    this.zone.runOutsideAngular(() => {
      this.host.addEventListener('touchstart', this.onStart, { passive: true });
      this.host.addEventListener('touchmove', this.onMove, { passive: false });
      this.host.addEventListener('touchend', this.onEnd, { passive: false });
      this.host.addEventListener('touchcancel', this.onEnd, { passive: false });
      this.host.addEventListener('click', this.onClick, true);
    });
  }

  ngOnDestroy(): void {
    this.host.removeEventListener('touchstart', this.onStart);
    this.host.removeEventListener('touchmove', this.onMove);
    this.host.removeEventListener('touchend', this.onEnd);
    this.host.removeEventListener('touchcancel', this.onEnd);
    this.host.removeEventListener('click', this.onClick, true);
  }
}
