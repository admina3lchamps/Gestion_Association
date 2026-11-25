package asso.gestion.crypto;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Au démarrage : chiffre les mots de passe « Administratif » encore en clair, dans la table admin_accounts et dans
 * l'historique des modifications (change_log_row), sans passer par l'historique. Idempotent ; sans effet si aucune
 * clé de chiffrement n'est disponible. Une erreur est seulement journalisée (le démarrage n'est jamais bloqué).
 */
@Component
public class PasswordEncryptionMigration implements ApplicationRunner {

    public record Result(int accounts, int historyRows) {}

    private static final Logger log = LoggerFactory.getLogger(PasswordEncryptionMigration.class);

    private final PasswordCipher cipher;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public PasswordEncryptionMigration(PasswordCipher cipher, JdbcTemplate jdbc, ObjectMapper json) {
        this.cipher = cipher;
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            migrate();
        } catch (RuntimeException e) {
            log.error("Chiffrement des anciens mots de passe « Administratif » impossible : {}", e.getMessage(), e);
        }
    }

    /** Chiffre les valeurs encore en clair ; renvoie le nombre de lignes modifiées (appelé aussi par les tests). */
    public Result migrate() {
        if (!cipher.available()) {
            return new Result(0, 0);
        }
        int accounts = encryptAccounts();
        int history = encryptHistory();
        if (accounts > 0 || history > 0) {
            log.info("Mots de passe « Administratif » chiffrés : {} entrée(s), {} ligne(s) d'historique", accounts, history);
        }
        return new Result(accounts, history);
    }

    /** Table admin_accounts : la condition {@code password = ?} évite d'écraser une modification simultanée. */
    private int encryptAccounts() {
        int accounts = 0;
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, password FROM admin_accounts WHERE password IS NOT NULL AND password NOT LIKE 'enc:v1:%'");
        for (Map<String, Object> row : rows) {
            Object id = value(row, "id");
            String plain = (String) value(row, "password");
            accounts += jdbc.update("UPDATE admin_accounts SET password = ? WHERE id = ? AND password = ?",
                    cipher.encrypt(plain), id, plain);
        }
        return accounts;
    }

    /** Historique des modifications : valeurs avant / après de chaque ligne d'admin_accounts. */
    private int encryptHistory() {
        int history = 0;
        List<Map<String, Object>> changes = jdbc.queryForList(
                "SELECT id, before_json, after_json FROM change_log_row WHERE table_name = 'admin_accounts'");
        for (Map<String, Object> change : changes) {
            String before = (String) value(change, "before_json");
            String after = (String) value(change, "after_json");
            String newBefore = scrub(before);
            String newAfter = scrub(after);
            if (!Objects.equals(before, newBefore) || !Objects.equals(after, newAfter)) {
                history += jdbc.update("UPDATE change_log_row SET before_json = ?, after_json = ? WHERE id = ?",
                        newBefore, newAfter, value(change, "id"));
            }
        }
        return history;
    }

    /** Remplace le mot de passe en clair d'une ligne d'historique (objet JSON colonne → valeur) par sa forme chiffrée. */
    private String scrub(String rowJson) {
        if (rowJson == null || !rowJson.toLowerCase(Locale.ROOT).contains("\"password\"")) {
            return rowJson;
        }
        JsonNode node;
        try {
            node = json.readTree(rowJson);
        } catch (Exception e) {
            return rowJson;
        }
        if (!(node instanceof ObjectNode object)) {
            return rowJson;
        }
        boolean changed = false;
        List<String> fields = new ArrayList<>();
        for (Iterator<String> it = object.fieldNames(); it.hasNext(); ) {
            fields.add(it.next());
        }
        for (String field : fields) {
            JsonNode value = object.get(field);
            if (field.equalsIgnoreCase("password") && value.isTextual() && !PasswordCipher.isEncrypted(value.asText())) {
                object.put(field, cipher.encrypt(value.asText()));
                changed = true;
            }
        }
        if (!changed) {
            return rowJson;
        }
        try {
            return json.writeValueAsString(object);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Colonne quelle que soit la casse du nom renvoyé par la base ; valeur NULL acceptée (ex. historique d'une création). */
    private static Object value(Map<String, Object> row, String column) {
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (e.getKey().equalsIgnoreCase(column)) {
                return e.getValue();
            }
        }
        return null;
    }
}
