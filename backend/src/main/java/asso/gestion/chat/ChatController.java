package asso.gestion.chat;

import asso.gestion.favorite.FavoriteService;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** API de la messagerie : tous les membres (règles d'accès HTTP), chaque droit étant vérifié par {@link ChatService}. */
@RestController
@RequestMapping("/api/chat")
public class ChatController {

    /** {@code kind} : DIRECT (une personne dans {@code members}) ou GROUP ({@code title} et participants). */
    public record ConversationPayload(String kind, String title, List<String> members) {}

    /** {@code attachment} : sondage, message du bureau, photos, document ou lien interne. */
    public record MessagePayload(String body, String image, ChatService.AttachmentPayload attachment) {}

    public record ReadPayload(Long upTo) {}

    private final ChatService chat;

    public ChatController(ChatService chat) {
        this.chat = chat;
    }

    @GetMapping("/conversations")
    public List<ChatService.Conversation> conversations() {
        return chat.conversations();
    }

    @GetMapping("/unread")
    public ChatService.Unread unread() {
        return chat.unread();
    }

    @GetMapping("/users")
    public List<ChatService.Person> users() {
        return chat.users();
    }

    /** Liste de choix ou cible d'un lien reçu, sans contenu de fiche. */
    @GetMapping("/links/{target}")
    public List<FavoriteService.LinkTarget> links(@PathVariable String target, @RequestParam(required = false) Long seasonId,
                                                 @RequestParam(required = false) Long id) {
        return chat.links(target, seasonId, id);
    }

    @PostMapping("/conversations")
    public ChatService.Conversation create(@RequestBody ConversationPayload payload) {
        if (payload.members() == null) {
            throw new IllegalArgumentException("Choisissez au moins une personne");
        }
        if (ChatService.GROUP.equals(payload.kind())) {
            return chat.createGroup(payload.title(), payload.members());
        }
        if (!ChatService.DIRECT.equals(payload.kind()) || payload.members().size() != 1) {
            throw new IllegalArgumentException("Conversation incorrecte");
        }
        return chat.openDirect(payload.members().get(0));
    }

    @PutMapping("/conversations/{id}")
    public ChatService.Conversation update(@PathVariable long id, @RequestBody ConversationPayload payload) {
        return chat.updateGroup(id, payload.title(), payload.members());
    }

    /** Conversation à deux : retirée de sa propre messagerie ; groupe : supprimé pour tous par la personne qui le gère. */
    @DeleteMapping("/conversations/{id}")
    public void delete(@PathVariable long id) {
        chat.deleteConversation(id);
    }

    @PostMapping("/conversations/{id}/leave")
    public void leave(@PathVariable long id) {
        chat.leave(id);
    }

    @GetMapping("/conversations/{id}/messages")
    public ChatService.MessagePage messages(@PathVariable long id, @RequestParam(required = false) Long after,
                                            @RequestParam(required = false) Long before,
                                            @RequestParam(required = false) Long from) {
        return chat.messages(id, after, before, from);
    }

    @PostMapping("/conversations/{id}/messages")
    public ChatService.Message send(@PathVariable long id, @RequestBody MessagePayload payload) {
        return chat.send(id, payload.body(), payload.image(), payload.attachment());
    }

    @PostMapping("/conversations/{id}/read")
    public void read(@PathVariable long id, @RequestBody(required = false) ReadPayload payload) {
        chat.markRead(id, payload == null ? null : payload.upTo());
    }

    @DeleteMapping("/messages/{id}")
    public void deleteMessage(@PathVariable long id) {
        chat.deleteMessage(id);
    }

    /** Une photo privée ne doit pas rester dans le cache du navigateur après un changement de compte. */
    @GetMapping("/messages/{id}/image")
    public ResponseEntity<byte[]> image(@PathVariable long id) {
        ChatService.Image image = chat.image(id);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(image.contentType()))
                .cacheControl(CacheControl.noStore())
                .body(image.bytes());
    }
}
