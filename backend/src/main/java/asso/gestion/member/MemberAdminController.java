package asso.gestion.member;

import asso.gestion.member.MemberAdminService.LegacyFunctions;
import asso.gestion.member.MemberAdminService.MembersDto;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Administration › Comptes, « Membres », et Administration › Bureau (administrateurs : règle de SecurityConfig, lecture
 * comprise). Chaque écriture rend la liste à jour.
 */
@RestController
@RequestMapping("/api/admin/members")
public class MemberAdminController {

    public record InactivePayload(Boolean inactive) {}

    public record TransferPayload(Long toMemberId) {}

    public record ReplacePayload(String name) {}

    /** {@code bureau} : membre du bureau ; {@code function} : sa fonction (vide ou absente : aucune). */
    public record BureauPayload(Boolean bureau, String function) {}

    public record LegacyPayload(Boolean dismissed) {}

    private final MemberAdminService members;

    public MemberAdminController(MemberAdminService members) {
        this.members = members;
    }

    /**
     * Membres de la saison demandée ({@code seasonId} absent : celle d'aujourd'hui) : état, poste au bureau, comptes
     * reliés, ce dont chacun a la charge. Une saison terminée se lit ; ses membres ne se modifient pas (409).
     */
    @GetMapping
    public MembersDto list(@RequestParam(required = false) Long seasonId) {
        return members.list(seasonId);
    }

    /** Fait entrer le membre au bureau, change sa fonction ou l'en fait sortir ; rend la liste de sa saison. */
    @PutMapping("/{id}/bureau")
    public MembersDto setBureau(@PathVariable long id, @RequestBody(required = false) BureauPayload payload) {
        return members.setBureau(id, payload == null ? null : payload.bureau(), payload == null ? null : payload.function());
    }

    /** Rappel des anciennes fonctions au bureau (fiches adhérents de la saison demandée), lecture seule. */
    @GetMapping("/bureau-legacy")
    public LegacyFunctions bureauLegacy(@RequestParam(required = false) Long seasonId) {
        return members.bureauLegacy(seasonId);
    }

    /** Masque ({@code dismissed} vrai) ou rétablit ce rappel ; rend le rappel de la saison demandée. */
    @PutMapping("/bureau-legacy")
    public LegacyFunctions dismissBureauLegacy(@RequestParam(required = false) Long seasonId,
                                               @RequestBody(required = false) LegacyPayload payload) {
        return members.dismissBureauLegacy(seasonId, payload == null ? null : payload.dismissed());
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
