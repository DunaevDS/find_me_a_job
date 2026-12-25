package com.jobwatcher.notify;

import com.jobwatcher.config.AppConfig.EmailSettings;
import jakarta.mail.Address;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.jobwatcher.notify.NotificationFormatterTest.item;
import static org.junit.jupiter.api.Assertions.*;

class EmailChannelTest {
    private static final String USER = "fake-smtp-user";
    private static final String PASSWORD = "fake-smtp-password";
    private static final String SENDER = "sender@example.test";
    private static final List<String> RECIPIENTS = List.of("a@example.test", "b@example.test");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-29T04:05:06Z"), ZoneOffset.ofHours(3));

    @Test
    void buildsUtf8MessagesWithDatedSubjectsAndSendsEveryBatch() throws Exception {
        List<Message> sent = new ArrayList<>();
        List<String> log = new ArrayList<>();
        var channel = new EmailChannel(settings("StartTls"), session -> new FakeTransport(session) {
            @Override
            protected boolean protocolConnect(String host, int port, String user, String password) {
                assertEquals("smtp.example.test", host);
                assertEquals(587, port);
                assertEquals(USER, user);
                assertEquals(PASSWORD, password);
                assertFalse(session.getDebug());
                return true;
            }

            @Override
            public void sendMessage(Message message, Address[] addresses) {
                assertEquals(RECIPIENTS, List.of(addresses).stream().map(Address::toString).toList());
                assertTrue(log.isEmpty());
                sent.add(message);
            }
        }, CLOCK);

        channel.send(List.of(item("Первый"), item("Второй"), item("Последний")), 2, Map.of(), log::add);
        assertEquals(2, sent.size());
        assertEquals("Вакансии: 2 новых вакансий (29.12.2026 07:05)", sent.getFirst().getSubject());
        assertEquals("Вакансии: 1 новых вакансий (29.12.2026 07:05)", sent.getLast().getSubject());
        assertEquals(SENDER, sent.getFirst().getFrom()[0].toString());
        assertTrue(sent.getFirst().getContentType().contains("charset=UTF-8"));
        assertTrue(sent.getLast().getContent().toString().contains("Последний"));
        assertEquals(1, log.size());
        for (String secret : List.of(USER, PASSWORD, SENDER, RECIPIENTS.getFirst(), "Последний")) {
            assertFalse(log.getFirst().contains(secret));
        }
    }

    @Test
    void usesRequiredTlsAndHostnameVerificationWhenConfigured() {
        var startTls = EmailChannel.smtpProperties(settings("StartTls"));
        assertEquals("true", startTls.getProperty("mail.smtp.auth"));
        assertEquals("true", startTls.getProperty("mail.smtp.starttls.enable"));
        assertEquals("true", startTls.getProperty("mail.smtp.starttls.required"));
        assertEquals("false", startTls.getProperty("mail.smtp.ssl.enable"));
        assertEquals("true", startTls.getProperty("mail.smtp.ssl.checkserveridentity"));
        assertEquals("false", startTls.getProperty("mail.debug"));
        for (String timeout : List.of("connectiontimeout", "timeout", "writetimeout")) {
            assertEquals("2000", startTls.getProperty("mail.smtp." + timeout));
        }

        var ssl = EmailChannel.smtpProperties(settings("ssl"));
        assertEquals("false", ssl.getProperty("mail.smtp.starttls.enable"));
        assertEquals("true", ssl.getProperty("mail.smtp.ssl.enable"));
        assertEquals("true", ssl.getProperty("mail.smtp.ssl.checkserveridentity"));

        var none = EmailChannel.smtpProperties(settings("NONE"));
        assertEquals("false", none.getProperty("mail.smtp.starttls.enable"));
        assertEquals("false", none.getProperty("mail.smtp.ssl.enable"));
        assertEquals("false", none.getProperty("mail.smtp.ssl.checkserveridentity"));
    }

    @Test
    void stripsSensitiveSmtpException() {
        var channel = new EmailChannel(settings("SSL"), session -> new FakeTransport(session) {
            @Override
            protected boolean protocolConnect(String host, int port, String user, String password)
                    throws MessagingException {
                throw new AuthenticationFailedException(user + ":" + password);
            }
        }, CLOCK);
        var error = assertThrows(SafeDeliveryException.class, () -> channel.send(List.of(item("Работа")),
                1, Map.of(), line -> fail("Не должно быть журнала успешной отправки")));
        assertNull(error.getCause());
        assertFalse(error.getMessage().contains(USER));
        assertFalse(error.getMessage().contains(PASSWORD));
    }

    private static EmailSettings settings(String security) {
        return new EmailSettings(true, "smtp.example.test", 587, security, USER, PASSWORD, SENDER, RECIPIENTS,
                "Вакансии", 2);
    }

    private static class FakeTransport extends Transport {
        FakeTransport(Session session) { super(session, null); }

        @Override
        public void sendMessage(Message message, Address[] addresses) { fail("Неожиданная отправка"); }
    }
}
