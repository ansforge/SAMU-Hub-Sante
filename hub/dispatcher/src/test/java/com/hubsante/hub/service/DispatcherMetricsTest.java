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
package com.hubsante.hub.service;

import static com.hubsante.hub.config.AmqpConfiguration.DISTRIBUTION_EXCHANGE;
import static com.hubsante.hub.config.AmqpConfiguration.DLQ_EXPIRED_REASON;
import static com.hubsante.hub.config.AmqpConfiguration.ORIGINAL_ROUTING_KEY;
import static com.hubsante.hub.config.Constants.*;
import static com.hubsante.hub.service.ConversionStubs.echoConversionService;
import static com.hubsante.hub.testsupport.HubTestConstants.*;
import static com.hubsante.hub.testsupport.HubTestScaffolding.aHub;
import static com.hubsante.hub.testsupport.MessageTestUtils.*;
import static com.hubsante.hub.testsupport.MetricsUtils.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verify;

import com.hubsante.hub.testsupport.HubTestScaffolding;
import com.hubsante.model.report.ErrorCode;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.search.Search;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

@DisplayName("Dispatcher — metrics")
class DispatcherMetricsTest {

    private Dispatcher dispatcher;
    private MeterRegistry registry;
    private ConversionHandler conversionHandler;
    private ClientPropertiesRegistry clientPropertiesRegistry;
    private RabbitTemplate rabbitTemplate;

    @BeforeEach
    void setUp() {
        HubTestScaffolding.Hub hub = aHub().build();
        dispatcher = hub.dispatcher();
        registry = hub.registry();
        conversionHandler = hub.conversionHandler();
        clientPropertiesRegistry = hub.clientPropertiesRegistry();
        rabbitTemplate = hub.rabbitTemplate();
    }

    @Test
    @DisplayName("should increment counter")
    public void incrementMetricsCounter() throws IOException {
        // First we define specific searches to restrict metric vector on specific tags

        // total errors for samuA client (any reason, any vhost, etc)
        Search errorOverallSamuA = targetCounter(registry, CLIENT_ID_TAG, SAMU_A_ROUTING_KEY);
        // total contentType tagged errors for samuA client
        Search errorContentTypeSamuA =
                targetCounter(
                        registry,
                        REASON_TAG,
                        ErrorCode.NOT_ALLOWED_CONTENT_TYPE.getStatusString(),
                        CLIENT_ID_TAG,
                        SAMU_A_ROUTING_KEY);
        // total deliveryMode tagged errors for samuA client
        Search errorDeliveryModeSamuA =
                targetCounter(
                        registry,
                        REASON_TAG,
                        ErrorCode.DELIVERY_MODE_INCONSISTENCY.getStatusString(),
                        CLIENT_ID_TAG,
                        SAMU_A_ROUTING_KEY);
        // total deliveryMode tagged error for samu B client
        Search errorDeliveryModeSamuB =
                targetCounter(
                        registry,
                        REASON_TAG,
                        ErrorCode.DELIVERY_MODE_INCONSISTENCY.getStatusString(),
                        CLIENT_ID_TAG,
                        SAMU_B_ROUTING_KEY);

        // ensure counters are empty at startup
        assertNull(errorOverallSamuA.counter());
        assertNull(errorContentTypeSamuA.counter());
        assertNull(errorDeliveryModeSamuA.counter());

        // message without content type sent by SamuA
        Message noContentTypeMessageSamuA = createMessage("EDXL-DE", null);
        assertThrows(
                AmqpRejectAndDontRequeueException.class,
                () -> dispatcher.dispatch(noContentTypeMessageSamuA));

        // metrics filtered by "sender==samuA", or "sender==samuA &&
        // reason=NOT_ALLOWED_CONTENT_TYPE" should be 1
        // metrics filtered by "sender==samuA && reason==DELIVERY_MODE_INCONSISTENCY" should be 0
        assertEquals(1, getCurrentCount(errorContentTypeSamuA.counter()));
        assertNull(errorDeliveryModeSamuA.counter());
        assertEquals(1, getOverallCounterForClient(registry, SAMU_A_ROUTING_KEY));

        // same sender, different error
        Message nonPersistentMessageSamuA = createMessage("EDXL-DE", JSON);
        nonPersistentMessageSamuA
                .getMessageProperties()
                .setReceivedDeliveryMode(MessageDeliveryMode.NON_PERSISTENT);
        assertThrows(
                AmqpRejectAndDontRequeueException.class,
                () -> dispatcher.dispatch(nonPersistentMessageSamuA));

        // samuA && reason==NOT_ALLOWED_CONTENT_TYPE didn't increment
        // samuA && reason==DELIVERY_MODE_INCONSISTENCY is now 1
        // all errors for samuA is now 2
        assertEquals(1, getCurrentCount(errorContentTypeSamuA.counter()));
        assertEquals(1, getCurrentCount(errorDeliveryModeSamuA.counter()));
        assertEquals(2, getOverallCounterForClient(registry, SAMU_A_ROUTING_KEY));

        // create an DELIEVRY_MODE_INCONSISTENCY error, now from SamuB
        Message nonPersistentMessageSamuB = createMessage("EDXL-DE", XML, SAMU_B_ROUTING_KEY);
        nonPersistentMessageSamuB
                .getMessageProperties()
                .setReceivedDeliveryMode(MessageDeliveryMode.NON_PERSISTENT);
        assertThrows(
                AmqpRejectAndDontRequeueException.class,
                () -> dispatcher.dispatch(nonPersistentMessageSamuB));

        // samuB && reason==DELIVERY_MODE_INCONSISTENCY is now 1
        // overall reason==DELIVERY_MODE_INCONSISTENCY is now 2
        // overall editor=default-editor is now 3
        assertEquals(1, getCurrentCount(errorDeliveryModeSamuB.counter()));
        assertEquals(
                2,
                getOverallCounterForError(
                        registry, ErrorCode.DELIVERY_MODE_INCONSISTENCY.getStatusString()));
        assertEquals(3, getOverallCounterForEditor(registry, TEST_EDITOR));
    }

