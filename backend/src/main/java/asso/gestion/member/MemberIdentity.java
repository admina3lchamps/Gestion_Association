package asso.gestion.member;

import asso.gestion.model.Member;

/**
 * Identité d'une personne parmi les membres : la même d'une saison à l'autre, quel que soit son nom. C'est la
 * <b>seule</b> façon de la lire — en SQL comme en Java — pour relier un compte, un poste au bureau ou une saison
 * suivante à une personne, sans jamais rapprocher deux lignes par leur nom.
 * <p>
 * Valeur effective : {@code COALESCE(person_id, id)}. {@code members.person_id} (V63) est posé à la création d'un
 * membre ({@code person_id = id}) et recopié à la préparation de la saison suivante ; une ligne d'avant V63, jamais
 * récrite, a pour identité son propre identifiant.
 */
public final class MemberIdentity {

    /** Identité effective du membre d'alias {@code m} dans une requête : {@code … FROM members m …}. */
    public static final String PERSON = "COALESCE(m.person_id, m.id)";

    private MemberIdentity() {
    }

    /** Identité effective, en SQL, du membre d'un autre alias que {@code m} (alias écrit par le code, jamais saisi). */
    public static String person(String alias) {
        if (!alias.matches("[a-z][a-z0-9_]*")) {
            throw new IllegalArgumentException("Alias SQL invalide : " + alias);
        }
        return "COALESCE(" + alias + ".person_id, " + alias + ".id)";
    }

    /** Identité effective d'un membre enregistré. */
    public static long personOf(Member member) {
        return personOf(member.getPersonId(), member.getId());
    }

    /** Identité effective d'après les deux colonnes lues ({@code person_id} absent : l'identifiant de la ligne). */
    public static long personOf(Long personId, long id) {
        return personId != null ? personId : id;
    }
}
