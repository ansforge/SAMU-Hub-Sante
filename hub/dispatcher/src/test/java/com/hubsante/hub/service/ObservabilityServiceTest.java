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

import static com.hubsante.hub.config.Constants.USE_CASE_SPAN_TAG;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.hubsante.hub.config.HubConfiguration;
import com.hubsante.hub.config.LogConstants;
import com.hubsante.model.EdxlHandler;
import com.hubsante.model.edxl.EdxlMessage;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

@DisplayName("ObservabilityService")
class ObservabilityServiceTest {

    private final Tracer tracer = mock(Tracer.class);
    private final Span span = mock(Span.class);
    private ObservabilityService observabilityService;

    @BeforeEach
    void setUp() {
        MDC.clear();
        HubConfiguration hubConfig = mock(HubConfiguration.class);
        when(hubConfig.getClientPropertiesRegistry())
                .thenReturn(mock(ClientPropertiesRegistry.class));
        observabilityService = new ObservabilityService(hubConfig, tracer);
    }

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    @DisplayName("bindUseCase should label the log context and the current span")
    void bindUseCaseShouldLabelLogsAndSpan() {
        when(tracer.currentSpan()).thenReturn(span);

        observabilityService.bindUseCase("createCase");

        assertThat(MDC.get(LogConstants.MESSAGE_TYPE.getKey())).isEqualTo("createCase");
        verify(span).tag(USE_CASE_SPAN_TAG, "createCase");
    }

    @Test
    @DisplayName("bindUseCase should label the log context without a current span")
    void bindUseCaseShouldWorkWithoutSpan() {
        when(tracer.currentSpan()).thenReturn(null);

        assertThatCode(() -> observabilityService.bindUseCase("createCase"))
                .doesNotThrowAnyException();
        assertThat(MDC.get(LogConstants.MESSAGE_TYPE.getKey())).isEqualTo("createCase");
    }

    @Test
    @DisplayName("bind should label the log context and the span with the message use case")
    void bindShouldLabelLogsAndSpanWithUseCase() throws Exception {
        when(tracer.currentSpan()).thenReturn(span);

        observabilityService.bind(messageOf("resourcesInfo"));

        assertThat(MDC.get(LogConstants.MESSAGE_TYPE.getKey())).isEqualTo("resourcesInfo");
        verify(span).tag(USE_CASE_SPAN_TAG, "resourcesInfo");
    }

    /** Built from JSON, so as to compile against every model-library version of the CI matrix. */
    private static EdxlMessage messageOf(String contentKey) throws Exception {
        return new EdxlHandler()
                .deserializeJsonEDXL(
                        """
                        {
                          "distributionID": "fr.health.samuA_1234",
                          "senderID": "fr.health.samuA",
                          "dateTimeSent": "2022-07-25T10:04:34+01:00",
                          "dateTimeExpires": "2072-07-25T10:04:34+01:00",
                          "distributionStatus": "Actual",
                          "distributionKind": "Report",
                          "descriptor": {
                            "language": "fr-FR",
                            "explicitAddress": {
                              "explicitAddressScheme": "hubex",
                              "explicitAddressValue": "fr.health.samuB"
                            }
                          },
                          "content": [
                            { "jsonContent": { "embeddedJsonContent": { "message": { "%s": {} } } } }
                          ]
                        }
                        """
                                .formatted(contentKey));
    }
}
