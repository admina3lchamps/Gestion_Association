package asso.gestion.signin;

import jakarta.annotation.PreDestroy;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** Un seul résolveur, sans transaction ouverte pendant la recherche. La liste d'attente est le journal lui-même. */
@Component
final class HostNames {

    interface Resolver {
        String lookup(InetAddress address);
    }

    private static final Pattern LABEL = Pattern.compile("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?");
    private final JdbcTemplate jdbc;
    private final Resolver resolver;
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1), Thread.ofPlatform().daemon().name("org-dns").factory(),
            new ThreadPoolExecutor.DiscardPolicy());

    HostNames(JdbcTemplate jdbc, ObjectProvider<Resolver> resolver) {
        this.jdbc = jdbc;
        this.resolver = resolver.getIfAvailable(() -> InetAddress::getCanonicalHostName);
    }

    @EventListener(ApplicationReadyEvent.class)
    void wake() {
        worker.execute(this::drain);
    }

    private void drain() {
        try {
            while (!worker.isShutdown()) {
                var pending = jdbc.queryForList(
                        "SELECT ip FROM sign_in_failure WHERE NOT host_checked ORDER BY id LIMIT 1", String.class);
                if (pending.isEmpty()) return;
                String ip = pending.getFirst();
                jdbc.update("UPDATE sign_in_failure SET host = ?, host_checked = TRUE WHERE ip = ? AND NOT host_checked",
                        resolve(ip), ip);
            }
        } catch (RuntimeException e) {
            LoggerFactory.getLogger(HostNames.class).warn("Lecture DNS interrompue : {}", e.getClass().getSimpleName());
        }
    }

    private String resolve(String ip) {
        InetAddress address = ClientAddress.literal(ip);
        if (address == null || ClientAddress.internal(address)) return "";
        try {
            String host = resolver.lookup(address);
            if (host == null || host.length() > 254) return "";
            if (host.endsWith(".")) host = host.substring(0, host.length() - 1);
            if (host.length() > 253 || ClientAddress.literal(host) != null) return "";
            for (String label : host.split("\\.", -1)) {
                if (!LABEL.matcher(label).matches()) return "";
            }
            return host;
        } catch (RuntimeException e) {
            return "";
        }
    }

    @PreDestroy
    void stop() {
        worker.shutdownNow();
    }
}
