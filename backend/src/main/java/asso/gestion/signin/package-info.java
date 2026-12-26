/**
 * Journal des connexions échouées : uniquement ce qui parvient à l'application, jamais les mots de passe
 * refusés par Microsoft. Les tentatives sont regroupées et bornées par {@link asso.gestion.signin.SignInFailureLog},
 * qui les écrit sur un fil à part : une connexion n'attend jamais le journal.
 * Pays estimé sur place, nom DNS cherché après la réponse, sans appel à un service de géolocalisation.
 */
package asso.gestion.signin;
