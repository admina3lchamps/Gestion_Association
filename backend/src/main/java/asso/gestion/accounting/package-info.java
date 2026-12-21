/**
 * Comptabilité du bureau (Espace bureau › Comptabilité) : comptes de l'association, recettes, dépenses et mouvements
 * entre comptes, rattachements et soldes suivis, chèques et remises à la banque, justificatifs, section Gym, bilan
 * d'un exercice, son classeur Excel et celui de toutes les comptabilités.
 *
 * <p><b>Modifier.</b> Les administrateurs modifient toujours ; le bureau consulte seulement, sauf les comptes que
 * l'administrateur désigne (colonne {@code app_users.accounting_editor}, {@link AccountingEditorsController}) :
 * {@link AccountingService#requireWrite()} refuse (403) toute écriture autre, l'export excepté. Le droit ne s'ouvre
 * qu'au compte relié par un administrateur à un membre du bureau de la saison (lien par l'identifiant de la personne,
 * {@code user_member_links.person_id}) — jamais à un compte rapproché par son nom ou son adresse ; il se retire
 * toujours.
 *
 * <p><b>Qui.</b> Bureau seulement, lecture comprise (règle {@code /api/accounting/**} de SecurityConfig), et seulement
 * une fois qu'un administrateur la lui a ouverte en <b>affichant son onglet</b> dans « Menus et onglets », sur
 * ordinateur ou sur smartphone ({@code SettingsService.accountingEnabled} — il n'y a pas d'autre interrupteur). Elle
 * est fermée au départ, et dès que l'onglet est masqué sur les deux appareils. Fermée au bureau, elle reste entière
 * pour les administrateurs, sur ordinateur comme sur smartphone : ils la préparent avant de l'ouvrir et y travaillent
 * encore une fois refermée ; toutes les routes sont alors refusées au bureau
 * ({@link asso.gestion.accounting.AccountingController}), « Annuler » compris ; rien n'est supprimé. Rouvrir un
 * exercice clos : administrateurs.
 *
 * <p><b>Comptabilités à part.</b> À côté de la comptabilité principale, le bureau en crée d'autres, indépendantes
 * ({@code accounting_books} : une section, une fête dont l'association tient les comptes…). Chacune a ses comptes, ses
 * natures et ses exercices (colonne {@code book_id}, absente pour la principale) ; une écriture appartient à la
 * comptabilité de son compte, sans colonne propre. Chaque route désigne la sienne ({@code ?bookId=}, absent : la
 * principale), et ce qui est d'une autre y est introuvable : rien ne passe de l'une à l'autre, ni mouvement, ni remise,
 * ni nature. Toutes les règles ci-dessous valent par comptabilité. Une seule peut être « celle de la Gym » : elle
 * reçoit le rappel des cotisations de l'onglet Gym, et la principale n'a alors plus de « Section Gym » (les écritures
 * qui y sont déjà rattachées le restent). Une comptabilité ne se supprime que sans aucune écriture.
 * Une comptabilité créée à part alors que son argent est sur les comptes de l'association se <b>réunit</b> avec la
 * principale ({@link asso.gestion.accounting.AccountingMergeService}) : ses écritures y passent, sur les comptes du
 * même type ; son solde de départ n'est jamais ajouté à un compte, et rien ne s'affiche de plus — il est gardé comme
 * solde de départ du rattachement choisi, dont le solde n'est suivi que si le trésorier le demande.
 *
 * <p><b>Rattachements.</b> Une recette ou une dépense a un seul rattachement : le fonctionnement général (aucune
 * marque), la « Section Gym » (colonne {@code gym}), un événement du planning ({@code event_id}) ou un rattachement
 * ajouté par le trésorier ({@code scope_id} → {@code accounting_scopes}, propres à chaque comptabilité :
 * {@link asso.gestion.accounting.AccountingScopeService}). Un rattachement — la « Section Gym » comprise, dont les
 * réglages ont une ligne marquée {@code gym} dans cette table — peut <b>suivre son solde</b> : solde de départ +
 * recettes − dépenses rattachées, reporté d'un exercice au suivant. C'est une part de l'argent des comptes : ni ce
 * solde ni son solde de départ n'entrent dans un compte ou dans leur total.
 *
 * <p><b>Modes de paiement.</b> Six modes d'origine, fixes (codes {@code CHEQUE}, {@code ESPECES}… ; chèque et espèces
 * ont un rôle), et ceux qu'ajoute le trésorier ({@code accounting_payment_modes}, communs à toutes les comptabilités :
 * {@link asso.gestion.accounting.AccountingModeService}), qu'une écriture porte par le code « M » suivi de
 * l'identifiant, dans la même colonne {@code payment_mode} — sans clé étrangère.
 *
 * <p><b>Dépense en attente.</b> Une dépense peut être « en attente » ou « en cours » (colonne {@code pending}) :
 * elle reste dans le Journal mais n'entre dans <b>aucune</b> somme — soldes, totaux, natures, rattachements, chèques
 * émis — tant qu'elle n'est pas définitive ; elle ne se pointe pas, et un exercice ne se clôt pas tant qu'il en
 * contient une datée d'avant la clôture. C'est la seule écriture qui se date <b>dans le futur</b> (cinq ans au plus) :
 * la rendre définitive demande une date passée ou celle du jour ; datée du jour de la clôture ou après, elle
 * n'empêche pas de clore et attend l'exercice suivant.
 *
 * <p><b>Plusieurs écritures à la fois.</b> Le Journal modifie ({@code PUT /entries/bulk} : rattachement, nature, mode
 * de paiement, compte, état, pointage — jamais la date, le montant ni les textes) ou supprime
 * ({@code POST /entries/bulk-delete}) jusqu'à 200 écritures de la comptabilité visée, <b>toutes ou aucune</b> : chacune
 * passe les contrôles de la saisie d'une écriture, sous le verrou de l'Historique, et le premier refus dit laquelle et
 * pourquoi sans que rien soit changé. Une seule action de l'Historique, que son auteur défait d'un coup.
 *
 * <p><b>Classeurs.</b> {@link asso.gestion.accounting.AccountingExportService} : celui d'un exercice (le bilan que le
 * trésorier présente à l'assemblée générale) et celui de <b>toutes les comptabilités et de tous leurs exercices</b>
 * ({@code POST /export?all=true}), copie complète lisible sans l'application. Mêmes chiffres qu'à l'écran, même
 * présentation ({@link asso.gestion.accounting.WorkbookLook}) ; ces deux routes ne déposent rien ailleurs que sur
 * l'appareil.
 *
 * <p><b>Export planifié.</b> À 1 h (heure de Paris), à la fréquence choisie par les administrateurs
 * ({@link asso.gestion.accounting.ExportFrequency} : le samedi sans choix, chaque jour, ou le 1er du mois — le
 * passage a lieu chaque nuit, le service retient les jours), le serveur dépose de lui-même le classeur
 * complet dans SharePoint ({@link asso.gestion.accounting.WeeklyExportService},
 * {@link asso.gestion.accounting.WeeklyExportScheduler}), sous « Comptabilite/Exports » du dossier réservé aux
 * sauvegardes, au nom de l'application ({@link asso.gestion.accounting.ExportArchive}) : une copie de secours pour
 * les <b>administrateurs</b>, qui ne dépend pas de l'ouverture au bureau. Douze classeurs gardés (trente en
 * quotidien) ; production
 * seulement ; rien tant que la comptabilité est vide. Son état et « Exporter maintenant » sont aux administrateurs
 * seuls — routes {@code /api/backup/accounting-export}
 * ({@link asso.gestion.accounting.WeeklyExportController}), hors de {@code /api/accounting}, que le bureau lit.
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
 * fois, figé dès qu'un exercice est clos) plus toutes les écritures antérieures ; de même le solde suivi d'un
 * rattachement.
 *
 * <p><b>Compte compté dans un autre</b> (compte « virtuel » : {@code accounting_accounts.counted_in_id}, V51). Un
 * compte tenu dans l'application qui n'est, à la banque, qu'une part d'un vrai compte — une section sans compte en
 * banque à elle. Rien n'est déplacé : ses écritures restent les siennes. À la lecture seulement
 * ({@link asso.gestion.accounting.AccountingService#overview}), ses recettes, ses dépenses et ses mouvements comptent
 * <b>aussi</b> dans le compte qui le reçoit — <b>jamais son solde de départ</b>, de l'argent déjà compris dans celui
 * de ce compte — ; lui garde ses propres chiffres, solde de départ compris, et sort du total et de la trésorerie
 * (Bilan et classeurs : « hors total » ; l'écran ne lui donne pas de case parmi les soldes du Journal — ce solde
 * n'est l'argent d'aucun compte). Pas de chaîne, jamais le compte des chèques à déposer,
 * même comptabilité ; figé dès qu'un exercice est clos, comme un solde de départ (il entre dans les soldes de tous les
 * exercices). Une référence qui ne tient pas (compte disparu, autre comptabilité, chaîne) est ignorée à la lecture :
 * le compte est alors ordinaire. Pas de clé étrangère : l'ordre de reprise d'une sauvegarde et l'« Annuler » de
 * l'Historique ne supporteraient pas une table qui se cite elle-même. En échange, deux gardes : toute écriture sur les
 * comptes efface d'abord les références sans effet de la comptabilité (elles n'en prendront pas un plus tard, sans que
 * personne l'ait demandé — numéro d'un compte disparu repris après un import, type changé, chaîne défaite) ; et
 * « Annuler » ne remet jamais un compte dans un état que la saisie refuse, jugé avec les autres comptes tels qu'ils
 * sont à cet instant ({@link asso.gestion.accounting.AccountingUndoRule}).
 * {@link asso.gestion.accounting.AccountingService#overview} rend tout l'écran d'un exercice, et chaque écriture le
 * renvoie.
 *
 * <p><b>Prévision des salaires du professeur de Gym</b> ({@link asso.gestion.accounting.AccountingForecastService}) :
 * {@code accounting_gym_salary_rates}, V57, garde un historique chiffré par activité et date d'effet inclusive
 * (activité + date uniques). Pour chaque séance, le dernier taux de son activité à cette date s'applique ; un taux
 * absent rend le montant inconnu. Là où la Gym est tenue — sa comptabilité, sinon la principale
 * ({@code AccountingService.keepsGym}) —, {@code Overview.gymForecast} présente les mois depuis le début de la saison
 * courante jusqu'au dernier mois planifié dans l'horizon de vingt-quatre mois, par activité. Un total est rendu
 * seulement si tous les taux nécessaires sont connus. Les séances viennent du calendrier de chaque activité
 * (stockage historique {@code gym_sessions} ou {@code gym_activity_sessions}), non annulées ; le catalogue et les
 * données de chaque activité sont isolés par identifiant, et l'archivage conserve les données en lecture seule.
 * L'ancienne table
 * {@code accounting_gym_forecast} (V52) reste synchronisée avec le taux courant de l'activité historique : une version
 * précédente garde son estimation, sans connaître l'historique ni les autres activités. La prévision reste une
 * estimation : rien n'est écrit dans les comptes, et elle n'entre dans aucune somme ni aucun classeur.
 *
 * <p><b>Confidentialité.</b> Montant, libellé, tiers, référence, solde de départ et tarif par séance sont chiffrés en base (colonnes
 * {@code *_enc}, {@link asso.gestion.crypto.PasswordCipher}) — jamais en clair : sans clé de chiffrement sur le
 * serveur, la comptabilité ne s'ouvre pas au bureau et rien ne s'y écrit. Les sommes se font donc en Java, après
 * déchiffrement. Les libellés inscrits dans l'Historique ne portent ni montant ni texte d'une écriture, et l'Historique
 * masque ces colonnes. Rien ne part par e-mail ni par notification. La sauvegarde (administrateurs) contient ces
 * valeurs en clair, comme les mots de passe de l'Administratif. Le nom d'une comptabilité, d'un compte, d'une nature,
 * d'un rattachement ou d'un mode de paiement n'est pas confidentiel.
 *
 * <p><b>Justificatifs.</b> Photos et PDF reconnus par leur contenu, derrière
 * {@link asso.gestion.accounting.ReceiptStore} : dans SharePoint, sous « Comptabilite » du dossier réservé aux
 * sauvegardes (hors de l'arborescence des membres, réservé aux administrateurs ; une comptabilité à part y a son
 * sous-dossier, « nom (identifiant) »), déposés et relus au nom de l'application. La base ne garde que l'index ; un
 * fichier indexé n'est jamais supprimé par l'application (seul l'est un fichier déposé dont l'index a échoué). Un
 * échec du stockage ne sort jamais en 403 (les refus répétés alertent les administrateurs).
 *
 * <p><b>« Annuler ».</b> L'annulation par l'auteur remet des lignes dans leur état d'avant : elle est soumise aux
 * mêmes limites que la saisie par {@link asso.gestion.accounting.AccountingUndoRule}, appréciées dans la comptabilité
 * de la ligne — défaire une réouverture, c'est reclôturer : aux conditions d'une clôture (aucune dépense en attente
 * dans l'exercice, aucun exercice précédent resté ouvert). L'Historique des administrateurs, lui, garde la main — c'est par lui que se défait la réunion d'une
 * comptabilité à part.
 *
 * <p><b>Retour à la version précédente.</b> Les tables et colonnes ajoutées depuis (V49 : rattachements, modes de
 * paiement, {@code scope_id}, {@code pending} ; V51 : {@code counted_in_id} ; V52 : {@code accounting_gym_forecast} ;
 * V57 : {@code accounting_gym_salary_rates}) sont ignorées par une version plus ancienne, qui garde le tarif courant
 * de l'activité historique dans {@code accounting_gym_forecast}, compterait donc une dépense en attente, montrerait comme deux
 * comptes ordinaires — l'un ajouté au total — un compte et celui qui est compté en lui, et n'aurait pas la prévision
 * des salaires : voir {@code docs/deploiement-azure.md}, « Revenir à la version précédente ».
 */
package asso.gestion.accounting;
