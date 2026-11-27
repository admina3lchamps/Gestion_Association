package asso.gestion.config;

import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;

/**
 * Lecture indulgente d'un nœud JSON : fichier de sauvegarde (parfois retouché à la main), réponses de Microsoft Graph,
 * réglages relus en base. Ces méthodes ne lèvent jamais d'exception : une valeur d'un type inattendu donne une valeur
 * par défaut, comme le faisait Jackson 2 ({@code asText}, {@code asLong}, {@code asInt}). Les méthodes équivalentes de
 * Jackson 3 ({@code asString}, {@code asLong}, {@code asInt}) refusent ces valeurs par une exception : ne pas les
 * appeler directement sur une donnée qui vient de l'extérieur.
 */
public final class JsonValues {

    private static final BigDecimal MIN_LONG = BigDecimal.valueOf(Long.MIN_VALUE);
    private static final BigDecimal MAX_LONG = BigDecimal.valueOf(Long.MAX_VALUE);

    private JsonValues() {
    }

    /** Texte du nœud : sa valeur pour un texte, un nombre ou un booléen ; « null » pour null ; vide pour un objet, un tableau ou un nœud absent. */
    public static String text(JsonNode node) {
        if (node.isNull()) {
            return "null";
        }
        return container(node) ? "" : node.asString();
    }

    /** Comme {@link #text(JsonNode)}, avec {@code fallback} pour null ou un nœud absent. */
    public static String text(JsonNode node, String fallback) {
        return container(node) ? "" : node.asString(fallback);
    }

    /** Entier long : nombre (tronqué), texte numérique (« 12 », « 1.5 » → 1), booléen (1 ou 0) ; 0 sinon. */
    public static long asLong(JsonNode node) {
        return asLong(node, 0);
    }

    /** Comme {@link #asLong(JsonNode)}, avec {@code fallback} quand le nœud n'est ni un nombre, ni un texte numérique, ni un booléen. */
    public static long asLong(JsonNode node, long fallback) {
        if (node.isNumber()) {
            return node.numberValue().longValue();
        }
        if (node.isBoolean()) {
            return node.booleanValue() ? 1 : 0;
        }
        if (!node.isString()) {
            return fallback;
        }
        String text = unsigned(node.stringValue());
        if (text.isEmpty()) {
            return fallback;
        }
        try {
            return digits(text) ? Long.parseLong(text) : (long) Double.parseDouble(text);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /** Entier : mêmes règles que {@link #asLong(JsonNode)}. */
    public static int asInt(JsonNode node) {
        if (node.isNumber()) {
            return node.numberValue().intValue();
        }
        if (node.isBoolean()) {
            return node.booleanValue() ? 1 : 0;
        }
        if (!node.isString()) {
            return 0;
        }
        String text = unsigned(node.stringValue());
        if (text.isEmpty()) {
            return 0;
        }
        try {
            return digits(text) ? Integer.parseInt(text) : (int) Double.parseDouble(text);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Vrai pour un nombre qui tient dans un entier long, partie décimale comprise (1.5 est accepté, puis tronqué). */
    public static boolean canConvertToLong(JsonNode node) {
        if (!node.isNumber()) {
            return false;
        }
        if (node.isIntegralNumber()) {
            return node.canConvertToLong();
        }
        if (node.isBigDecimal()) {
            BigDecimal value = node.decimalValue();
            return value.compareTo(MIN_LONG) >= 0 && value.compareTo(MAX_LONG) <= 0;
        }
        double value = node.numberValue().doubleValue();
        return value >= Long.MIN_VALUE && value <= Long.MAX_VALUE;
    }

    private static boolean container(JsonNode node) {
        return node.isObject() || node.isArray();
    }

    /** Texte sans espaces autour ni signe « + » en tête. */
    private static String unsigned(String text) {
        String trimmed = text.trim();
        return trimmed.startsWith("+") ? trimmed.substring(1) : trimmed;
    }

    /** Vrai si le texte n'est fait que de chiffres, après un éventuel signe « - ». */
    private static boolean digits(String text) {
        for (int i = text.startsWith("-") ? 1 : 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }
}
