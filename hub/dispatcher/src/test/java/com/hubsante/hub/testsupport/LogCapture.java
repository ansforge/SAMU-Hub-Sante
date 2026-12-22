/**
 * Copyright © 2023-2026 Agence du Numerique en Sante (ANS)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.hubsante.hub.testsupport;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import org.slf4j.LoggerFactory;
import org.slf4j.event.KeyValuePair;

/**
 * Captures the log events of a class. Each event is frozen when logged, so that its MDC is the one
 * of the log call and not the (restored, often empty) one of the assertion.
 */
public final class LogCapture implements AutoCloseable {

    private final Logger logger;
    private final AppenderBase<ILoggingEvent> appender;
    private final List<ILoggingEvent> events = new CopyOnWriteArrayList<>();
    private final Level previousLevel;

    private LogCapture(Class<?> loggedClass) {
        this.logger = (Logger) LoggerFactory.getLogger(loggedClass);
        this.previousLevel = logger.getLevel();
        this.appender =
                new AppenderBase<>() {
                    @Override
                    protected void append(ILoggingEvent event) {
                        event.prepareForDeferredProcessing();
                        events.add(event);
                    }
                };
        appender.start();
        logger.addAppender(appender);
    }

    public static LogCapture of(Class<?> loggedClass) {
        return new LogCapture(loggedClass);
    }

    /** Also captures DEBUG events, until closed. */
    public LogCapture atDebug() {
        logger.setLevel(Level.DEBUG);
        return this;
    }

    public List<ILoggingEvent> events() {
        return List.copyOf(events);
    }

    /** The events whose formatted message starts with {@code prefix}. */
    public List<ILoggingEvent> startingWith(String prefix) {
        return events.stream().filter(e -> e.getFormattedMessage().startsWith(prefix)).toList();
    }

    public static Map<String, String> mdc(ILoggingEvent event) {
        return event.getMDCPropertyMap();
    }

    /** The structured key-value attached to the event, if any. */
    public static Optional<Object> keyValue(ILoggingEvent event, String key) {
        List<KeyValuePair> pairs = event.getKeyValuePairs();
        if (pairs == null) {
            return Optional.empty();
        }
        return pairs.stream().filter(kv -> kv.key.equals(key)).map(kv -> kv.value).findFirst();
    }

    @Override
    public void close() {
        logger.setLevel(previousLevel);
        logger.detachAppender(appender);
        appender.stop();
    }
}
