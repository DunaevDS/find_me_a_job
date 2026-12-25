package com.jobwatcher.notify;

import com.jobwatcher.config.AppConfig.EmailSettings;
import com.jobwatcher.model.StoredVacancy;
import jakarta.mail.Address;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.function.Consumer;

public final class EmailChannel implements NotificationChannel {
    private static final DateTimeFormatter SUBJECT_DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm", Locale.ROOT);
    private final EmailSettings settings;
    private final TransportFactory transportFactory;
    private final Clock clock;

    public EmailChannel(EmailSettings settings) {
        this(settings, session -> session.getTransport("smtp"), Clock.systemDefaultZone());
    }

    EmailChannel(EmailSettings settings, TransportFactory transportFactory, Clock clock) {
        this.settings = settings;
        this.transportFactory = transportFactory;
        this.clock = clock;
    }

    @Override
    public String id() {
        return "email";
    }

    @Override
    public void send(List<StoredVacancy> items, int batchSize, Map<String, String> labels, Consumer<String> log)
            throws IOException, InterruptedException {
        if (!settings.enabled() || items.isEmpty()) {
            return;
        }
        if (!settings.available()) {
            throw new SafeDeliveryException("Некорректные настройки Email");
        }
        var batches = NotificationFormatter.batches(items, batchSize, labels, Integer.MAX_VALUE);
        checkInterrupted();
        try {
            Session session = Session.getInstance(smtpProperties(settings));
            InternetAddress sender = address(settings.from());
            Address[] recipients = new Address[settings.to().size()];
            for (int i = 0; i < recipients.length; i++) {
                recipients[i] = address(settings.to().get(i));
            }
            try (Transport transport = transportFactory.open(session)) {
                transport.connect(settings.smtpHost(), settings.smtpPort(), settings.username(), settings.password());
                for (var batch : batches) {
                    checkInterrupted();
                    MimeMessage message = message(session, sender, recipients, settings.subjectPrefix(), batch,
                            LocalDateTime.now(clock));
                    message.saveChanges();
                    transport.sendMessage(message, recipients);
                }
            }
        } catch (AuthenticationFailedException ex) {
            checkInterrupted();
            throw new SafeDeliveryException("Ошибка аутентификации SMTP");
        } catch (MessagingException | RuntimeException ex) {
            checkInterrupted();
            throw new SafeDeliveryException("Не удалось отправить уведомление через SMTP");
        }
        log.accept("Email: отправлено вакансий — %d, пакетов — %d, получателей — %d"
                .formatted(items.size(), batches.size(), settings.to().size()));
    }

    static Properties smtpProperties(EmailSettings settings) {
        boolean startTls = "STARTTLS".equalsIgnoreCase(settings.security());
        boolean ssl = "SSL".equalsIgnoreCase(settings.security());
        String timeout = Long.toString(settings.timeoutSeconds() * 1000L);
        var properties = new Properties();
        properties.setProperty("mail.smtp.auth", "true");
        properties.setProperty("mail.smtp.starttls.enable", Boolean.toString(startTls));
        properties.setProperty("mail.smtp.starttls.required", Boolean.toString(startTls));
        properties.setProperty("mail.smtp.ssl.enable", Boolean.toString(ssl));
        properties.setProperty("mail.smtp.ssl.checkserveridentity", Boolean.toString(startTls || ssl));
        properties.setProperty("mail.smtp.connectiontimeout", timeout);
        properties.setProperty("mail.smtp.timeout", timeout);
        properties.setProperty("mail.smtp.writetimeout", timeout);
        properties.setProperty("mail.debug", "false");
        properties.setProperty("mail.debug.auth", "false");
        return properties;
    }

    private static MimeMessage message(Session session, Address sender, Address[] recipients, String subjectPrefix,
                                       NotificationFormatter.Batch batch, LocalDateTime timestamp) throws MessagingException {
        MimeMessage message = new MimeMessage(session);
        message.setFrom(sender);
        message.setRecipients(Message.RecipientType.TO, recipients);
        String subject = "%s: %d новых вакансий (%s)".formatted(subjectPrefix, batch.count(), SUBJECT_DATE.format(timestamp));
        message.setSubject(subject, StandardCharsets.UTF_8.name());
        message.setText(batch.text(), StandardCharsets.UTF_8.name());
        return message;
    }

    private static InternetAddress address(String value) throws MessagingException {
        InternetAddress address = new InternetAddress(value, true);
        address.validate();
        return address;
    }

    private static void checkInterrupted() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("Отправка Email прервана");
        }
    }

    @FunctionalInterface
    interface TransportFactory {
        Transport open(Session session) throws MessagingException;
    }
}
