package asso.gestion.repository;

import asso.gestion.model.AdminAccount;
import org.springframework.data.jpa.repository.JpaRepository;

/** Accès JPA à la table admin_accounts (onglet « Administratif »). */
public interface AdminAccountRepository extends JpaRepository<AdminAccount, Long> {
}
