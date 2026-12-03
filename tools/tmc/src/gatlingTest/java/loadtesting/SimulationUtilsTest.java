package loadtesting;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hubsante.model.Utils;
import loadtesting.clients.ClientPair;
import org.junit.jupiter.api.Test;

import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Stream;

import static loadtesting.Constants.GATLING_EL_SENDER_ID_KEY;
import static loadtesting.Constants.SENDER_ID_ROUTING_KEY;
import static org.assertj.core.api.Assertions.assertThat;

class SimulationUtilsTest {
    private static final ObjectMapper jsonMapper = Utils.getJsonMapper();

    private static final ClientPair SAMU1_TO_NEXSIS = new ClientPair("fr.health.test.samu1-v3", "fr.fire.nexsis.sdisZ");
    private static final ClientPair SAMU2_TO_NEXSIS = new ClientPair("fr.health.test.samu2-v3", "fr.fire.nexsis.sdisZ");

    @Test
    void senderIdRoutingKeyTargetsSenderIdFeederKey() {
        assertThat(SENDER_ID_ROUTING_KEY).isEqualTo("#{" + GATLING_EL_SENDER_ID_KEY + "}");
    }

    @Test
    void singleMessageFeederUsesSuppliedPairForEachMessageAndKeepsTheFixtureCaseId() throws Exception {
        String rsEda = SimulationUtils.loadSampleFile("rs-eda.json");
        String fixtureCaseId = jsonMapper.readTree(rsEda).findValue("caseId").asText();
        Iterator<Map<String, Object>> feeder = SimulationUtils.generateFlowFeeder(
                List.of(rsEda), alternating(SAMU1_TO_NEXSIS, SAMU2_TO_NEXSIS));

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
                alternating(SAMU1_TO_NEXSIS, SAMU2_TO_NEXSIS));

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
        ClientPair nexsisToSamu = new ClientPair("fr.fire.nexsis.sdisZ", "fr.health.test.samu1-v3");
        Iterator<Map<String, Object>> feeder = SimulationUtils.generateFlowFeeder(
                List.of(rcRi, rcRi), () -> nexsisToSamu);

        String first = caseIdOf(feeder.next().get(SimulationUtils.messageKey(0)));
        String second = caseIdOf(feeder.next().get(SimulationUtils.messageKey(0)));

        assertThat(first).isNotEqualTo(second);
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
