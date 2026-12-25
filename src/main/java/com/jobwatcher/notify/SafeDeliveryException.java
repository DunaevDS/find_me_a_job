package com.jobwatcher.notify;

import java.io.IOException;

/** Сообщение формируется каналом и не содержит данных запроса, ответа или исходного исключения. */
final class SafeDeliveryException extends IOException {
    SafeDeliveryException(String message) {
        super(message);
    }
}
