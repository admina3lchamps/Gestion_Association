package asso.gestion.note;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Assainit le HTML issu de l'éditeur enrichi de l'onglet Notes (police, gras, italique, souligné, barré, couleurs,
 * surlignage, alignements, listes, cases à cocher, titres, liens) tout en bloquant tout vecteur XSS (scripts, styles
 * arbitraires, événements {@code on*}, URL {@code javascript:} / {@code data:}, iframes, SVG, etc.).
 */
public final class NoteHtmlSanitizer {

    private static final Set<String> DROPPED_BLOCKS = Set.of(
            "script", "style", "iframe", "object", "embed", "applet", "svg", "math", "template", "head", "noscript", "form"
    );

    private static final Set<String> VOID_TAGS = Set.of("br", "hr", "img");

    private static final Set<String> ALLOWED_TAGS = Set.of(
            "p", "div", "br", "hr", "span", "b", "strong", "i", "em", "u", "s", "strike", "del", "mark",
            "sub", "sup", "h1", "h2", "h3", "h4", "blockquote", "pre", "code", "ul", "ol", "li", "a", "font", "img"
    );

    private static final Set<String> ALLOWED_STYLE_PROPS = Set.of(
            "color", "background-color", "font-family", "font-size", "font-weight", "font-style",
            "text-decoration", "text-decoration-line", "text-align", "margin-left", "padding-left"
    );

    private static final Pattern SAFE_STYLE_VALUE = Pattern.compile("^[#a-zA-Z0-9 ,.'\"()%-]{1,120}$");
    private static final Pattern SAFE_COLOR_ATTR = Pattern.compile(
            "^(#[0-9a-fA-F]{3,8}|[a-zA-Z]{2,25}|rgb\\(\\s*\\d{1,3}\\s*,\\s*\\d{1,3}\\s*,\\s*\\d{1,3}\\s*\\))$");
    private static final Pattern SAFE_FACE_ATTR = Pattern.compile("^[a-zA-Z0-9 ,'\"-]{1,80}$");
    private static final Pattern SAFE_SIZE_ATTR = Pattern.compile("^[1-7]$");
    private static final Pattern ATTR_PATTERN = Pattern.compile(
            "([a-zA-Z_:][-a-zA-Z0-9_:.]*)\\s*(?:=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'=<>`]+)))?");
    /**
     * Tout ce qu'un navigateur pourrait lire comme une balise : « &lt; » suivi d'une lettre, de « / », « ! » ou « ? »
     * (y compris les formes sans espace comme {@code <a/href=…>} ou {@code <svg/onload=…>}).
     */
    private static final Pattern TAG_DETECTOR = Pattern.compile("<[a-zA-Z/!?]");

    /** Photo d'une page : uniquement une image incluse (jamais d'adresse externe, qui pisterait le lecteur). */
    private static final Pattern SAFE_IMAGE_SRC = Pattern.compile("^data:image/(jpeg|png|webp|gif);base64,[A-Za-z0-9+/]+={0,2}$");

    private NoteHtmlSanitizer() {}

