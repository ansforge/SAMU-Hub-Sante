package loadtesting.scenarios;

import loadtesting.MessageFormat;
import loadtesting.clients.ClientConfigurationException;
import loadtesting.clients.ClientPair;
import loadtesting.clients.ClientPool;
import loadtesting.clients.ClientPropertiesRegistry;
import loadtesting.profile.LoadProfile;
import loadtesting.profile.LoadProfileException;
import loadtesting.scenarios.LoadPlan.PlannedFlow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

class LoadPlanTest {
    private static final String SAMU1_V3 = "fr.health.test.samu1-v3";
    private static final String SAMU2_V3 = "fr.health.test.samu2-v3";
    private static final String SAMU1_V1 = "fr.health.test.samu1-v1";
    private static final String SAMU2_V1 = "fr.health.test.samu2-v1";
    private static final String SAMU_DIRECT_CISU = "fr.health.test.samu-direct-cisu-v3";
    private static final String SAMU_HYBRID = "fr.health.test.samu-hybrid-v3";
    private static final String NEXSIS = "fr.fire.nexsis.sdisZ";
    private static final String SMUR1 = "fr.health.test.smur1";
    private static final String SMUR2 = "fr.health.test.smur2";
    private static final String CAP = "fr.health.test.si-cap";
    private static final String PORTAIL = "fr.health.test.si-samu";
    private static final String CNR114 = "fr.health.test.cnr114";
    private static final String SAS = "fr.health.test.ptfsas";

    private static final Circulation DIRECT = circulation("15-15-direct-v3");
    private static final Circulation TRANSCODE = circulation("18-15-transcode");
    private static final List<Circulation> CIRCULATIONS = List.of(DIRECT, TRANSCODE);

    @TempDir
    Path tempDir;

    @Test
    void plansEveryFlowOfEveryCirculationWhenNothingIsSelected() throws IOException {
        LoadProfile profile = profile("""
                circulations:
                  15-15-direct-v3:
                    - rate: 5
                      messages: [rs-eda.json]
                    - rate: 42
                      messages: [rs-ri.json]
                  18-15-transcode:
                    - rate: 5.67
                      messages: [rc-ri.json, rc-ri.json, rc-ri.json]
                """);

        List<PlannedFlow> plan = LoadPlan.plan(CIRCULATIONS, Set.of(), profile);

        assertThat(plan)
                .extracting(planned -> planned.circulation().key(), PlannedFlow::index, PlannedFlow::usersPerSecond)
                .containsExactly(
                        tuple("15-15-direct-v3", 1, 5.0),
                        tuple("15-15-direct-v3", 2, 42.0),
                        tuple("18-15-transcode", 1, 5.67));
        assertThat(plan.get(2).flow().messages()).containsExactly("rc-ri.json", "rc-ri.json", "rc-ri.json");
    }

    @Test
    void plansOnlySelectedCirculationsAndIgnoresTheOthersInTheProfile() throws IOException {
        LoadProfile profile = profile("""
                circulations:
                  18-15-transcode:
                    - rate: 17
                      messages: [rc-ri.json]
                  15-99-unknown:
                    - rate: 1
                      messages: [rs-eda.json]
                """);

        List<PlannedFlow> plan = LoadPlan.plan(CIRCULATIONS, Set.of("18-15-transcode"), profile);

        assertThat(plan).extracting(planned -> planned.circulation().key()).containsExactly("18-15-transcode");
    }

    @Test
    void skipsFlowsWithZeroRateButKeepsTheirPosition() throws IOException {
        LoadProfile profile = profile("""
                circulations:
                  15-15-direct-v3:
                    - rate: 0
                      messages: [rs-eda.json]
                    - rate: 42
                      messages: [rs-ri.json]
                """);

        List<PlannedFlow> plan = LoadPlan.plan(CIRCULATIONS, Set.of("15-15-direct-v3"), profile);

        assertThat(plan).extracting(PlannedFlow::index).containsExactly(2);
    }

    @Test
    void stopsWhenASelectedCirculationIsMissingFromTheProfile() throws IOException {
        LoadProfile profile = profile("""
                circulations:
                  15-15-direct-v3:
                    - rate: 5
                      messages: [rs-eda.json]
                """);

        assertThatThrownBy(() -> LoadPlan.plan(CIRCULATIONS, Set.of(), profile))
                .isInstanceOf(LoadProfileException.class)
                .hasMessageContaining("18-15-transcode");
    }

