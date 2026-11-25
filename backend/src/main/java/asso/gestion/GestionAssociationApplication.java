package asso.gestion;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Point d'entrée de l'application « Gestion Association » : API REST (Spring Boot) et fichiers de
 * l'interface Angular, servis par le même serveur. Organisation du code : voir les fichiers {@code package-info.java}
 * de chaque paquet.
 */
@SpringBootApplication
public class GestionAssociationApplication {

    public static void main(String[] args) {
        // Le conteneur tourne en UTC : sans cela, les dates et heures calculées par défaut (historique, changement de
        // saison, CURRENT_TIMESTAMP de la base) seraient décalées d'une à deux heures par rapport à l'heure française
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Europe/Paris"));
        SpringApplication.run(GestionAssociationApplication.class, args);
    }
}
