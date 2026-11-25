# Sécurité

## Signaler une faille

Ne pas ouvrir de ticket public. Utiliser le signalement privé de GitHub (onglet « Security » du dépôt
<https://github.com/admina3lchamps/Gestion_Association>, « Report a vulnerability »). Indiquer la version (fenêtre « À propos »), les étapes pour reproduire et l'effet constaté. Aucune
donnée personnelle réelle ni aucun secret dans le signalement.

## Versions suivies

Seule la dernière version publiée reçoit des corrections.

## Rappels pour qui installe l'application

- Les secrets (certificat Entra ID, clé de chiffrement, compte de service des notifications) se règlent par des
  variables d'environnement ou un coffre de clés, jamais dans le dépôt (README, « Déploiement sur Microsoft Azure »).
- L'export de sauvegarde contient des données personnelles et les mots de passe de l'onglet Administratif en clair :
  le supprimer après usage.
