/**
 * Comptabilité du bureau (Espace bureau › Comptabilité) : comptes de l'association, recettes, dépenses et mouvements
 * entre comptes, chèques et remises à la banque, justificatifs, section Gym, bilan d'un exercice et son export Excel.
 *
 * <p><b>Qui.</b> Bureau seulement, lecture comprise (règle {@code /api/accounting/**} de SecurityConfig), et seulement
 * une fois qu'un administrateur la lui a ouverte (réglage {@code accountingEnabled}, fermé au départ). Fermée au
 * bureau, elle reste entière pour les administrateurs, qui la préparent avant de l'ouvrir et y travaillent encore une
 * fois refermée : toutes les routes sont alors refusées au bureau ({@link asso.gestion.accounting.AccountingController}),
 * « Annuler » compris ; rien n'est supprimé. Rouvrir un exercice clos : administrateurs.
 *
 * <p><b>Comptabilités à part.</b> À côté de la comptabilité principale, le bureau en crée d'autres, indépendantes
 * ({@code accounting_books} : une section, une fête dont l'association tient les comptes…). Chacune a ses comptes, ses
 * natures et ses exercices (colonne {@code book_id}, absente pour la principale) ; une écriture appartient à la
 * comptabilité de son compte, sans colonne propre. Chaque route désigne la sienne ({@code ?bookId=}, absent : la
 * principale), et ce qui est d'une autre y est introuvable : rien ne passe de l'une à l'autre, ni mouvement, ni remise,
 * ni nature. Toutes les règles ci-dessous valent par comptabilité. Une seule peut être « celle de la Gym » : elle
 * reçoit le rappel des cotisations de l'onglet Gym, et la principale n'a alors plus de « Section Gym » (les écritures
 * qui y sont déjà rattachées le restent). Une comptabilité ne se supprime que sans aucune écriture.
 *
 * <p><b>Exercices.</b> Une comptabilité ne suit pas les saisons de l'application : elle a ses exercices
 * ({@code accounting_exercises}), d'une assemblée générale à l'autre, que le bureau ouvre et clôt à la main. Une
 * écriture appartient à l'exercice dont les dates encadrent la sienne ({@code start_date <= date < end_date}) ;
 * l'exercice suivant commence à la date de clôture du précédent, et les exercices clos forment toujours le début de
 * la liste. Exercice clos : écritures et justificatifs figés, sauf le pointage et le lien d'un chèque avec sa remise ;
 * tant que le suivant n'est pas ouvert, rien ne se saisit. Ce qui dépend de l'état (exercice ouvert, chèque déjà
 * remis) est vérifié dans {@code changeLog.record}, sous son verrou.
 *
 * <p><b>Soldes.</b> Rien n'est stocké : le solde d'un compte au début d'un exercice est son solde de départ (saisi une
 * fois, figé dès qu'un exercice est clos) plus toutes les écritures antérieures.
 * {@link asso.gestion.accounting.AccountingService#overview} rend tout l'écran d'un exercice, et chaque écriture le
 * renvoie.
 *
 * <p><b>Confidentialité.</b> Montant, libellé, tiers, référence et solde de départ sont chiffrés en base (colonnes
 * {@code *_enc}, {@link asso.gestion.crypto.PasswordCipher}) — jamais en clair : sans clé de chiffrement sur le
 * serveur, la comptabilité ne s'ouvre pas au bureau et rien ne s'y écrit. Les sommes se font donc en Java, après
 * déchiffrement. Les libellés inscrits dans l'Historique ne portent ni montant ni texte d'une écriture, et l'Historique
 * masque ces colonnes. Rien ne part par e-mail ni par notification. La sauvegarde (administrateurs) contient ces
 * valeurs en clair, comme les mots de passe de l'Administratif. Le nom d'une comptabilité, d'un compte ou d'une nature
 * n'est pas confidentiel.
 *
 * <p><b>Justificatifs.</b> Photos et PDF reconnus par leur contenu, derrière
 * {@link asso.gestion.accounting.ReceiptStore} : dans SharePoint, sous « Comptabilite » du dossier réservé aux
 * sauvegardes (hors de l'arborescence des membres, réservé aux administrateurs ; une comptabilité à part y a son
 * sous-dossier, « nom (identifiant) »), déposés et relus au nom de l'application. La base ne garde que l'index ; un
 * fichier n'est jamais supprimé par l'application. Un échec du stockage ne sort jamais en 403 (les refus répétés
 * alertent les administrateurs).
 *
 * <p><b>« Annuler ».</b> L'annulation par l'auteur remet des lignes dans leur état d'avant : elle est soumise aux
 * mêmes limites que la saisie par {@link asso.gestion.accounting.AccountingUndoRule}, appréciées dans la comptabilité
 * de la ligne. L'Historique des administrateurs, lui, garde la main.
 */
package asso.gestion.accounting;