    @Test
    void stopsWhenASampleOfAPlannedFlowIsMissing() throws IOException {
        LoadProfile profile = profile("""
                circulations:
                  18-15-transcode:
                    - rate: 5.67
                      messages: [rc-ri.json, rc-ri-absent.json]
                """);

        assertThatThrownBy(() -> LoadPlan.plan(CIRCULATIONS, Set.of("18-15-transcode"), profile))
                .isInstanceOf(LoadProfileException.class)
                .hasMessageContaining("18-15-transcode")
                .hasMessageContaining("rc-ri-absent.json");
    }

    @Test
    void stopsWhenASampleOfAnXmlFlowCannotBeConverted() throws IOException {
        LoadProfile profile = profile("""
                circulations:
                  18-15-transcode:
                    - rate: 5.67
                      messages: [rc-ri.json, invalid.json]
                """);

        assertThatThrownBy(() -> LoadPlan.plan(LoadPlan.CIRCULATIONS, Set.of("18-15-transcode"), profile))
                .isInstanceOf(LoadProfileException.class)
                .hasMessageContaining("18-15-transcode")
                .hasMessageContaining("invalid.json")
                .hasMessageContaining("XML");
    }

    @Test
    void acceptsAnInvalidSampleInAJsonFlow() throws IOException {
        LoadProfile profile = profile("""
                circulations:
                  15-15-direct-v3:
                    - rate: 5
                      messages: [invalid.json]
                """);

        assertThat(LoadPlan.plan(LoadPlan.CIRCULATIONS, Set.of("15-15-direct-v3"), profile)).hasSize(1);
    }

    @Test
    void unknownSelectedKeyFailsAndListsAvailableOnes() throws IOException {
        LoadProfile profile = profile("""
                circulations:
                  15-15-direct-v3:
                    - rate: 5
                      messages: [rs-eda.json]
                """);

        assertThatThrownBy(() -> LoadPlan.plan(CIRCULATIONS, Set.of("15-gps", "15-15-direct-v3"), profile))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("15-gps")
                .hasMessageContaining("15-15-direct-v3")
                .hasMessageContaining("18-15-transcode");
    }

