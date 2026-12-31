package loadtesting;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hubsante.model.EdxlHandler;
import com.hubsante.model.Utils;
import com.hubsante.model.Validator;
import loadtesting.clients.ClientPair;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Stream;

import static loadtesting.Constants.GATLING_EL_SENDER_ID_KEY;
import static loadtesting.Constants.SENDER_ID_ROUTING_KEY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SimulationUtilsTest {
    private static final ObjectMapper jsonMapper = Utils.getJsonMapper();

    private static final ClientPair SAMU1_TO_NEXSIS = new ClientPair("fr.health.test.samu1-v3", "fr.fire.nexsis.sdisZ");
    private static final ClientPair SAMU2_TO_NEXSIS = new ClientPair("fr.health.test.samu2-v3", "fr.fire.nexsis.sdisZ");
    private static final ClientPair NEXSIS_TO_SAMU1 = new ClientPair("fr.fire.nexsis.sdisZ", "fr.health.test.samu1-v3");
    private static final ClientPair NEXSIS_TO_SAMU2 = new ClientPair("fr.fire.nexsis.sdisZ", "fr.health.test.samu2-v3");

    @Test
    void senderIdRoutingKeyTargetsSenderIdFeederKey() {
        assertThat(SENDER_ID_ROUTING_KEY).isEqualTo("#{" + GATLING_EL_SENDER_ID_KEY + "}");
    }

    @Test
    void singleMessageFeederUsesSuppliedPairForEachMessageAndKeepsTheFixtureCaseId() throws Exception {
        String rsEda = SimulationUtils.loadSampleFile("rs-eda.json");
        String fixtureCaseId = jsonMapper.readTree(rsEda).findValue("caseId").asText();
        Iterator<Map<String, Object>> feeder = SimulationUtils.generateFlowFeeder(
                List.of(rsEda), alternating(SAMU1_TO_NEXSIS, SAMU2_TO_NEXSIS), MessageFormat.JSON);

        for (ClientPair expected : List.of(SAMU1_TO_NEXSIS, SAMU2_TO_NEXSIS, SAMU1_TO_NEXSIS)) {
            Map<String, Object> entry = feeder.next();

            assertThat(pairOf(entry)).isEqualTo(expected);
            assertAddressedTo(entry.get(SimulationUtils.messageKey(0)), expected);
            assertThat(caseIdOf(entry.get(SimulationUtils.messageKey(0)))).isEqualTo(fixtureCaseId);
        }
    }

    @Test
    void chainFeederUsesSamePairAndCaseIdForEveryMessage() throws Exception {
        Iterator<Map<String, Object>> feeder = SimulationUtils.generateFlowFeeder(
                List.of(SimulationUtils.loadSampleFile("rs-ri.json"), SimulationUtils.loadSampleFile("rs-sr.json"),
                        SimulationUtils.loadSampleFile("rs-sr.json")),
                alternating(SAMU1_TO_NEXSIS, SAMU2_TO_NEXSIS), MessageFormat.JSON);

        for (ClientPair expected : List.of(SAMU1_TO_NEXSIS, SAMU2_TO_NEXSIS)) {
            Map<String, Object> entry = feeder.next();

            assertThat(pairOf(entry)).isEqualTo(expected);
            String caseId = caseIdOf(entry.get(SimulationUtils.messageKey(0)));
            assertThat(caseId).startsWith(expected.senderId() + "_");
            for (int i = 0; i < 3; i++) {
                assertAddressedTo(entry.get(SimulationUtils.messageKey(i)), expected);
                assertThat(caseIdOf(entry.get(SimulationUtils.messageKey(i)))).isEqualTo(caseId);
            }
        }
    }

    @Test
    void chainFeederDrawsANewCaseIdForEachEntry() throws Exception {
        String rcRi = SimulationUtils.loadSampleFile("rc-ri.json");
        Iterator<Map<String, Object>> feeder = SimulationUtils.generateFlowFeeder(
                List.of(rcRi, rcRi), () -> NEXSIS_TO_SAMU1, MessageFormat.JSON);

        String first = caseIdOf(feeder.next().get(SimulationUtils.messageKey(0)));
        String second = caseIdOf(feeder.next().get(SimulationUtils.messageKey(0)));

        assertThat(first).isNotEqualTo(second);
    }

    @ParameterizedTest
    @ValueSource(strings = {"rc-eda.json", "rc-ref.json", "rc-ri.json", "rc-ri-creation.json", "rc-ri-maj-1.json", "rc-ri-maj-2.json"})
    void xmlMessageIsValidAndKeepsTheSampleContent(String sample) throws Exception {
        String useCase = SimulationUtils.loadSampleFile(sample);

        String xml = singleMessage(useCase, MessageFormat.XML);

        assertThatCode(() -> new Validator().validateXML(xml, "EDXL-DE-full.xsd")).doesNotThrowAnyException();
        assertAddressedTo(xmlToJson(xml), NEXSIS_TO_SAMU1);
        JsonNode message = jsonMapper.readTree(xmlToJson(xml)).at("/content/0/jsonContent/embeddedJsonContent/message");
        jsonMapper.readTree(useCase).fields().forEachRemaining(
                field -> assertThat(message.get(field.getKey())).isEqualTo(field.getValue()));
    }

    @Test
    void xmlChainUsesSamePairAndCaseIdForEveryMessage() throws Exception {
        Iterator<Map<String, Object>> feeder = SimulationUtils.generateFlowFeeder(
                List.of(SimulationUtils.loadSampleFile("rc-ri-creation.json"), SimulationUtils.loadSampleFile("rc-ri-maj-1.json"),
                        SimulationUtils.loadSampleFile("rc-ri-maj-2.json")),
                alternating(NEXSIS_TO_SAMU1, NEXSIS_TO_SAMU2), MessageFormat.XML);

        for (ClientPair expected : List.of(NEXSIS_TO_SAMU1, NEXSIS_TO_SAMU2)) {
            Map<String, Object> entry = feeder.next();

            assertThat(pairOf(entry)).isEqualTo(expected);
            String caseId = caseIdOf(xmlToJson(entry.get(SimulationUtils.messageKey(0))));
            assertThat(caseId).startsWith(expected.senderId() + "_");
            for (int i = 0; i < 3; i++) {
                String message = xmlToJson(entry.get(SimulationUtils.messageKey(i)));
                assertAddressedTo(message, expected);
                assertThat(caseIdOf(message)).isEqualTo(caseId);
            }
        }
    }

    @Test
    void xmlMessageKeepsAccents() throws Exception {
        String useCase = """
                {"resourcesInfoCisu": {"caseId": "fr.fire.é", "resource": []}}""";

        assertThat(singleMessage(useCase, MessageFormat.XML)).contains("fr.fire.é");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"unknownUseCase\": {\"caseId\": \"1\"}}",
            "{\"resourcesInfoCisu\": {\"caseId\": \"1\", \"unknownField\": \"1\"}}",
            "{\"resourcesInfoCisu\": {\"caseId\": \"1\", \"resource\": \"not a list\"}}"
    })
    void xmlFeederFailsOnASampleThatCannotBeConverted(String useCase) {
        assertThatThrownBy(() -> singleMessage(useCase, MessageFormat.XML))
                .hasCauseInstanceOf(JsonProcessingException.class);
    }

    private static String singleMessage(String useCase, MessageFormat format) {
        return (String) SimulationUtils.generateFlowFeeder(List.of(useCase), () -> NEXSIS_TO_SAMU1, format)
                .next().get(SimulationUtils.messageKey(0));
    }

    private static String xmlToJson(Object xml) throws Exception {
        EdxlHandler edxlHandler = new EdxlHandler();
        return edxlHandler.serializeJsonEDXL(edxlHandler.deserializeXmlEDXL((String) xml));
    }

    private static Supplier<ClientPair> alternating(ClientPair first, ClientPair second) {
        Iterator<ClientPair> pairs = Stream.iterate(first, pair -> pair == first ? second : first).iterator();
        return pairs::next;
    }

    private static ClientPair pairOf(Map<String, Object> entry) {
        return new ClientPair((String) entry.get("senderId"), (String) entry.get("recipientId"));
    }

    private static void assertAddressedTo(Object message, ClientPair pair) throws Exception {
        JsonNode edxl = jsonMapper.readTree((String) message);
        assertThat(edxl.get("senderID").asText()).isEqualTo(pair.senderId());
        assertThat(edxl.get("distributionID").asText()).startsWith(pair.senderId() + "_");
        assertThat(edxl.at("/descriptor/explicitAddress/explicitAddressValue").asText()).isEqualTo(pair.recipientId());
        JsonNode distributionElement = edxl.at("/content/0/jsonContent/embeddedJsonContent/message");
        assertThat(distributionElement.at("/sender/URI").asText()).isEqualTo("hubex:" + pair.senderId());
        assertThat(distributionElement.at("/recipient/0/URI").asText()).isEqualTo("hubex:" + pair.recipientId());
    }

    private static String caseIdOf(Object message) throws Exception {
        return jsonMapper.readTree((String) message)
                .at("/content/0/jsonContent/embeddedJsonContent/message")
                .findValue("caseId").asText();
    }
}
