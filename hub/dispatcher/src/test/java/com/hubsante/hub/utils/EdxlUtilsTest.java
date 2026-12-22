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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.xml.XmlMapper;
import com.hubsante.model.edxl.DistributionKind;
import com.hubsante.model.edxl.DistributionStatus;
import com.hubsante.model.edxl.EdxlMessage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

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

    @Nested
    @DisplayName("useCaseOfUnvalidatedContent")
    class UseCaseOfUnvalidatedContent {

        private static final String RC_DE_HEADERS =
                """
                "messageId": "id", "sender": {"name": "a", "URI": "b"},
                "sentAt": "2022-07-25T10:04:34+01:00", "kind": "Report", "status": "Actual",
                "recipient": [{"name": "c", "URI": "d"}],
                """;

        private static JsonNode json(String message) throws Exception {
            return new ObjectMapper()
                    .readTree(
                            """
                            {"distributionID": "x",
                             "content": [{"jsonContent": {"embeddedJsonContent":
                               {"message": %s}}}]}
                            """
                                    .formatted(message));
        }

        private static JsonNode xml(String message) throws Exception {
            return new XmlMapper()
                    .readTree(
                            """
                            <edxlDistribution xmlns="urn:oasis:names:tc:emergency:EDXL:DE:2.0"
                                xmlns:xlink="http://www.w3.org/1999/xlink">
                              <distributionID>x</distributionID>
                              <content xlink:type="resource">
                                <contentObject xlink:type="resource">
                                  <contentXML>
                                    <embeddedXMLContent>%s</embeddedXMLContent>
                                  </contentXML>
                                </contentObject>
                              </content>
                            </edxlDistribution>
                            """
                                    .formatted(message));
        }

        @Test
        @DisplayName("should read the use case key of a JSON content, ignoring RC-DE headers")
        void shouldReadJsonUseCaseWithHeaders() throws Exception {
            JsonNode edxl = json("{" + RC_DE_HEADERS + "\"createCase\": {\"bad\": 1}}");

            assertEquals("createCase", EdxlUtils.useCaseOfUnvalidatedContent(edxl));
        }

        @Test
        @DisplayName("should read the use case key of a JSON content without RC-DE headers")
        void shouldReadJsonUseCaseWithoutHeaders() throws Exception {
            JsonNode edxl = json("{\"reference\": {\"invalid_key\": \"x\"}}");

            assertEquals("reference", EdxlUtils.useCaseOfUnvalidatedContent(edxl));
        }

        @Test
        @DisplayName("should read the use case element of an XML content, ignoring RC-DE headers")
        void shouldReadXmlUseCaseWithHeaders() throws Exception {
            JsonNode edxl =
                    xml(
                            """
                            <message xmlns="urn:emergency:eda:1.9">
                              <messageId>id</messageId>
                              <sender><name>a</name><URI>b</URI></sender>
                              <sentAt>2022-07-25T10:04:34+01:00</sentAt>
                              <kind>Report</kind>
                              <status>Actual</status>
                              <recipient><name>c</name><URI>d</URI></recipient>
                              <createCase xmlns="urn:emergency:eda:1.9:createcase">
                                <bad>1</bad>
                              </createCase>
                            </message>
                            """);

            assertEquals("createCase", EdxlUtils.useCaseOfUnvalidatedContent(edxl));
        }

        @Test
        @DisplayName("should read the use case element of an XML content without RC-DE headers")
        void shouldReadXmlUseCaseWithoutHeaders() throws Exception {
            JsonNode edxl =
                    xml(
                            """
                            <message xmlns="urn:emergency:eda:1.9">
                              <reference><invalid_key>x</invalid_key></reference>
                            </message>
                            """);

            assertEquals("reference", EdxlUtils.useCaseOfUnvalidatedContent(edxl));
        }

        @ParameterizedTest(name = "message {0}")
        @ValueSource(
                strings = {
                    // no business object
                    "{}",
                    // only RC-DE headers
                    "{\"messageId\": \"id\", \"kind\": \"Report\"}",
                    // several business objects
                    "{\"createCase\": {}, \"reference\": {}}",
                    // a known use case next to an unexpected key
                    "{\"createCase\": {}, \"foo\": {}}",
                    // a key that is not a use case of the models library
                    "{\"notAUseCase\": {}}",
                    // a custom message has no use case name of its own
                    "{\"customContent\": {}}",
                    // not an object
                    "\"createCase\"",
                    "null"
                })
        @DisplayName("should fall back to unknown when the JSON content has no single use case")
        void shouldFallBackToUnknownForJson(String message) throws Exception {
            assertEquals(
                    com.hubsante.hub.config.Constants.UNKNOWN,
                    EdxlUtils.useCaseOfUnvalidatedContent(json(message)));
        }

        @Test
        @DisplayName("should fall back to unknown when the XML content has several use cases")
        void shouldFallBackToUnknownForXmlWithSeveralUseCases() throws Exception {
            JsonNode edxl =
                    xml(
                            "<message><createCase><a>1</a></createCase><reference><b>1</b></reference></message>");

            assertEquals(
                    com.hubsante.hub.config.Constants.UNKNOWN,
                    EdxlUtils.useCaseOfUnvalidatedContent(edxl));
        }

        /**
         * An attribute of the message element is read as one more key: the use case is then not
         * the only key left, hence unknown. Safe for the metric cardinality, at the cost of the
         * information; not filtered by value type because an empty use case element ({@code
         * <reference/>}) is read as a text, not an object.
         */
        @Test
        @DisplayName("should fall back to unknown when the XML message element has an attribute")
        void shouldFallBackToUnknownForXmlMessageWithAttribute() throws Exception {
            JsonNode edxl =
                    xml(
                            """
                            <message xmlns="urn:emergency:eda:1.9"
                                xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                                xsi:schemaLocation="urn:emergency:eda:1.9 message.xsd">
                              <reference><invalid_key>x</invalid_key></reference>
                            </message>
                            """);

            assertEquals(
                    com.hubsante.hub.config.Constants.UNKNOWN,
                    EdxlUtils.useCaseOfUnvalidatedContent(edxl));
        }

        @Test
        @DisplayName("should read an empty XML use case element")
        void shouldReadEmptyXmlUseCase() throws Exception {
            JsonNode edxl = xml("<message xmlns=\"urn:emergency:eda:1.9\"><reference/></message>");

            assertEquals("reference", EdxlUtils.useCaseOfUnvalidatedContent(edxl));
        }

        @ParameterizedTest(name = "edxl {0}")
        @ValueSource(
                strings = {
                    "{}",
                    "{\"content\": []}",
                    "{\"content\": [{}]}",
                    "{\"content\": [{\"jsonContent\": {}}]}",
                    "[]"
                })
        @DisplayName("should fall back to unknown when there is no message object")
        void shouldFallBackToUnknownWithoutMessage(String edxl) throws Exception {
            assertEquals(
                    com.hubsante.hub.config.Constants.UNKNOWN,
                    EdxlUtils.useCaseOfUnvalidatedContent(new ObjectMapper().readTree(edxl)));
        }

        @Test
        @DisplayName("should fall back to unknown without a tree")
        void shouldFallBackToUnknownWithoutTree() {
            assertEquals(
                    com.hubsante.hub.config.Constants.UNKNOWN,
                    EdxlUtils.useCaseOfUnvalidatedContent(null));
        }
    }
}