    public static String sanitize(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        String normalized = input.replace("\r\n", "\n").replace("\r", "\n");
        // Texte brut historique (aucune balise HTML) : conservé tel quel pour compatibilité
        if (!TAG_DETECTOR.matcher(normalized).find()) {
            return normalized;
        }

        StringBuilder out = new StringBuilder(normalized.length());
        Deque<String> openTags = new ArrayDeque<>();
        int len = normalized.length();
        int i = 0;

        while (i < len) {
            int lt = normalized.indexOf('<', i);
            if (lt < 0) {
                appendEscapedText(out, normalized.substring(i));
                break;
            }
            if (lt > i) {
                appendEscapedText(out, normalized.substring(i, lt));
            }
            // Commentaire HTML <!-- ... --> : ignoré
            if (normalized.startsWith("<!--", lt)) {
                int endComment = normalized.indexOf("-->", lt + 4);
                i = endComment < 0 ? len : endComment + 3;
                continue;
            }
            int gt = normalized.indexOf('>', lt + 1);
            if (gt < 0) {
                appendEscapedText(out, normalized.substring(lt));
                break;
            }

            String rawTag = normalized.substring(lt + 1, gt).strip();
            i = gt + 1;
            if (rawTag.isEmpty()) {
                continue;
            }

            boolean closing = rawTag.startsWith("/");
            if (closing) {
                rawTag = rawTag.substring(1).strip();
            }
            boolean selfClosing = rawTag.endsWith("/");
            if (selfClosing) {
                rawTag = rawTag.substring(0, rawTag.length() - 1).strip();
            }

            int spaceIdx = indexOfWhitespace(rawTag);
            String tagName = (spaceIdx < 0 ? rawTag : rawTag.substring(0, spaceIdx)).toLowerCase(Locale.ROOT);
            String attrSource = spaceIdx < 0 ? "" : rawTag.substring(spaceIdx).strip();

            if (DROPPED_BLOCKS.contains(tagName)) {
                if (!closing && !selfClosing) {
                    int closeIdx = findClosingTag(normalized, i, tagName);
                    i = closeIdx < 0 ? len : closeIdx;
                }
                continue;
            }

            if (!ALLOWED_TAGS.contains(tagName)) {
                continue;
            }

            if (closing) {
                if (!VOID_TAGS.contains(tagName) && openTags.contains(tagName)) {
                    while (!openTags.isEmpty()) {
                        String top = openTags.pop();
                        out.append("</").append(top).append('>');
                        if (top.equals(tagName)) {
                            break;
                        }
                    }
                }
                continue;
            }

            if ("img".equals(tagName)) {
                appendImage(out, attrSource);
                continue;
            }
            out.append('<').append(tagName);
            appendSafeAttributes(out, tagName, attrSource);
            out.append('>');
            if (!VOID_TAGS.contains(tagName) && !selfClosing) {
                openTags.push(tagName);
            }
        }

        while (!openTags.isEmpty()) {
            out.append("</").append(openTags.pop()).append('>');
        }
        return out.toString();
    }

    private static int findClosingTag(String s, int from, String tagName) {
        Pattern closePattern = Pattern.compile("</\\s*" + Pattern.quote(tagName) + "\\b[^>]*>", Pattern.CASE_INSENSITIVE);
        Matcher m = closePattern.matcher(s);
        return m.find(from) ? m.end() : -1;
    }

    private static int indexOfWhitespace(String s) {
        for (int idx = 0; idx < s.length(); idx++) {
            if (Character.isWhitespace(s.charAt(idx))) {
                return idx;
            }
        }
        return -1;
    }

    /** Image : conservée seulement si sa source est une image incluse valide ; seuls « src » et « alt » sont gardés. */
    private static void appendImage(StringBuilder out, String attrSource) {
        String src = null;
        String alt = "";
        Matcher m = ATTR_PATTERN.matcher(attrSource);
        while (m.find()) {
            String name = m.group(1).toLowerCase(Locale.ROOT);
            String val = m.group(2) != null ? m.group(2) : m.group(3) != null ? m.group(3) : m.group(4);
            if (val == null) {
                continue;
            }
            if ("src".equals(name) && SAFE_IMAGE_SRC.matcher(val.strip()).matches()) {
                src = val.strip();
            } else if ("alt".equals(name)) {
                String text = decodeBasicEntities(val).strip();
                alt = text.length() > 200 ? text.substring(0, 200) : text;
            }
        }
        if (src != null) {
            out.append("<img src=\"").append(src).append("\" alt=\"").append(escapeAttr(alt)).append("\">");
        }
    }

