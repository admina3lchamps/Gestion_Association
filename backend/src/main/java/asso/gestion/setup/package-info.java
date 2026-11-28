/**
 * Premier démarrage sur une base de données.
 * <p>
 * {@link asso.gestion.setup.FirstStart} marque la base comme « déjà mise en service » et, à la demande
 * ({@code ORG_START_EMPTY=true}, {@code asso.org.start-empty}), retire d'une base réellement neuve les données d'exemple
 * que les migrations Flyway y ont mises, pour qu'une autre association parte d'une application vide. Le marqueur est
 * posé au premier démarrage dans tous les cas : la variable n'a ensuite plus aucun effet, et aucune donnée d'une base
 * en service ne peut être supprimée.
 * <p>
 * {@link asso.gestion.setup.MigrationData} décrit ce que les migrations laissent dans une base neuve (données
 * d'exemple à retirer, paramétrage à garder) et vérifie qu'une base en est toujours exactement là. <b>Une migration
 * qui insère ou modifie des lignes doit y être reportée</b> (le test {@code FirstStartTests} échoue sinon et affiche
 * les valeurs attendues).
 * <p>
 * {@link asso.gestion.setup.InstallationReminders} rejoue, quand les données viennent d'être remplacées sans
 * redémarrage (import d'une sauvegarde), les rappels Flyway qu'une installation joint à son image et que Flyway
 * n'exécute sinon qu'au démarrage.
 */
package asso.gestion.setup;
