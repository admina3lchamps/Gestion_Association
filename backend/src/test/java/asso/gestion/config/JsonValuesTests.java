package asso.gestion.config;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Lecture indulgente d'un nœud JSON ({@link JsonValues}) : mêmes valeurs que Jackson 2, là où Jackson 3 lève une
 * exception ou rend autre chose (fichier de sauvegarde retouché à la main, réponses de Microsoft Graph et de Firebase).
 */
class JsonValuesTests {

    /**
     * Valeurs relevées avec Jackson 2.21 : JSON de la valeur (null = champ absent), puis asText(), asText("DEF"),
     * asText(null), asLong(), asLong(-7), asInt(), canConvertToLong().
     */
    private static final String[][] JACKSON_2 = {
                {"\"abc\"", "abc", "abc", "abc", "0", "-7", "0", "false"},
                {"\"12\"", "12", "12", "12", "12", "12", "12", "false"},
                {"\" 12 \"", " 12 ", " 12 ", " 12 ", "12", "12", "12", "false"},
                {"\"+5\"", "+5", "+5", "+5", "5", "5", "5", "false"},
                {"\"-3\"", "-3", "-3", "-3", "-3", "-3", "-3", "false"},
                {"\"\"", "", "", "", "0", "-7", "0", "false"},
                {"\" \"", " ", " ", " ", "0", "-7", "0", "false"},
                {"\"1.5\"", "1.5", "1.5", "1.5", "1", "1", "1", "false"},
                {"\"-1.9\"", "-1.9", "-1.9", "-1.9", "-1", "-1", "-1", "false"},
                {"\"1e3\"", "1e3", "1e3", "1e3", "1000", "1000", "1000", "false"},
                {"\"true\"", "true", "true", "true", "0", "-7", "0", "false"},
                {"\"x1\"", "x1", "x1", "x1", "0", "-7", "0", "false"},
                {"\"-\"", "-", "-", "-", "0", "-7", "0", "false"},
                {"\"+\"", "+", "+", "+", "0", "-7", "0", "false"},
                {"\"99999999999999999999\"", "99999999999999999999", "99999999999999999999", "99999999999999999999", "0", "-7", "0", "false"},
                {"\"3000000000\"", "3000000000", "3000000000", "3000000000", "3000000000", "3000000000", "0", "false"},
                {"\"null\"", "null", "null", "null", "0", "-7", "0", "false"},
                {"5", "5", "5", "5", "5", "5", "5", "true"},
                {"-7", "-7", "-7", "-7", "-7", "-7", "-7", "true"},
                {"12345678901234", "12345678901234", "12345678901234", "12345678901234", "12345678901234", "12345678901234", "1942892530", "true"},
                {"1.5", "1.5", "1.5", "1.5", "1", "1", "1", "true"},
                {"-1.9", "-1.9", "-1.9", "-1.9", "-1", "-1", "-1", "true"},
                {"2.0", "2.0", "2.0", "2.0", "2", "2", "2", "true"},
                {"1e3", "1000.0", "1000.0", "1000.0", "1000", "1000", "1000", "true"},
                {"123456789012345678901234567890", "123456789012345678901234567890", "123456789012345678901234567890", "123456789012345678901234567890", "-4362896299872285998", "-4362896299872285998", "1312754386", "false"},
                {"1e30", "1.0E30", "1.0E30", "1.0E30", "9223372036854775807", "9223372036854775807", "2147483647", "false"},
                {"9223372036854775807", "9223372036854775807", "9223372036854775807", "9223372036854775807", "9223372036854775807", "9223372036854775807", "-1", "true"},
                {"9223372036854775808", "9223372036854775808", "9223372036854775808", "9223372036854775808", "-9223372036854775808", "-9223372036854775808", "0", "false"},
                {"true", "true", "true", "true", "1", "1", "1", "false"},
                {"false", "false", "false", "false", "0", "0", "0", "false"},
                {"null", "null", "DEF", null, "0", "-7", "0", "false"},
                {"{}", "", "", "", "0", "-7", "0", "false"},
                {"{\"x\":1}", "", "", "", "0", "-7", "0", "false"},
                {"[]", "", "", "", "0", "-7", "0", "false"},
                {"[1,2]", "", "", "", "0", "-7", "0", "false"},
                {null, "", "DEF", null, "0", "-7", "0", "false"},
    };

    @Test
    void chaqueValeurEstLueCommeAvecJackson2() {
        ObjectMapper json = new ObjectMapper();
        for (String[] row : JACKSON_2) {
            JsonNode node = json.readTree(row[0] == null ? "{}" : "{\"v\":" + row[0] + "}").path("v");
            String value = "valeur " + row[0];
            assertEquals(row[1], JsonValues.text(node), value + " : text");
            assertEquals(row[2], JsonValues.text(node, "DEF"), value + " : text avec valeur par défaut");
            assertEquals(row[3], JsonValues.text(node, null), value + " : text sans valeur par défaut");
            assertEquals(row[4], Long.toString(JsonValues.asLong(node)), value + " : asLong");
            assertEquals(row[5], Long.toString(JsonValues.asLong(node, -7)), value + " : asLong avec valeur par défaut");
            assertEquals(row[6], Integer.toString(JsonValues.asInt(node)), value + " : asInt");
            assertEquals(row[7], Boolean.toString(JsonValues.canConvertToLong(node)), value + " : canConvertToLong");
        }
    }
}
