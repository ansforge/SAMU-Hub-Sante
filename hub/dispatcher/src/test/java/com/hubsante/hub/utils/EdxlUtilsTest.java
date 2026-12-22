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
package com.hubsante.hub.utils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.hubsante.model.edxl.DistributionKind;
import com.hubsante.model.edxl.DistributionStatus;
import com.hubsante.model.edxl.EdxlMessage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

public class EdxlUtilsTest {

    @Test
    @DisplayName("should build a hub-originated EDXL message addressed to the recipient")
    void shouldBuildEdxlMessageFromHub() {
        String recipientId = "fr.health.samu123";

        EdxlMessage edxlMessage = EdxlUtils.edxlMessageFromHub(recipientId, null);

        assertTrue(edxlMessage.getDistributionID().startsWith("fr.health.hub_"));
        assertEquals("fr.health.hub", edxlMessage.getSenderID());
        assertEquals(edxlMessage.getDateTimeExpires(), edxlMessage.getDateTimeSent().plusDays(1));
        assertEquals(DistributionStatus.ACTUAL, edxlMessage.getDistributionStatus());
        assertEquals(DistributionKind.ERROR, edxlMessage.getDistributionKind());
        assertEquals("fr-FR", edxlMessage.getDescriptor().getLanguage());
        assertEquals(
                "hubex",
                edxlMessage.getDescriptor().getExplicitAddress().getExplicitAddressScheme());
        assertEquals(
                recipientId,
                edxlMessage.getDescriptor().getExplicitAddress().getExplicitAddressValue());
    }

    @Test
    @DisplayName("should list the use cases of the embedded models library")
    void shouldListKnownUseCases() {
        // use cases present in every model-library version of the CI matrix
        assertThat(EdxlUtils.knownUseCases())
                .contains(
                        "createCase",
                        "createCaseHealth",
                        "createCaseHealthUpdate",
                        "reference",
                        "error",
                        "resourcesInfo",
                        "resourcesStatus",
                        "geoPositionsUpdate");
    }

    @Test
    @DisplayName("should not count the unknown fallback as a known use case")
    void shouldNotListUnknownUseCase() {
        assertThat(EdxlUtils.knownUseCases())
                .doesNotContain(com.hubsante.hub.config.Constants.UNKNOWN)
                .doesNotContain("customContent")
                .allSatisfy(useCase -> assertThat(useCase).isNotBlank());
    }
}
