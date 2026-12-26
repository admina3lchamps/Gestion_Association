package asso.gestion.signin;

import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletRequestWrapper;
import jakarta.servlet.http.HttpServletRequest;

import java.net.InetAddress;
import java.util.regex.Pattern;

/** Adresse vue par le serveur, avant que ForwardedHeaderFilter n'interprète les en-têtes du navigateur. */
final class ClientAddress {

    private static final Pattern IPV4 = Pattern.compile("[0-9]{1,3}(?:\\.[0-9]{1,3}){3}");
    private static final Pattern ZEROS = Pattern.compile("(?::0){2,}(?![0-9a-f])");
    private static final Pattern WITH_PORT = Pattern.compile("(?:\\[([0-9A-Fa-f:.]+)]|([0-9.]+)):[0-9]{1,5}");

    private ClientAddress() {}

    static String of(HttpServletRequest request) {
        ServletRequest original = request;
        while (original instanceof ServletRequestWrapper wrapper) original = wrapper.getRequest();
        InetAddress peer = literal(original.getRemoteAddr());
        if (peer == null) return "";
        if (internal(peer) && original instanceof HttpServletRequest http) {
            // L'entrée d'Azure Container Apps ajoute l'adresse à droite. Tout ce qui précède peut venir du visiteur.
            var headers = http.getHeaders("X-Forwarded-For");
            String last = "";
            while (headers != null && headers.hasMoreElements()) last = headers.nextElement();
            String address = last.substring(last.lastIndexOf(',') + 1).strip();
            var port = WITH_PORT.matcher(address);
            if (port.matches()) address = port.group(1) != null ? port.group(1) : port.group(2);
            InetAddress client = literal(address);
            if (client != null) return text(client);
        }
        return text(peer);
    }

    /** Écriture usuelle d'une IPv6 (RFC 5952), celle des autres outils : sa plus longue suite de zéros devient « :: ». */
    private static String text(InetAddress address) {
        String full = ":" + address.getHostAddress(), zeros = "";
        for (var run : ZEROS.matcher(full).results().toList()) {
            if (run.group().length() > zeros.length()) zeros = run.group();
        }
        String shorter = zeros.isEmpty() ? full : full.replaceFirst(zeros + ":?", "::");
        return shorter.startsWith("::") ? shorter : shorter.substring(1);
    }

    /** Seulement une adresse numérique : pas de résolution de nom, de zone IPv6 ni d'IPv4 abrégée. */
    static InetAddress literal(String value) {
        if (value == null || value.isEmpty() || value.length() > 47 || value.contains("%")
                || (!value.contains(":") && !IPV4.matcher(value).matches())) return null;
        try {
            InetAddress address = InetAddress.ofLiteral(value);
            return address.isAnyLocalAddress() || address.isMulticastAddress() ? null : address;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    static boolean internal(InetAddress address) {
        if (address.isLoopbackAddress() || address.isSiteLocalAddress() || address.isLinkLocalAddress()) return true;
        byte[] bytes = address.getAddress();
        return bytes.length == 4 ? bytes[0] == 100 && (bytes[1] & 0xc0) == 0x40   // 100.64.0.0/10
                : (bytes[0] & 0xfe) == 0xfc;                                     // fc00::/7
    }
}
