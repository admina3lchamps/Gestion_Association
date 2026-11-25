package asso.gestion.message;

import asso.gestion.history.ChangeLogService;
import asso.gestion.message.UserMessageService.ActiveMessageDto;
import asso.gestion.message.UserMessageService.DismissKind;
import asso.gestion.message.UserMessageService.MessageDto;
import asso.gestion.message.UserMessageService.MessagePayload;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Locale;

/**
 * Messages aux utilisateurs. Gestion réservée au bureau (règles d'accès HTTP, modifications dans l'Historique) ;
 * lecture des messages, « ne plus afficher » et historique personnel (effacement) pour tous les membres.
 * Les règles correspondantes sont dans SecurityConfig ({@code GET /api/messages} : bureau ; {@code /active},
 * {@code /inbox}, {@code /{id}/dismiss} : tous les membres). Le mail du bureau à tous les membres est dans
 * {@code mail.BureauMailController}.
 */
@RestController
@RequestMapping("/api/messages")
public class UserMessageController {

    private final UserMessageService messages;
    private final ChangeLogService changeLog;

    public UserMessageController(UserMessageService messages, ChangeLogService changeLog) {
        this.messages = messages;
        this.changeLog = changeLog;
    }

    /** Messages à afficher aujourd'hui à l'utilisateur courant. */
    @GetMapping("/active")
    public List<ActiveMessageDto> active() {
        return messages.active();
    }

    /** Historique personnel : messages déjà parus, y compris terminés, sauf ceux effacés par l'utilisateur. */
    @GetMapping("/inbox")
    public List<ActiveMessageDto> inbox() {
        return messages.inbox();
    }

    @DeleteMapping("/inbox/{id}")
    public ResponseEntity<Void> deleteFromInbox(@PathVariable Long id) {
        messages.dismiss(id, DismissKind.DELETED);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/inbox")
    public ResponseEntity<Void> clearInbox() {
        messages.clearInbox();
        return ResponseEntity.noContent().build();
    }

    /** kind = popup (« Ne plus afficher » de la fenêtre) ou pinned (fermeture du message épinglé). */
    @PostMapping("/{id}/dismiss")
    public ResponseEntity<Void> dismiss(@PathVariable Long id, @RequestParam(defaultValue = "popup") String kind) {
        DismissKind k;
        try {
            k = DismissKind.valueOf(kind.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Type inconnu : " + kind);
        }
        messages.dismiss(id, k);
        return ResponseEntity.noContent().build();
    }

    /** Gestion des messages (bureau). */
    @GetMapping
    public List<MessageDto> list() {
        return messages.list();
    }

    @PostMapping
    public MessageDto create(@RequestBody MessagePayload payload) {
        return changeLog.record("Ajout du message « " + payload.title() + " »", () -> messages.create(payload));
    }

    @PutMapping("/{id}")
    public MessageDto update(@PathVariable Long id, @RequestBody MessagePayload payload) {
        return changeLog.record("Modification du message « " + messages.title(id) + " »", () -> messages.update(id, payload));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        changeLog.record("Suppression du message « " + messages.title(id) + " »", () -> messages.delete(id));
        return ResponseEntity.noContent().build();
    }
}
