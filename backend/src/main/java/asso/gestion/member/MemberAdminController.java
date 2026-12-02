package asso.gestion.member;

import asso.gestion.member.MemberAdminService.MembersDto;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Administration › Comptes, « Membres » (administrateurs : règle de SecurityConfig, lecture comprise). Chaque écriture
 * rend la liste à jour.
 */
@RestController
@RequestMapping("/api/admin/members")
public class MemberAdminController {

    public record InactivePayload(Boolean inactive) {}

    public record TransferPayload(Long toMemberId) {}

    public record ReplacePayload(String name) {}

    private final MemberAdminService members;

    public MemberAdminController(MemberAdminService members) {
        this.members = members;
    }

    /** Membres de la saison d'aujourd'hui : état, compte relié, ce dont chacun a la charge. */
    @GetMapping
    public MembersDto list() {
        return members.list();
    }

    /** Désactive ({@code inactive} vrai) ou réactive le membre. */
    @PutMapping("/{id}/inactive")
    public MembersDto setInactive(@PathVariable long id, @RequestBody(required = false) InactivePayload payload) {
        return members.setInactive(id, payload == null ? null : payload.inactive());
    }

    /** Transfère tout ce dont il a la charge à un autre membre actif. */
    @PostMapping("/{id}/transfer")
    public MembersDto transfer(@PathVariable long id, @RequestBody(required = false) TransferPayload payload) {
        return members.transfer(id, payload == null ? null : payload.toMemberId());
    }

    /** Le remplace par un nouvel arrivant, qui reçoit sa charge ; l'ancien est désactivé. */
    @PostMapping("/{id}/replace")
    public MembersDto replace(@PathVariable long id, @RequestBody(required = false) ReplacePayload payload) {
        return members.replace(id, payload == null ? null : payload.name());
    }

    /** Supprime un membre ajouté par erreur (ni charge, ni présence notée). */
    @DeleteMapping("/{id}")
    public MembersDto delete(@PathVariable long id) {
        return members.delete(id);
    }
}
