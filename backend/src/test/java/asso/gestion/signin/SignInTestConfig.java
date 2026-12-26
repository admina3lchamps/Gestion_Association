package asso.gestion.signin;

import asso.gestion.mail.MailSender;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

@TestConfiguration
class SignInTestConfig {

    static class TestClock extends Clock {
        private Instant now = Instant.parse("2026-03-01T23:30:00Z");
        @Override public ZoneId getZone() { return ZoneId.of("Europe/Paris"); }
        @Override public Clock withZone(ZoneId zone) { return getZone().equals(zone) ? this : Clock.fixed(now, zone); }
        @Override public Instant instant() { return now; }
        void advance(Duration duration) { now = now.plus(duration); }
    }

    /** Attend que le fil d'écriture ait traité tout ce qu'il a reçu. */
    static void settled(SignInFailureLog log) {
        try {
            for (int i = 0; i < 1000 && !log.writer.getQueue().isEmpty(); i++) Thread.sleep(5);
            log.writer.submit(() -> { }).get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new AssertionError("Journal des connexions bloqué", e);
        }
    }

    record Mail(String to, String subject, String html, Thread thread) {}

    static class Mails implements MailSender {
        final BlockingQueue<Mail> sent = new LinkedBlockingQueue<>();

        @Override
        public void send(String to, String subject, String html) {
            sent.add(new Mail(to, subject, html, Thread.currentThread()));
        }

        @Override
        public void sendToMany(List<String> bcc, String subject, String html, String replyTo, List<Attachment> attachments) {
            throw new AssertionError("Une alerte s'envoie à chaque administrateur séparément");
        }
    }

    @Bean TestClock clock() { return new TestClock(); }
    @Bean @Primary Mails mails() { return new Mails(); }
}
