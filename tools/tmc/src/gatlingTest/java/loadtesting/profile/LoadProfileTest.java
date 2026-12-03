package loadtesting.profile;

import loadtesting.profile.LoadProfile.Flow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LoadProfileTest {

    @TempDir
    Path tempDir;

    @Test
    void loadsFlowsPerCirculation() throws IOException {
        LoadProfile profile = LoadProfile.load(write("""
                circulations:
                  15-15-direct-v3:
                    - rate: 42
                      messages: [rs-eda-maj.json]
                    - rate: 5
                      messages: [rs-eda.json]
                  18-15-transcode:
                    - rate: 5.67
                      messages:
                        - rc-ri-creation.json
                        - rc-ri-maj-1.json
                        - rc-ri-maj-2.json
                """));

        assertThat(profile.flows("15-15-direct-v3")).containsExactly(
                new Flow(42.0, List.of("rs-eda-maj.json")),
                new Flow(5.0, List.of("rs-eda.json")));
        assertThat(profile.flows("18-15-transcode")).containsExactly(
                new Flow(5.67, List.of("rc-ri-creation.json", "rc-ri-maj-1.json", "rc-ri-maj-2.json")));
    }

    @Test
    void zeroRateIsKeptToDisableTheFlow() throws IOException {
        LoadProfile profile = LoadProfile.load(write(flowWith("0", "[rs-eda.json]")));

        assertThat(profile.flows("15-15-direct-v3")).containsExactly(new Flow(0.0, List.of("rs-eda.json")));
    }

    @Test
    void missingCirculationLookupFails() throws IOException {
        Path file = write(flowWith("5", "[rs-eda.json]"));
        LoadProfile profile = LoadProfile.load(file);

        assertThatThrownBy(() -> profile.flows("15-smur"))
                .isInstanceOf(LoadProfileException.class)
                .hasMessageContaining("15-smur")
                .hasMessageContaining(file.toString());
    }

    @Test
    void negativeRateFails() throws IOException {
        assertInvalid(flowWith("-1", "[rs-eda.json]"), "15-15-direct-v3", "rate");
    }

    @Test
    void missingRateFails() throws IOException {
        assertInvalid("""
                circulations:
                  15-15-direct-v3:
                    - messages: [rs-eda.json]
                """, "15-15-direct-v3", "rate");
    }

    @Test
    void emptyRateFails() throws IOException {
        assertInvalid(flowWith("", "[rs-eda.json]"), "15-15-direct-v3", "rate");
    }

    @Test
    void nonNumericRateFails() throws IOException {
        assertInvalid(flowWith("\"fast\"", "[rs-eda.json]"), "15-15-direct-v3", "rate");
    }

    @Test
    void numericStringRateFails() throws IOException {
        assertInvalid(flowWith("\"5\"", "[rs-eda.json]"), "15-15-direct-v3", "rate");
    }

    @Test
    void missingMessagesFails() throws IOException {
        assertInvalid("""
                circulations:
                  15-15-direct-v3:
                    - rate: 5
                """, "15-15-direct-v3", "messages");
    }

    @Test
    void emptyMessagesFails() throws IOException {
        assertInvalid(flowWith("5", "[]"), "15-15-direct-v3", "messages");
    }

    @Test
    void blankMessageFails() throws IOException {
        assertInvalid(flowWith("5", "[rs-eda.json, \" \"]"), "15-15-direct-v3", "messages");
    }

    @Test
    void circulationWithoutFlowFails() throws IOException {
        assertInvalid("""
                circulations:
                  15-15-direct-v3:
                """, "15-15-direct-v3");
    }

    @Test
    void circulationWithEmptyFlowListFails() throws IOException {
        assertInvalid("""
                circulations:
                  15-15-direct-v3: []
                """, "15-15-direct-v3");
    }

    @Test
    void unknownFlowPropertyFails() throws IOException {
        assertInvalid("""
                circulations:
                  15-15-direct-v3:
                    - rates: 5
                      messages: [rs-eda.json]
                """, "rates");
    }

    @Test
    void reportsEveryInvalidFlowAtOnce() throws IOException {
        assertInvalid("""
                circulations:
                  15-15-direct-v3:
                    - rate: -1
                      messages: [rs-eda.json]
                  18-15-transcode:
                    - rate: 5
                      messages: []
                """, "15-15-direct-v3", "18-15-transcode");
    }

    @Test
    void missingCirculationsBlockFails() throws IOException {
        assertInvalid("circulations:\n", "circulations");
    }

    @Test
    void unknownRootPropertyFails() throws IOException {
        assertInvalid("circulation:\n  15-15-direct-v3: []\n", "circulation");
    }

    @Test
    void emptyFileFails() throws IOException {
        assertInvalid("");
    }

    @Test
    void missingFileFails() {
        Path missing = tempDir.resolve("absent.yaml");

        assertThatThrownBy(() -> LoadProfile.load(missing))
                .isInstanceOf(LoadProfileException.class)
                .hasMessageContaining(missing.toString());
    }

    @Test
    void invalidYamlFails() throws IOException {
        assertInvalid("circulations: [\n  - a\n");
    }

    @Test
    void duplicatedCirculationFails() throws IOException {
        assertInvalid(flowWith("5", "[rs-eda.json]") + """
                  15-15-direct-v3:
                    - rate: 1
                      messages: [rs-eda.json]
                """);
    }

    @Test
    void configurationPathDefaultsToConfigDirectory() {
        assertThat(LoadProfile.configurationPath(null)).isEqualTo(Path.of("config/load-profile.yaml"));
        assertThat(LoadProfile.configurationPath(" ")).isEqualTo(Path.of("config/load-profile.yaml"));
    }

    @Test
    void configurationPathUsesConfiguredValue() {
        assertThat(LoadProfile.configurationPath("/tmp/profile.yaml")).isEqualTo(Path.of("/tmp/profile.yaml"));
    }

    private void assertInvalid(String content, String... expectedFragments) throws IOException {
        Path file = write(content);

        assertThatThrownBy(() -> LoadProfile.load(file))
                .isInstanceOf(LoadProfileException.class)
                .hasMessageContaining(file.toString())
                .satisfies(error -> {
                    for (String fragment : expectedFragments) {
                        assertThat(error.getMessage()).contains(fragment);
                    }
                });
    }

    private static String flowWith(String rate, String messages) {
        return """
                circulations:
                  15-15-direct-v3:
                    - rate: %s
                      messages: %s
                """.formatted(rate, messages);
    }

    private Path write(String content) throws IOException {
        Path file = tempDir.resolve("load-profile.yaml");
        Files.writeString(file, content);
        return file;
    }
}
