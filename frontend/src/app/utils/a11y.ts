/**
 * Accessibilité : petites fonctions appliquées à toute la page après chaque rendu (voir AppComponent.ngAfterViewChecked),
 * pour ne pas avoir à répéter les mêmes attributs dans chaque gabarit.
 */

let nextFieldId = 0;

/**
 * Relie chaque libellé d'une ligne de formulaire (`<div class="form-row"><label>…</label><input …></div>`) à son champ
 * (attributs `for` / `id`) : un lecteur d'écran annonce alors le libellé, et cliquer sur le libellé place le curseur
 * dans le champ. Les libellés déjà reliés, ou qui contiennent eux-mêmes le champ (cases à cocher), sont ignorés.
 */
export function linkFormLabels(root: ParentNode = document): void {
  root.querySelectorAll<HTMLLabelElement>('.form-row > label:not([for])').forEach((label) => {
    const control = label.parentElement?.querySelector<HTMLElement>('input, select, textarea');
    if (!control || label.contains(control)) {
      return;
    }
    control.id ||= `champ-${++nextFieldId}`;
    label.htmlFor = control.id;
  });
}

/**
 * Lignes et blocs cliquables (classe `tappable` : ouvrir une fiche) : atteignables au clavier avec Tab.
 * La touche Entrée est gérée par AppComponent.onActivateKey().
 */
export function makeTappableFocusable(root: ParentNode = document): void {
  root.querySelectorAll<HTMLElement>('.tappable:not([tabindex])').forEach((el) => {
    if (!el.matches('button, a, input, select, textarea')) {
      el.tabIndex = 0;
    }
  });
}
