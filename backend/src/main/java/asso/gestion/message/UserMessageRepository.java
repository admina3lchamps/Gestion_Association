package asso.gestion.message;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/** Accès JPA à la table user_messages. */
public interface UserMessageRepository extends JpaRepository<UserMessage, Long> {

    List<UserMessage> findAllByOrderByIdDesc();

    List<UserMessage> findByPinnedTrue();
}