    private static void appendSafeAttributes(StringBuilder out, String tagName, String attrSource) {
        if (attrSource.isEmpty()) {
            return;
        }
        Matcher m = ATTR_PATTERN.matcher(attrSource);
        boolean hasSafeHref = false;
        while (m.find()) {
            String name = m.group(1).toLowerCase(Locale.ROOT);
            if (name.startsWith("on")) {
                continue;
            }
            String val = m.group(2) != null ? m.group(2) : m.group(3) != null ? m.group(3) : m.group(4);
            if (val == null) {
                continue;
            }
            String decoded = decodeBasicEntities(val).strip();
            switch (name) {
                case "style" -> {
                    String safeStyle = sanitizeStyle(decoded);
                    if (!safeStyle.isEmpty()) {
                        out.append(" style=\"").append(escapeAttr(safeStyle)).append('"');
                    }
                }
                case "href" -> {
                    if ("a".equals(tagName) && isSafeHref(decoded)) {
                        out.append(" href=\"").append(escapeAttr(decoded)).append('"');
                        hasSafeHref = true;
                    }
                }
                case "color" -> {
                    if ("font".equals(tagName) && SAFE_COLOR_ATTR.matcher(decoded).matches()) {
                        out.append(" color=\"").append(escapeAttr(decoded)).append('"');
                    }
                }
                case "face" -> {
                    if ("font".equals(tagName) && SAFE_FACE_ATTR.matcher(decoded).matches()) {
                        out.append(" face=\"").append(escapeAttr(decoded)).append('"');
                    }
                }
                case "size" -> {
                    if ("font".equals(tagName) && SAFE_SIZE_ATTR.matcher(decoded).matches()) {
                        out.append(" size=\"").append(escapeAttr(decoded)).append('"');
                    }
                }
                case "class" -> {
                    List<String> allowedClasses = new ArrayList<>();
                    for (String cls : decoded.split("\\s+")) {
                        if ("note-check-item".equals(cls) || "note-checked".equals(cls)) {
                            allowedClasses.add(cls);
                        }
                    }
                    if (!allowedClasses.isEmpty()) {
                        out.append(" class=\"").append(String.join(" ", allowedClasses)).append('"');
                    }
                }
                case "data-checked" -> {
                    if ("true".equals(decoded) || "false".equals(decoded)) {
                        out.append(" data-checked=\"").append(decoded).append('"');
                    }
                }
                default -> {
                    // Tout autre attribut est ignoré
                }
            }
        }
        if ("a".equals(tagName) && hasSafeHref) {
            out.append(" target=\"_blank\" rel=\"noopener noreferrer\"");
        }
    }

    private static String sanitizeStyle(String style) {
        List<String> safe = new ArrayList<>();
        for (String decl : style.split(";")) {
            int colon = decl.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String prop = decl.substring(0, colon).strip().toLowerCase(Locale.ROOT);
            String val = decl.substring(colon + 1).strip();
            String lowerVal = val.toLowerCase(Locale.ROOT);
            if (!ALLOWED_STYLE_PROPS.contains(prop)) {
                continue;
            }
            if (!SAFE_STYLE_VALUE.matcher(val).matches()
                    || lowerVal.contains("url")
                    || lowerVal.contains("expression")
                    || lowerVal.contains("javascript")
                    || lowerVal.contains("import")) {
                continue;
            }
            safe.add(prop + ": " + val.replace('"', '\''));
        }
        return String.join("; ", safe);
    }

    private static boolean isSafeHref(String href) {
        String lower = href.replaceAll("[\\s\\u0000-\\u001F]+", "").toLowerCase(Locale.ROOT);
        return lower.startsWith("https://") || lower.startsWith("http://") || lower.startsWith("mailto:");
    }

    private static String decodeBasicEntities(String s) {
        return s.replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&apos;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&amp;", "&");
    }

    /** Entité HTML valide (« &amp;amp; », « &amp;nbsp; », « &amp;#233; », « &amp;#xE9; ») : inoffensive dans du texte. */
    private static final java.util.regex.Pattern ENTITY =
            java.util.regex.Pattern.compile("&(?:[a-zA-Z][a-zA-Z0-9]{1,31}|#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6});");

    /**
     * Texte entre deux balises. L'interface envoie du HTML déjà échappé (innerHTML) : ses entités sont conservées telles
     * quelles — les échapper de nouveau afficherait « &amp;amp; » à la place de « &amp; », un niveau de plus à chaque
     * enregistrement. Tout autre « &amp; », « &lt; » ou « &gt; » est échappé.
     */
    private static void appendEscapedText(StringBuilder out, String text) {
        java.util.regex.Matcher entity = ENTITY.matcher(text);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '&' -> {
                    if (entity.region(i, text.length()).lookingAt()) {
                        out.append(entity.group());
                        i = entity.end() - 1;
                    } else {
                        out.append("&amp;");
                    }
                }
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                default -> out.append(c);
            }
        }
    }

    private static String escapeAttr(String s) {
        return s.replace("&", "&amp;")
                .replace("\"", "&quot;")
                .replace("<", "&lt;")
                .replace(">", "&gt;");
    }
}
