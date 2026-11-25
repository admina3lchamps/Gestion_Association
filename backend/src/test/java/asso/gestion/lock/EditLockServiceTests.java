package asso.gestion.lock;

import asso.gestion.lock.EditLock.Type;
import asso.gestion.security.CurrentUserService;
import asso.gestion.security.CurrentUserService.CurrentUser;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Verrous d'édition (sans Spring) : expiration d'un verrou qui n'est pas renouvelé. */
class EditLockServiceTests {

    private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-11-06T20:00:00Z"));
    private final AtomicReference<CurrentUser> user = new AtomicReference<>();
    private final EditLockService service = new EditLockService(new CurrentUserService() {
        @Override
        public CurrentUser current() {
            return user.get();
        }
    }, new Clock() {
        @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now.get(); }
    });

    private static CurrentUser person(String login, String name) {
        return new CurrentUser(login, name, true, false, false, false, CurrentUserService.Profile.MEMBRE);
    }

    @Test
    void lockExpiresWhenNotRenewed() {
        user.set(person("marie", "Marie Dupont"));
        service.acquire(Type.TASK, 7);

        user.set(person("justine", "Justine Masson"));
        assertThatThrownBy(() -> service.acquire(Type.TASK, 7))
                .isInstanceOf(EditLockedException.class)
                .hasMessageContaining("Marie Dupont");

        // Marie renouvelle avant l'expiration : le verrou est prolongé
        now.set(now.get().plus(Duration.ofSeconds(60)));
        user.set(person("marie", "Marie Dupont"));
        service.acquire(Type.TASK, 7);
        now.set(now.get().plus(Duration.ofSeconds(60)));
        user.set(person("justine", "Justine Masson"));
        assertThat(service.lockedByOther(Type.TASK, 7)).isPresent();

        // Sans renouvellement (navigateur fermé), le verrou expire et Justine peut éditer
        now.set(now.get().plus(EditLockService.TTL));
        assertThat(service.lockedByOther(Type.TASK, 7)).isEmpty();
        assertThat(service.active()).isEmpty();
        assertThat(service.acquire(Type.TASK, 7).displayName()).isEqualTo("Justine Masson");
    }
}