    @Test
    @DisplayName("should publish DISPATCHED_MESSAGE once for a direct dispatch")
    public void shouldPublishDispatchedMessageForDirectRouting() throws IOException {
        Message message = createMessage("EDXL-DE", JSON);

        dispatcher.dispatch(message);

        assertEquals(1, dispatchedMessageCount(registry));
    }

    @Test
    @DisplayName("should not publish DISPATCHED_MESSAGE when conversion is needed")
    public void shouldNotPublishDispatchedMessageForAlreadyConversionMessages() throws IOException {
        echoConversionService(conversionHandler);
        Message message = createMessage("EDXL-DE", JSON, SAMU_A_ROUTING_KEY, SAMU_V1_ROUTING_KEY);
        message.getMessageProperties().setReceivedExchange("internal-transfer");

        dispatcher.dispatch(message);

        assertEquals(0, dispatchedMessageCount(registry));
    }

    @Test
    @DisplayName("should label a rejected message with its recipient and the routed use case")
    public void shouldLabelRejectedMessageWithRecipientAndUseCase() throws IOException {
        dispatcher.dispatch(createMessage("EDXL-DE", JSON));
        String useCase = registry.get(DISPATCHED_MESSAGE).counter().getId().getTag(USE_CASE_TAG);
        doReturn(List.of(useCase))
                .when(clientPropertiesRegistry)
                .getClientInhibitedUseCases(SAMU_B_ROUTING_KEY);

        assertThrows(
                AmqpRejectAndDontRequeueException.class,
                () -> dispatcher.dispatch(createMessage("EDXL-DE", JSON)));

        Counter error = registry.get(DISPATCH_ERROR).counter();
        assertEquals(SAMU_B_ROUTING_KEY, error.getId().getTag(RECIPIENT_ID_TAG));
        assertEquals(
                useCase,
                error.getId().getTag(USE_CASE_TAG),
                "use_case must have the same format in both metrics");
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({
        "EDXL-DE/invalid-content-valid-envelope.json, fr.health.samuA, fr.health.samuB",
        "EDXL-DE/invalid-content-valid-envelope.xml,  fr.health.samuB, fr.health.samuA"
    })
    @DisplayName("should label an invalid content with its recipient and its use case")
    public void shouldLabelInvalidContentWithRecipientAndUseCase(
            String file, String sender, String recipient) throws IOException {
        Message message = createInvalidMessage(file, sender);

        assertThrows(AmqpRejectAndDontRequeueException.class, () -> dispatcher.dispatch(message));

        Counter error = registry.get(DISPATCH_ERROR).counter();
        assertEquals(ErrorCode.INVALID_MESSAGE.getStatusString(), error.getId().getTag(REASON_TAG));
        assertEquals(recipient, error.getId().getTag(RECIPIENT_ID_TAG));
        assertEquals("reference", error.getId().getTag(USE_CASE_TAG));
    }

    @Test
    @DisplayName(
            "should label an invalid content with a use case of the library the vhost does not support")
    public void shouldLabelInvalidContentWithUseCaseUnsupportedOnVhost() throws IOException {
        // createCase (CISU) is known to every models library but not supported on 15-15
        Message invalid =
                createInvalidMessage(
                        "EDXL-DE/invalid-content-valid-envelope.json", SAMU_A_ROUTING_KEY);
        String body =
                new String(invalid.getBody(), StandardCharsets.UTF_8)
                        .replace("\"reference\":", "\"createCase\":");
        Message message =
                new Message(body.getBytes(StandardCharsets.UTF_8), invalid.getMessageProperties());

        assertThrows(AmqpRejectAndDontRequeueException.class, () -> dispatcher.dispatch(message));

        assertEquals(
                "createCase", registry.get(DISPATCH_ERROR).counter().getId().getTag(USE_CASE_TAG));
    }

    @Test
    @DisplayName("should label an invalid content of no known use case as unknown")
    public void shouldLabelInvalidContentOfUnknownUseCaseUnknown() throws IOException {
        Message invalid =
                createInvalidMessage(
                        "EDXL-DE/invalid-content-valid-envelope.json", SAMU_A_ROUTING_KEY);
        String body =
                new String(invalid.getBody(), StandardCharsets.UTF_8)
                        .replace("\"reference\":", "\"notAUseCase\":");
        Message message =
                new Message(body.getBytes(StandardCharsets.UTF_8), invalid.getMessageProperties());

        assertThrows(AmqpRejectAndDontRequeueException.class, () -> dispatcher.dispatch(message));

        Counter error = registry.get(DISPATCH_ERROR).counter();
        assertEquals(SAMU_B_ROUTING_KEY, error.getId().getTag(RECIPIENT_ID_TAG));
        assertEquals(UNKNOWN, error.getId().getTag(USE_CASE_TAG));
    }

    @Test
    @DisplayName("should label an unreadable envelope as unknown")
    public void shouldLabelUnreadableEnvelopeUnknown() throws IOException {
        Message message =
                createInvalidMessage(
                        "EDXL-DE/missing-EDXL-required-field.json", SAMU_A_ROUTING_KEY);

        assertThrows(AmqpRejectAndDontRequeueException.class, () -> dispatcher.dispatch(message));

        Counter error = registry.get(DISPATCH_ERROR).counter();
        assertEquals(UNKNOWN, error.getId().getTag(RECIPIENT_ID_TAG));
        assertEquals(UNKNOWN, error.getId().getTag(USE_CASE_TAG));
    }

    @Test
    @DisplayName("should label a returned message with its recipient and use case")
    public void shouldLabelReturnedMessageWithRecipientAndUseCase() throws IOException {
        dispatcher.dispatch(createMessage("EDXL-DE", JSON));
        String useCase = registry.get(DISPATCHED_MESSAGE).counter().getId().getTag(USE_CASE_TAG);
        Message message = createMessage("EDXL-DE", JSON);
        message.getMessageProperties().setHeader(ORIGINAL_ROUTING_KEY, SAMU_A_ROUTING_KEY);

        returnsCallback().returnedMessage(returned(message));

        Counter error =
                registry.get(DISPATCH_ERROR)
                        .tag(REASON_TAG, ErrorCode.UNROUTABLE_MESSAGE.getStatusString())
                        .counter();
        assertEquals(SAMU_B_ROUTING_KEY, error.getId().getTag(RECIPIENT_ID_TAG));
        assertEquals(useCase, error.getId().getTag(USE_CASE_TAG));
    }

    @Test
    @DisplayName("should label an unreadable returned message as unknown")
    public void shouldLabelUnreadableReturnedMessageUnknown() {
        MessageProperties properties = new MessageProperties();
        properties.setContentType(JSON);
        properties.setHeader(ORIGINAL_ROUTING_KEY, SAMU_A_ROUTING_KEY);
        Message message = new Message("not an EDXL".getBytes(StandardCharsets.UTF_8), properties);

        assertDoesNotThrow(() -> returnsCallback().returnedMessage(returned(message)));

        Counter error = registry.get(DISPATCH_ERROR).counter();
        assertEquals(UNKNOWN, error.getId().getTag(RECIPIENT_ID_TAG));
        assertEquals(UNKNOWN, error.getId().getTag(USE_CASE_TAG));
    }

    @Test
    @DisplayName("should publish business errors and returned messages with the same label keys")
    public void shouldPublishAllErrorSeriesWithTheSameLabelKeys() throws IOException {
        Message nonPersistent = createMessage("EDXL-DE", JSON);
        nonPersistent
                .getMessageProperties()
                .setReceivedDeliveryMode(MessageDeliveryMode.NON_PERSISTENT);
        assertThrows(
                AmqpRejectAndDontRequeueException.class, () -> dispatcher.dispatch(nonPersistent));
        Message unreadable =
                createInvalidMessage(
                        "EDXL-DE/missing-EDXL-required-field.json", SAMU_A_ROUTING_KEY);
        assertThrows(
                AmqpRejectAndDontRequeueException.class, () -> dispatcher.dispatch(unreadable));
        Message returned = createMessage("EDXL-DE", JSON);
        returned.getMessageProperties().setHeader(ORIGINAL_ROUTING_KEY, SAMU_A_ROUTING_KEY);
        returnsCallback().returnedMessage(returned(returned));

        // SimpleMeterRegistry accepts different key sets for one name, Prometheus does not
        assertEquals(3, registry.find(DISPATCH_ERROR).counters().size());
        assertEquals(
                Set.of(
                        Set.of(
                                REASON_TAG,
                                CLIENT_ID_TAG,
                                VHOST_TAG,
                                EDITOR_TAG,
                                RECIPIENT_ID_TAG,
                                SENDER_ARS_TAG,
                                RECIPIENT_ARS_TAG,
                                USE_CASE_TAG)),
                tagKeySets(registry, DISPATCH_ERROR));
    }

    @Test
    @DisplayName("should count a business message in the dispatched message metric only")
    public void shouldCountBusinessMessageAsDispatchedMessageOnly() throws IOException {
        dispatcher.dispatch(createMessage("EDXL-DE", JSON));

        assertEquals(1, dispatchedMessageCount(registry));
        assertTrue(registry.find(DISPATCHED_REFERENCE).counters().isEmpty());
    }

    @Test
    @DisplayName("should count an acknowledgement without refused flag as a not refused reference")
    public void shouldCountAckWithoutFlagAsNotRefusedReference() throws IOException {
        dispatcher.dispatch(createMessage("rc-ref", JSON));

        assertEquals(0, dispatchedMessageCount(registry));
        Counter reference = registry.get(DISPATCHED_REFERENCE).counter();
        assertEquals("false", reference.getId().getTag(REFUSED_TAG));
        assertEquals(1, reference.count());
    }

    @Test
    @DisplayName("should count an acknowledgement refused or not according to its flag")
    public void shouldCountAckAccordingToRefusedFlag() throws IOException {
        dispatcher.dispatch(rcRef(true));
        dispatcher.dispatch(rcRef(false));
        dispatcher.dispatch(rcRef(true));

        assertEquals(2, registry.find(DISPATCHED_REFERENCE).counters().size());
        assertEquals(
                2, registry.get(DISPATCHED_REFERENCE).tag(REFUSED_TAG, "true").counter().count());
        assertEquals(
                1, registry.get(DISPATCHED_REFERENCE).tag(REFUSED_TAG, "false").counter().count());
        assertEquals(0, dispatchedMessageCount(registry));
    }

    @Test
    @DisplayName(
            "should label every reference series with sender, recipient, their ARS, vhost, editor and refused")
    public void shouldLabelReferenceSeries() throws IOException {
        dispatcher.dispatch(rcRef(true));
        dispatcher.dispatch(createMessage("rc-ref", JSON));

        // SimpleMeterRegistry accepts different key sets for one name, Prometheus does not
        assertEquals(2, registry.find(DISPATCHED_REFERENCE).counters().size());
        assertEquals(
                Set.of(
                        Set.of(
                                CLIENT_ID_TAG,
                                RECIPIENT_ID_TAG,
                                SENDER_ARS_TAG,
                                RECIPIENT_ARS_TAG,
                                VHOST_TAG,
                                EDITOR_TAG,
                                REFUSED_TAG)),
                tagKeySets(registry, DISPATCHED_REFERENCE));
        Counter refused = registry.get(DISPATCHED_REFERENCE).tag(REFUSED_TAG, "true").counter();
        assertEquals(SAMU_A_ROUTING_KEY, refused.getId().getTag(CLIENT_ID_TAG));
        assertEquals(SAMU_B_ROUTING_KEY, refused.getId().getTag(RECIPIENT_ID_TAG));
        assertEquals(TEST_EDITOR, refused.getId().getTag(EDITOR_TAG));
    }

    @Test
    @DisplayName("should label every dispatched message series with the same label keys")
    public void shouldLabelDispatchedMessageSeriesWithTheSameKeys() throws IOException {
        dispatcher.dispatch(createMessage("EDXL-DE", JSON));
        dispatcher.dispatch(referenceSentAsReport());

        // SimpleMeterRegistry accepts different key sets for one name, Prometheus does not
        assertEquals(2, registry.find(DISPATCHED_MESSAGE).counters().size());
        assertEquals(
                Set.of(
                        Set.of(
                                CLIENT_ID_TAG,
                                RECIPIENT_ID_TAG,
                                SENDER_ARS_TAG,
                                RECIPIENT_ARS_TAG,
                                VHOST_TAG,
                                USE_CASE_TAG,
                                EDITOR_TAG)),
                tagKeySets(registry, DISPATCHED_MESSAGE));
    }

    @Test
    @DisplayName("should count a reference not sent as an acknowledgement as a dispatched message")
    public void shouldCountReferenceWithoutAckKindAsDispatchedMessage() throws IOException {
        dispatcher.dispatch(referenceSentAsReport());

        assertTrue(registry.find(DISPATCHED_REFERENCE).counters().isEmpty());
        assertEquals(
                1,
                registry.get(DISPATCHED_MESSAGE).tag(USE_CASE_TAG, "reference").counter().count());
    }

    @Test
    @DisplayName("should label a rejected acknowledgement error with the reference use case")
    public void shouldLabelRejectedAckWithReferenceUseCase() throws IOException {
        Message ack = rcRef(true);
        ack.getMessageProperties().setReceivedDeliveryMode(MessageDeliveryMode.NON_PERSISTENT);

        assertThrows(AmqpRejectAndDontRequeueException.class, () -> dispatcher.dispatch(ack));

        Counter error = registry.get(DISPATCH_ERROR).counter();
        assertEquals("reference", error.getId().getTag(USE_CASE_TAG));
        assertEquals(SAMU_B_ROUTING_KEY, error.getId().getTag(RECIPIENT_ID_TAG));
        assertTrue(registry.find(DISPATCHED_REFERENCE).counters().isEmpty());
    }

    @Test
    @DisplayName("should label a dispatched message with the ARS of its sender and recipient")
    public void shouldLabelDispatchedMessageWithArs() throws IOException {
        dispatcher.dispatch(createMessage("EDXL-DE", JSON));

        assertArs(registry.get(DISPATCHED_MESSAGE).counter(), SAMU_A_ARS, SAMU_B_ARS);
    }

    @Test
    @DisplayName("should label an acknowledgement with the ARS of its sender and recipient")
    public void shouldLabelReferenceWithArs() throws IOException {
        dispatcher.dispatch(createMessage("rc-ref", JSON));

        assertArs(registry.get(DISPATCHED_REFERENCE).counter(), SAMU_A_ARS, SAMU_B_ARS);
    }

    @Test
    @DisplayName("should label a recipient missing from the topology with the unknown ARS")
    public void shouldLabelRecipientMissingFromTopologyWithUnknownArs() throws IOException {
        doReturn(null).when(clientPropertiesRegistry).get(SAMU_B_ROUTING_KEY);

        dispatcher.dispatch(createMessage("EDXL-DE", JSON));

        Counter counter = registry.get(DISPATCHED_MESSAGE).counter();
        assertEquals(SAMU_B_ROUTING_KEY, counter.getId().getTag(RECIPIENT_ID_TAG));
        assertArs(counter, SAMU_A_ARS, UNKNOWN_ARS);
    }

    @Test
    @DisplayName("should label a sender without ARS with the unknown ARS")
    public void shouldLabelSenderWithoutArsWithUnknownArs() throws IOException {
        dispatcher.dispatch(
                createMessage("EDXL-DE", JSON, SAMU_V1_ROUTING_KEY, SAMU_B_ROUTING_KEY));

        Counter counter = registry.get(DISPATCHED_MESSAGE).counter();
        assertEquals(SAMU_V1_ROUTING_KEY, counter.getId().getTag(CLIENT_ID_TAG));
        assertArs(counter, UNKNOWN_ARS, SAMU_B_ARS);
    }

    @Test
    @DisplayName("should label a rejected message with the ARS of its sender and recipient")
    public void shouldLabelRejectedMessageWithArs() throws IOException {
        Message message = createMessage("EDXL-DE", JSON);
        message.getMessageProperties().setReceivedDeliveryMode(MessageDeliveryMode.NON_PERSISTENT);

        assertThrows(AmqpRejectAndDontRequeueException.class, () -> dispatcher.dispatch(message));

        assertArs(registry.get(DISPATCH_ERROR).counter(), SAMU_A_ARS, SAMU_B_ARS);
    }

    @Test
    @DisplayName("should label a returned message with the ARS of its sender and recipient")
    public void shouldLabelReturnedMessageWithArs() throws IOException {
        Message message = createMessage("EDXL-DE", JSON);
        message.getMessageProperties().setHeader(ORIGINAL_ROUTING_KEY, SAMU_A_ROUTING_KEY);

        returnsCallback().returnedMessage(returned(message));

        assertArs(registry.get(DISPATCH_ERROR).counter(), SAMU_A_ARS, SAMU_B_ARS);
    }

    @Test
    @DisplayName("should keep the sender ARS when the envelope is unreadable")
    public void shouldKeepSenderArsForUnreadableEnvelope() throws IOException {
        Message message =
                createInvalidMessage(
                        "EDXL-DE/missing-EDXL-required-field.json", SAMU_A_ROUTING_KEY);

        assertThrows(AmqpRejectAndDontRequeueException.class, () -> dispatcher.dispatch(message));

        assertArs(registry.get(DISPATCH_ERROR).counter(), SAMU_A_ARS, UNKNOWN_ARS);
    }

    @Test
    @DisplayName("should keep the sender ARS when a returned message is unreadable")
    public void shouldKeepSenderArsForUnreadableReturnedMessage() {
        Message message = amqpMessage("not an EDXL");
        message.getMessageProperties().setHeader(ORIGINAL_ROUTING_KEY, SAMU_A_ROUTING_KEY);

        returnsCallback().returnedMessage(returned(message));

        assertArs(registry.get(DISPATCH_ERROR).counter(), SAMU_A_ARS, UNKNOWN_ARS);
    }

    @Test
    @DisplayName(
            "should label a dispatched message from a hubex partner with its EDXL sender, not the technical routing key")
    public void shouldLabelDispatchedMessageWithEdxlSender() throws IOException {
        dispatcher.dispatch(fromFire("EDXL-DE"));

        Counter counter = registry.get(DISPATCHED_MESSAGE).counter();
        assertEquals(SDIS_C_ROUTING_KEY, counter.getId().getTag(CLIENT_ID_TAG));
    }

    @Test
    @DisplayName(
            "should derive the editor and ARS of a hubex partner's message from its EDXL sender")
    public void shouldDeriveEditorAndArsFromEdxlSender() throws IOException {
        doReturn("sdis-editor").when(clientPropertiesRegistry).getClientEditor(SDIS_C_ROUTING_KEY);
        doReturn("SDIS-ARS").when(clientPropertiesRegistry).getClientArs(SDIS_C_ROUTING_KEY);

        dispatcher.dispatch(fromFire("EDXL-DE"));

        Counter counter = registry.get(DISPATCHED_MESSAGE).counter();
        assertEquals("sdis-editor", counter.getId().getTag(EDITOR_TAG));
        assertEquals("SDIS-ARS", counter.getId().getTag(SENDER_ARS_TAG));
    }

    @Test
    @DisplayName(
            "should label an acknowledgement from a hubex partner with its EDXL sender, not the technical routing key")
    public void shouldLabelReferenceWithEdxlSender() throws IOException {
        dispatcher.dispatch(fromFire("rc-ref"));

        Counter counter = registry.get(DISPATCHED_REFERENCE).counter();
        assertEquals(SDIS_C_ROUTING_KEY, counter.getId().getTag(CLIENT_ID_TAG));
    }

    @Test
    @DisplayName(
            "should label a rejected message from a hubex partner with its EDXL sender, not the technical routing key")
    public void shouldLabelRejectedMessageWithEdxlSender() throws IOException {
        dispatcher.dispatch(fromFire("EDXL-DE"));
        String useCase = registry.get(DISPATCHED_MESSAGE).counter().getId().getTag(USE_CASE_TAG);
        doReturn(List.of(useCase))
                .when(clientPropertiesRegistry)
                .getClientInhibitedUseCases(SAMU_V3_ROUTING_KEY);

        assertThrows(
                AmqpRejectAndDontRequeueException.class,
                () -> dispatcher.dispatch(fromFire("EDXL-DE")));

        Counter error = registry.get(DISPATCH_ERROR).counter();
        assertEquals(SDIS_C_ROUTING_KEY, error.getId().getTag(CLIENT_ID_TAG));
    }

    @Test
    @DisplayName(
            "should label a sender inconsistency with the routing key, the authenticated identity")
    public void shouldLabelSenderInconsistencyWithRoutingKey() throws IOException {
        Message message = createMessage("EDXL-DE", JSON);
        message.getMessageProperties().setReceivedRoutingKey(INCONSISTENT_ROUTING_KEY);

        assertThrows(AmqpRejectAndDontRequeueException.class, () -> dispatcher.dispatch(message));

        Counter error = registry.get(DISPATCH_ERROR).counter();
        assertEquals(
                ErrorCode.SENDER_INCONSISTENCY.getStatusString(), error.getId().getTag(REASON_TAG));
        assertEquals(INCONSISTENT_ROUTING_KEY, error.getId().getTag(CLIENT_ID_TAG));
    }

    @Test
    @DisplayName("should label an unreadable envelope with the routing key as sender")
    public void shouldLabelUnreadableEnvelopeWithRoutingKey() throws IOException {
        Message message =
                createInvalidMessage("EDXL-DE/missing-EDXL-required-field.json", FIRE_ROUTING_KEY);

        assertThrows(AmqpRejectAndDontRequeueException.class, () -> dispatcher.dispatch(message));

        Counter error = registry.get(DISPATCH_ERROR).counter();
        assertEquals(FIRE_ROUTING_KEY, error.getId().getTag(CLIENT_ID_TAG));
    }

    @Test
    @DisplayName(
            "should label a returned message from a hubex partner with its EDXL sender, not the technical routing key")
    public void shouldLabelReturnedMessageWithEdxlSender() throws IOException {
        Message message = fromFire("EDXL-DE");
        message.getMessageProperties().setHeader(ORIGINAL_ROUTING_KEY, FIRE_ROUTING_KEY);

        returnsCallback().returnedMessage(returned(message));

        Counter error = registry.get(DISPATCH_ERROR).counter();
        assertEquals(SDIS_C_ROUTING_KEY, error.getId().getTag(CLIENT_ID_TAG));
    }

    @Test
    @DisplayName("should label an unreadable returned message with the routing key as sender")
    public void shouldLabelUnreadableReturnedMessageWithRoutingKey() {
        Message message = amqpMessage("not an EDXL");
        message.getMessageProperties().setHeader(ORIGINAL_ROUTING_KEY, FIRE_ROUTING_KEY);

        returnsCallback().returnedMessage(returned(message));

        Counter error = registry.get(DISPATCH_ERROR).counter();
        assertEquals(FIRE_ROUTING_KEY, error.getId().getTag(CLIENT_ID_TAG));
    }

    @Test
    @DisplayName(
            "should label an invalid content from a hubex partner with its EDXL sender, read from the envelope")
    public void shouldLabelInvalidContentWithConsistentEdxlSender() throws IOException {
        Message message = amqpMessage(invalidContentSentBy(SDIS_C_ROUTING_KEY));
        message.getMessageProperties().setReceivedRoutingKey(FIRE_ROUTING_KEY);

        assertThrows(AmqpRejectAndDontRequeueException.class, () -> dispatcher.dispatch(message));

        Counter error = registry.get(DISPATCH_ERROR).counter();
        assertEquals(ErrorCode.INVALID_MESSAGE.getStatusString(), error.getId().getTag(REASON_TAG));
        assertEquals(SDIS_C_ROUTING_KEY, error.getId().getTag(CLIENT_ID_TAG));
    }

    @Test
    @DisplayName(
            "should label an invalid content with the routing key when its EDXL sender is not the health client's own")
    public void shouldLabelInvalidContentWithRoutingKeyWhenEdxlSenderInconsistent()
            throws IOException {
        Message message =
                createInvalidMessage(
                        "EDXL-DE/invalid-content-valid-envelope.json", SAMU_B_ROUTING_KEY);

        assertThrows(AmqpRejectAndDontRequeueException.class, () -> dispatcher.dispatch(message));

        Counter error = registry.get(DISPATCH_ERROR).counter();
        assertEquals(ErrorCode.INVALID_MESSAGE.getStatusString(), error.getId().getTag(REASON_TAG));
        assertEquals(SAMU_B_ROUTING_KEY, error.getId().getTag(CLIENT_ID_TAG));
    }

    @Test
    @DisplayName(
            "should label a sender inconsistency from a hubex partner with its technical routing key")
    public void shouldLabelHubexSenderInconsistencyWithRoutingKey() throws IOException {
        Message message = createMessage("EDXL-DE", JSON);
        message.getMessageProperties().setReceivedRoutingKey(FIRE_ROUTING_KEY);

        assertThrows(AmqpRejectAndDontRequeueException.class, () -> dispatcher.dispatch(message));

        Counter error = registry.get(DISPATCH_ERROR).counter();
        assertEquals(
                ErrorCode.SENDER_INCONSISTENCY.getStatusString(), error.getId().getTag(REASON_TAG));
        assertEquals(FIRE_ROUTING_KEY, error.getId().getTag(CLIENT_ID_TAG));
    }

    @Test
    @DisplayName(
            "should label a dead-lettered message from a hubex partner with its EDXL sender, not the technical routing key")
    public void shouldLabelDeadLetteredMessageWithEdxlSender() throws IOException {
        Message message = applyRabbitmqDLQHeaders(fromFire("EDXL-DE"), DLQ_EXPIRED_REASON);

        assertThrows(
                AmqpRejectAndDontRequeueException.class, () -> dispatcher.dispatchDLQ(message));

        Counter error = registry.get(DISPATCH_ERROR).counter();
        assertEquals(
                ErrorCode.DEAD_LETTER_QUEUED.getStatusString(), error.getId().getTag(REASON_TAG));
        assertEquals(SDIS_C_ROUTING_KEY, error.getId().getTag(CLIENT_ID_TAG));
    }

    /** The sample with a valid envelope and an invalid content, sent by another client. */
    private static String invalidContentSentBy(String sender) throws IOException {
        String body = getInvalidMessage("EDXL-DE/invalid-content-valid-envelope.json");
        assertTrue(body.contains(SAMU_A_ROUTING_KEY));
        return body.replace(SAMU_A_ROUTING_KEY, sender);
    }

    /**
     * A sample sent by sdisC to samuV3 and received, as through the hubex shovel, with the shared
     * technical routing key.
     */
    private static Message fromFire(String sample) throws IOException {
        Message message = createMessage(sample, JSON, SDIS_C_ROUTING_KEY, SAMU_V3_ROUTING_KEY);
        message.getMessageProperties().setReceivedRoutingKey(FIRE_ROUTING_KEY);
        return message;
    }

    private static void assertArs(Counter counter, String senderArs, String recipientArs) {
        assertEquals(senderArs, counter.getId().getTag(SENDER_ARS_TAG));
        assertEquals(recipientArs, counter.getId().getTag(RECIPIENT_ARS_TAG));
    }

    /** The rc-ref sample sent with another distribution kind than Ack. */
    private static Message referenceSentAsReport() throws IOException {
        String ackKind = "\"distributionKind\": \"Ack\"";
        String body = getSampleMessage("rc-ref", false);
        assertTrue(body.contains(ackKind));
        return amqpMessage(body.replace(ackKind, "\"distributionKind\": \"Report\""));
    }

    /** The rc-ref sample with an explicit refused flag on its reference. */
    private static Message rcRef(boolean refused) throws IOException {
        String referencedId =
                "\"distributionID\": \"fr.health.samuB_2607723d-507d-4cbf-bf74-12345f7064cd\"";
        String body = getSampleMessage("rc-ref", false);
        assertTrue(body.contains(referencedId));
        return amqpMessage(body.replace(referencedId, referencedId + ", \"refused\": " + refused));
    }

    private static Message amqpMessage(String body) {
        MessageProperties properties = new MessageProperties();
        properties.setReceivedRoutingKey(SAMU_A_ROUTING_KEY);
        properties.setReceivedDeliveryMode(MessageDeliveryMode.PERSISTENT);
        properties.setContentType(JSON);
        return new Message(body.getBytes(StandardCharsets.UTF_8), properties);
    }

    private RabbitTemplate.ReturnsCallback returnsCallback() {
        ArgumentCaptor<RabbitTemplate.ReturnsCallback> captor =
                ArgumentCaptor.forClass(RabbitTemplate.ReturnsCallback.class);
        verify(rabbitTemplate).setReturnsCallback(captor.capture());
        return captor.getValue();
    }

    private static ReturnedMessage returned(Message message) {
        return new ReturnedMessage(
                message, 312, "NO_ROUTE", DISTRIBUTION_EXCHANGE, SAMU_B_MESSAGE_QUEUE);
    }

    private static Set<Set<String>> tagKeySets(MeterRegistry registry, String name) {
        return registry.find(name).counters().stream()
                .map(
                        counter ->
                                counter.getId().getTags().stream()
                                        .map(Tag::getKey)
                                        .collect(Collectors.toSet()))
                .collect(Collectors.toSet());
    }

    private static double dispatchedMessageCount(MeterRegistry registry) {
        return registry.find(DISPATCHED_MESSAGE).counters().stream()
                .mapToDouble(Counter::count)
                .sum();
    }
}
