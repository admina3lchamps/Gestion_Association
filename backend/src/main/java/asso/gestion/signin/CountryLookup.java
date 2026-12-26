package asso.gestion.signin;

import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;

import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPInputStream;

/** Plages IPv4 et IPv6 de user-country (voir scripts/dev/pays-ip.mjs). Chargées au premier besoin seulement. */
final class CountryLookup {

    private CountryLookup() {}

    static String countryOf(String ip) {
        InetAddress address = ClientAddress.literal(ip);
        if (address == null || ClientAddress.internal(address)) return "";
        byte[] bytes = address.getAddress();
        return (bytes.length == 4 ? Tables.IPV4 : Tables.IPV6).country(bytes);
    }

    private static final class Tables {
        static final Ranges IPV4;
        static final Ranges IPV6;
        static {
            Ranges v4 = new Ranges(new byte[0][], new byte[0]);
            Ranges v6 = v4;
            var resource = new ClassPathResource("geo/pays-ip.gz");
            try (var input = new DataInputStream(new GZIPInputStream(resource.getInputStream()))) {
                v4 = Ranges.read(input, 4);
                v6 = Ranges.read(input, 16);
            } catch (IOException e) {
                LoggerFactory.getLogger(CountryLookup.class).warn("Liste des pays indisponible", e);
            }
            IPV4 = v4;
            IPV6 = v6;
        }
    }

    private record Ranges(byte[][] starts, byte[] codes) {
        static Ranges read(DataInputStream input, int width) throws IOException {
            int count = input.readInt();
            if (count < 1 || count > 1_000_000) throw new IOException("Nombre de plages invalide");
            byte[][] starts = new byte[width][count];
            for (byte[] column : starts) input.readFully(column);
            byte[] codes = new byte[2 * count];
            input.readFully(codes);
            return new Ranges(starts, codes);
        }

        String country(byte[] address) {
            // Dernier début de plage inférieur ou égal à l'adresse ; les trous ont leur propre plage sans pays.
            int low = 0, high = codes.length / 2;
            while (low < high) {
                int mid = (low + high) >>> 1;
                if (startsAfter(mid, address)) high = mid;
                else low = mid + 1;
            }
            return low == 0 ? "" : new String(codes, (low - 1) * 2, 2, StandardCharsets.US_ASCII).strip();
        }

        private boolean startsAfter(int index, byte[] address) {
            for (int i = 0; i < address.length; i++) {
                int result = Byte.compareUnsigned(starts[i][index], address[i]);
                if (result != 0) return result > 0;
            }
            return false;
        }
    }
}
