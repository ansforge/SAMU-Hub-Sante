package loadtesting.clients;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ClientPropertiesRegistryTest {

    @TempDir
    Path tempDir;

    @Test
    void loadsClientIdsAndPerimeters() throws Exception {
        ClientPropertiesRegistry registry = ClientPropertiesRegistry.load(resource("clients/clients.yaml"));

        assertThat(registry.all()).containsExactly(
                new ClientProperties("fr.health.test.samu1-v3", List.of(
                        new PerimeterDefinition("15-15", List.of("2.1")),
                        new PerimeterDefinition("15-gps", List.of("1.3")))),
                new ClientProperties("fr.fire.nexsis.sdisZ", List.of(
                        new PerimeterDefinition("15-nexsis", List.of("active")))));
        assertThat(registry.get("fr.fire.nexsis.sdisZ").perimeters())
                .containsExactly(new PerimeterDefinition("15-nexsis", List.of("active")));
    }

    @Test
    void unknownClientIsNull() throws Exception {
        ClientPropertiesRegistry registry = ClientPropertiesRegistry.load(resource("clients/clients.yaml"));

        assertThat(registry.get("fr.health.unknown")).isNull();
    }

    @Test
    void missingFileFails() {
        Path missing = tempDir.resolve("absent.yaml");

        assertThatThrownBy(() -> ClientPropertiesRegistry.load(missing))
                .isInstanceOf(ClientConfigurationException.class)
                .hasMessageContaining(missing.toString());
    }

    @Test
    void invalidYamlFails() throws IOException {
        Path file = write("clients: [\n  - client_id: a\n");

        assertThatThrownBy(() -> ClientPropertiesRegistry.load(file))
                .isInstanceOf(ClientConfigurationException.class)
                .hasMessageContaining(file.toString());
    }

    @Test
    void emptyFileFails() throws IOException {
        Path file = write("");

        assertThatThrownBy(() -> ClientPropertiesRegistry.load(file))
                .isInstanceOf(ClientConfigurationException.class)
                .hasMessageContaining(file.toString());
    }

    @Test
    void missingClientsBlockFails() throws IOException {
        Path file = write("other: value\n");

        assertThatThrownBy(() -> ClientPropertiesRegistry.load(file))
                .isInstanceOf(ClientConfigurationException.class)
                .hasMessageContaining("Missing 'clients' block")
                .hasMessageContaining(file.toString());
    }

    @Test
    void nullClientsBlockFails() throws IOException {
        Path file = write("clients:\n");

        assertThatThrownBy(() -> ClientPropertiesRegistry.load(file))
                .isInstanceOf(ClientConfigurationException.class)
                .hasMessageContaining("Missing 'clients' block")
                .hasMessageContaining(file.toString());
    }

    @Test
    void clientsBlockThatIsNotAListFails() throws IOException {
        Path file = write("clients: fr.health.test.samu1-v3\n");

        assertThatThrownBy(() -> ClientPropertiesRegistry.load(file))
                .isInstanceOf(ClientConfigurationException.class)
                .hasMessageContaining(file.toString());
    }

    @Test
    void blankClientIdFails() throws IOException {
        Path file = write("""
                clients:
                  - client_id: '  '
                    perimeters:
                      - name: 15-15
                        versions: ["2.1"]
                """);

        assertThatThrownBy(() -> ClientPropertiesRegistry.load(file))
                .isInstanceOf(ClientConfigurationException.class)
                .hasMessageContaining("ClientId is missing in configuration");
    }

    @Test
    void invalidClientsAreAllReportedPerClient() throws IOException {
        Path file = write("""
                clients:
                  - client_name: no-id
                    perimeters:
                      - name: 15-15
                        versions: ["2.1"]
                  - client_id: fr.health.test.no-perimeter
                  - client_id: fr.health.test.bad-perimeters
                    perimeters:
                      - versions: ["2.1"]
                      - name: 15-gps
                """);

        assertThatThrownBy(() -> ClientPropertiesRegistry.load(file))
                .isInstanceOf(ClientConfigurationException.class)
                .hasMessageContaining("Invalid clients configuration in " + file)
                .hasMessageContaining("Client: null\n  - ClientId is missing in configuration")
                .hasMessageContaining("Client: fr.health.test.no-perimeter\n  - At least one perimeter must be configured")
                .hasMessageContaining("Client: fr.health.test.bad-perimeters\n"
                        + "  - Perimeter name must not be blank\n"
                        + "  - Perimeter versions must not be empty");
    }

    @Test
    void emptyClientOrPerimeterEntriesFail() throws IOException {
        Path file = write("""
                clients:
                  -
                  - client_id: fr.health.test.samu1-v3
                    perimeters:
                      -
                """);

        assertThatThrownBy(() -> ClientPropertiesRegistry.load(file))
                .isInstanceOf(ClientConfigurationException.class)
                .hasMessageContaining("Invalid clients configuration in " + file)
                .hasMessageContaining("Client: null\n  - Client entry is empty")
                .hasMessageContaining("Client: fr.health.test.samu1-v3\n  - Perimeter entry is empty");
    }

    @Test
    void duplicateClientIdFails() throws IOException {
        Path file = write("""
                clients:
                  - client_id: fr.health.test.samu1-v3
                    perimeters:
                      - name: 15-15
                        versions: ["2.1"]
                  - client_id: fr.health.test.samu1-v3
                    perimeters:
                      - name: 15-gps
                        versions: ["1.3"]
                """);

        assertThatThrownBy(() -> ClientPropertiesRegistry.load(file))
                .isInstanceOf(ClientConfigurationException.class)
                .hasMessageContaining("Client: fr.health.test.samu1-v3\n  - ClientId is duplicated in configuration");
    }

    @Test
    void healthTestClientsKeepsTestClientsWithRequiredPerimeterVersion() throws Exception {
        assertThat(pools().getClientsByPerimeterVersion(new PerimeterVersion("15-15", "2.1")).clientIds())
                .containsExactly("fr.health.test.samu1-v3", "fr.health.test.samu-multi");
    }

    @Test
    void healthTestClientsIsEmptyWhenNoClientMatches() throws Exception {
        assertThat(pools().getClientsByPerimeterVersion(new PerimeterVersion("15-unknown", "1.0")).clientIds()).isEmpty();
    }

    @Test
    void getClientsByPerimeterVersionDropsClientsHavingAnExcludedPerimeterVersion() throws Exception {
        assertThat(pools().getClientsByPerimeterVersion(
                new PerimeterVersion("15-15", "2.1"), new PerimeterVersion("15-nexsis", "1.9")).clientIds())
                .containsExactly("fr.health.test.samu1-v3");
    }

    @Test
    void getClientsByPerimeterVersionAppliesEveryExclusion() throws Exception {
        assertThat(pools().getClientsByPerimeterVersion(
                new PerimeterVersion("15-15", "1.5"),
                new PerimeterVersion("15-15", "2.1"),
                new PerimeterVersion("15-nexsis", "1.9")).clientIds())
                .containsExactly("fr.health.test.samu1-v1");
    }

    @Test
    void getSmurClientsKeepsSmurClientsWithoutSamuPerimeter() throws Exception {
        assertThat(pools().getSmurClients().clientIds()).containsExactly("fr.health.test.smur1");
    }

    @Test
    void getSamuSmurClientsKeepsSamuClientsAlsoOnTheSmurPerimeter() throws Exception {
        assertThat(pools().getSamuSmurClients().clientIds()).containsExactly("fr.health.test.samu1-v3");
    }

    @Test
    void getSamuSasClientsKeepsSamuClientsAlsoOnTheSasPerimeter() throws Exception {
        assertThat(pools().getSamuSasClients().clientIds()).containsExactly("fr.health.test.samu1-v3");
    }

    @Test
    void getClientsByPerimeterVersionsRequiresEveryPerimeterVersion() throws Exception {
        assertThat(pools().getClientsByPerimeterVersions(
                List.of(new PerimeterVersion("15-15", "2.1"), new PerimeterVersion("15-nexsis", "1.9")), List.of()).clientIds())
                .containsExactly("fr.health.test.samu-multi");
    }

    @Test
    void poolDescriptionNamesEveryRequiredPerimeterVersion() throws Exception {
        assertThat(pools().getClientsByPerimeterVersions(
                List.of(new PerimeterVersion("15-15", "2.1"), new PerimeterVersion("15-smur", "1.7")),
                List.of(new PerimeterVersion("15-nexsis", "1.9"))).description())
                .isEqualTo("fr.health.test.* with 15-15_v2.1 with 15-smur_v1.7 without 15-nexsis_v1.9");
    }

    @Test
    void getSamuV3Clients() throws Exception {
        assertThat(pools().getSamuV3Clients().clientIds())
                .containsExactly("fr.health.test.samu1-v3", "fr.health.test.samu-multi");
    }

    @Test
    void getDirectCisuClients() throws Exception {
        assertThat(pools().getDirectCisuClients().clientIds()).containsExactly("fr.health.test.samu-multi");
    }

    @Test
    void getTranscodingCisuClientsExcludesDirectCisuClients() throws Exception {
        assertThat(pools().getTranscodingCisuClients().clientIds()).containsExactly("fr.health.test.samu1-v3");
    }

    @Test
    void getSamuV1Clients() throws Exception {
        assertThat(pools().getSamuV1Clients().clientIds())
                .containsExactly("fr.health.test.samu1-v1", "fr.health.test.samu-multi");
    }

    @Test
    void poolDescriptionNamesRequiredPerimeterVersion() throws Exception {
        assertThat(pools().getClientsByPerimeterVersion(new PerimeterVersion("15-gps", "1.3")).description())
                .isEqualTo("fr.health.test.* with 15-gps_v1.3");
    }

    @Test
    void poolDescriptionNamesEveryExcludedPerimeterVersion() throws Exception {
        assertThat(pools().getClientsByPerimeterVersion(
                new PerimeterVersion("15-15", "1.5"),
                new PerimeterVersion("15-15", "2.1"),
                new PerimeterVersion("15-nexsis", "1.9")).description())
                .isEqualTo("fr.health.test.* with 15-15_v1.5 without 15-15_v2.1 without 15-nexsis_v1.9");
    }

    @Test
    void configurationPathDefaultsToLocalFile() {
        assertThat(ClientPropertiesRegistry.configurationPath(null)).isEqualTo(Path.of("config/clients.yaml"));
        assertThat(ClientPropertiesRegistry.configurationPath(" ")).isEqualTo(Path.of("config/clients.yaml"));
    }

    @Test
    void configurationPathUsesProvidedValue() {
        assertThat(ClientPropertiesRegistry.configurationPath("/tmp/clients.yaml"))
                .isEqualTo(Path.of("/tmp/clients.yaml"));
    }

    private ClientPropertiesRegistry pools() throws URISyntaxException {
        return ClientPropertiesRegistry.load(resource("clients/clients-pools.yaml"));
    }

    private Path resource(String name) throws URISyntaxException {
        return Path.of(getClass().getClassLoader().getResource(name).toURI());
    }

    private Path write(String content) throws IOException {
        return Files.writeString(tempDir.resolve("clients.yaml"), content);
    }
}
