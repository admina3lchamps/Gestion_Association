// Démarrage de l'application, chargé par index.html avant Angular (fichier séparé : la politique de sécurité du contenu
// (Content-Security-Policy) interdit les scripts écrits directement dans la page).
(function () {
  // Réglage gardé par le navigateur, lu sous le même nom que src/app/utils/storage.ts (qui ne peut pas être importé
  // ici, et qui seul écrit) : clé « org.<nom> »
  function pref(name) {
    return localStorage.getItem('org.' + name);
  }

  // Fond de l'application (thème clair ou sombre) affiché aussitôt, sans écran de chargement ; retiré par Angular
  // Choix enregistré pour ce type d'appareil (AppearanceService : « org.appearance.mobile » / « .desktop ») ; sans choix
  // (thème « Auto »), celui du système
  var dark = window.matchMedia('(prefers-color-scheme: dark)').matches;
  try {
    var mobile = window.matchMedia('(max-width: 768px)').matches
      || (/Android.*Mobile|iPhone|iPod|Windows Phone/i.test(navigator.userAgent || '') && window.innerWidth <= 900);
    var saved = JSON.parse(pref(mobile ? 'appearance.mobile' : 'appearance.desktop') || '{}');
    if (saved && typeof saved.dark === 'boolean') {
      dark = saved.dark;
    }
    // Réglage « Animations » du même appareil (src/app/utils/motion.ts) : posé avant le premier affichage, pour qu'aucune
    // animation ne parte sous le mauvais régime ; « Automatique » (aucune classe) suit le réglage du système
    if (saved && (saved.motion === 'on' || saved.motion === 'reduced')) {
      document.documentElement.classList.add(saved.motion === 'on' ? 'motion-on' : 'motion-reduce');
    }
  } catch (e) {
    // Stockage indisponible ou valeur illisible : thème du système
  }
  document.documentElement.style.background = dark ? '#0d1117' : '#f5f7fb';

  // Application installable : page « Pas de connexion » quand le réseau est indisponible (public/sw.js)
  if ('serviceWorker' in navigator) {
    window.addEventListener('load', function () {
      navigator.serviceWorker.register('/sw.js').catch(function () {});
    });
  }
})();