    @Test
    void nothingToInjectFails() throws IOException {
        LoadProfile profile = profile("""
                circulations:
                  18-15-transcode:
                    - rate: 0
                      messages: [rc-ri.json]
                """);

        assertThatThrownBy(() -> LoadPlan.plan(CIRCULATIONS, Set.of("18-15-transcode"), profile))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void longestChainCountsTheMessagesOfThePlannedFlows() throws IOException {
        LoadProfile profile = profile("""
                circulations:
                  15-15-direct-v3:
                    - rate: 5
                      messages: [rs-eda.json]
                  18-15-transcode:
                    - rate: 5.67
                      messages: [rc-ri.json, rc-ri.json, rc-ri.json]
                """);

        assertThat(LoadPlan.longestChain(LoadPlan.plan(CIRCULATIONS, Set.of(), profile))).isEqualTo(3);
        assertThat(LoadPlan.longestChain(LoadPlan.plan(CIRCULATIONS, Set.of("15-15-direct-v3"), profile))).isEqualTo(1);
    }

    static Stream<Arguments> circulations() {
        Set<String> samuV3 = Set.of(SAMU1_V3, SAMU2_V3, SAMU_HYBRID);
        Set<String> transcodingCisu = Set.of(SAMU1_V3, SAMU2_V3);
        Set<String> samuV1 = Set.of(SAMU1_V1, SAMU2_V1);
        return Stream.of(
                Arguments.of("15-smur", "15-smur_v1.7", Set.of(SAMU1_V3, SAMU2_V3), Set.of(SMUR1, SMUR2)),
                Arguments.of("smur-15", "15-smur_v1.7", Set.of(SMUR1, SMUR2), Set.of(SAMU1_V3, SAMU2_V3)),
                Arguments.of("15-15-direct-v3", "15-15_v2.1", samuV3, samuV3),
                Arguments.of("15-15-direct-v1", "15-15_v1.5", samuV1, samuV1),
                Arguments.of("15-15-conversion-v1-v3", "15-15_v1.5", samuV1, samuV3),
                Arguments.of("15-15-conversion-v3-v1", "15-15_v2.1", samuV3, samuV1),
                Arguments.of("15-18-direct", "15-nexsis_v1.9", Set.of(SAMU_DIRECT_CISU, SAMU_HYBRID), Set.of(NEXSIS)),
                Arguments.of("18-15-direct", "15-nexsis_vactive", Set.of(NEXSIS), Set.of(SAMU_DIRECT_CISU, SAMU_HYBRID)),
                Arguments.of("15-18-transcode", "15-15_v2.1", transcodingCisu, Set.of(NEXSIS)),
                Arguments.of("18-15-transcode", "15-nexsis_vactive", Set.of(NEXSIS), transcodingCisu),
                Arguments.of("15-cap-v3", "15-15_v2.1", samuV3, Set.of(CAP)),
                Arguments.of("cap-15-v3", "15-15_v2.1", Set.of(CAP), samuV3),
                Arguments.of("15-cap-v1", "15-15_v1.5", samuV1, Set.of(CAP)),
                Arguments.of("cap-15-v1", "15-15_v2.1", Set.of(CAP), samuV1),
                Arguments.of("portail-15-v3", "15-15_v2.1", Set.of(PORTAIL), samuV3),
                Arguments.of("portail-15-v1", "15-15_v2.1", Set.of(PORTAIL), samuV1),
                Arguments.of("15-cnr114-v3", "15-15_v2.1", samuV3, Set.of(CNR114)),
                Arguments.of("cnr114-15-v3", "15-15_v2.1", Set.of(CNR114), samuV3),
                Arguments.of("sas-15-v3", "15-sas_v1.0", Set.of(SAS), Set.of(SAMU1_V3, SAMU2_V3)));
    }

    @Test
    void declaresEveryCirculationOnce() {
        assertThat(LoadPlan.CIRCULATIONS).extracting(Circulation::key).containsExactlyInAnyOrder(
                circulations().map(arguments -> (String) arguments.get()[0]).toArray(String[]::new));
    }

    @ParameterizedTest
    @MethodSource("circulations")
    void circulationPublishesOnTheSenderVhost(String key, String vhost) {
        assertThat(declared(key).vhost()).isEqualTo(vhost);
    }

    @Test
    void onlyCirculationsFrom18To15PublishXml() {
        assertThat(LoadPlan.CIRCULATIONS)
                .filteredOn(circulation -> circulation.format() == MessageFormat.XML)
                .extracting(Circulation::key)
                .containsExactlyInAnyOrder("18-15-direct", "18-15-transcode");
    }

    @ParameterizedTest
    @MethodSource("circulations")
    void onlyCirculationsFrom18To15PublishWithTheFireRoutingKey(String key) {
        String expected = Set.of("18-15-direct", "18-15-transcode").contains(key) ? "fr.fire.sga" : "#{senderId}";

        assertThat(declared(key).routingKey()).isEqualTo(expected);
    }

    @ParameterizedTest
    @MethodSource("circulations")
    void pickerDrawsFromCirculationConstraints(String key, String vhost, Set<String> senders,
                                                Set<String> recipients) throws Exception {
        ClientPropertiesRegistry registry = ClientPropertiesRegistry.load(
                Path.of(getClass().getClassLoader().getResource("clients/clients-scenarios.yaml").toURI()));

        List<ClientPair> pairs = declared(key).clientPairPicker(registry).pairs();

        assertThat(pairs.stream().map(ClientPair::senderId).collect(Collectors.toSet())).isEqualTo(senders);
        assertThat(pairs.stream().map(ClientPair::recipientId).collect(Collectors.toSet())).isEqualTo(recipients);
    }

    @ParameterizedTest
    @MethodSource("circulations")
    void pickerFailsBeforeInjectionWithoutAvailablePair(String key) throws Exception {
        ClientPropertiesRegistry registry = ClientPropertiesRegistry.load(Files.writeString(tempDir.resolve("clients.yaml"), """
                clients:
                  - client_id: fr.fire.nexsis.sdisZ
                    perimeters:
                      - name: 15-nexsis
                        versions: ["active"]
                """));

        assertThatThrownBy(() -> declared(key).clientPairPicker(registry))
                .isInstanceOf(ClientConfigurationException.class)
                .hasMessageContaining("No sender/recipient pair available for circulation " + key);
    }

    private static Circulation declared(String key) {
        return LoadPlan.CIRCULATIONS.stream().filter(circulation -> circulation.key().equals(key)).findFirst().orElseThrow();
    }

    private static Circulation circulation(String key) {
        return new Circulation(key, "vhost", registry -> ClientPool.of("a"), registry -> ClientPool.of("b"));
    }

    private LoadProfile profile(String content) throws IOException {
        return LoadProfile.load(Files.writeString(tempDir.resolve("load-profile.yaml"), content));
    }
}
