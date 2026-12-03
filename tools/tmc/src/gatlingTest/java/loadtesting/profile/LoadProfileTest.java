package loadtesting.profile;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LoadProfileTest {

    @TempDir
    Path tempDir;

    @Test
    void loadsRatesPerCirculationAndType() throws IOException {
        LoadProfile profile = LoadProfile.load(write(circulationsWith("5", "42", "17")));

        assertThat(profile.rate("15-15-direct-v3", "CreateCaseHealthWrapper")).isEqualTo(5.0);
        assertThat(profile.rate("15-15-direct-v3", "CreateCaseHealthUpdateWrapper")).isEqualTo(42.0);
        assertThat(profile.rate("18-15-transcode", "ResourcesInfoCisuWrapper")).isEqualTo(17.0);
    }

    @Test
    void acceptsFractionalRates() throws IOException {
        LoadProfile profile = LoadProfile.load(write(circulationsWith("0.5", "5", "17")));

        assertThat(profile.rate("15-15-direct-v3", "CreateCaseHealthWrapper")).isEqualTo(0.5);
    }

    @Test
    void zeroRateIsKeptToDisableTheFlow() throws IOException {
        LoadProfile profile = LoadProfile.load(write(circulationsWith("0", "5", "17")));

        assertThat(profile.rate("15-15-direct-v3", "CreateCaseHealthWrapper")).isZero();
    }

    @Test
    void missingCirculationLookupFails() throws IOException {
        Path file = write(circulationsWith("5", "42", "17"));
        LoadProfile profile = LoadProfile.load(file);

        assertThatThrownBy(() -> profile.rate("15-smur", "CreateCaseHealthWrapper"))
                .isInstanceOf(LoadProfileException.class)
                .hasMessageContaining("15-smur")
                .hasMessageContaining(file.toString());
    }

    @Test
    void missingTypeLookupFails() throws IOException {
        Path file = write(circulationsWith("5", "42", "17"));
        LoadProfile profile = LoadProfile.load(file);

        assertThatThrownBy(() -> profile.rate("18-15-transcode", "CreateCaseWrapper"))
                .isInstanceOf(LoadProfileException.class)
                .hasMessageContaining("18-15-transcode")
                .hasMessageContaining("CreateCaseWrapper")
                .hasMessageContaining(file.toString());
    }

    @Test
    void negativeRateFails() throws IOException {
        Path file = write(circulationsWith("-1", "42", "17"));

        assertThatThrownBy(() -> LoadProfile.load(file))
                .isInstanceOf(LoadProfileException.class)
                .hasMessageContaining("15-15-direct-v3")
                .hasMessageContaining("CreateCaseHealthWrapper");
    }

    @Test
    void nonNumericRateFails() throws IOException {
        Path file = write(circulationsWith("\"fast\"", "42", "17"));

        assertThatThrownBy(() -> LoadProfile.load(file))
                .isInstanceOf(LoadProfileException.class)
                .hasMessageContaining("15-15-direct-v3")
                .hasMessageContaining("CreateCaseHealthWrapper");
    }

    @Test
    void numericStringRateFails() throws IOException {
        Path file = write(circulationsWith("\"5\"", "42", "17"));

        assertThatThrownBy(() -> LoadProfile.load(file))
                .isInstanceOf(LoadProfileException.class)
                .hasMessageContaining("15-15-direct-v3")
                .hasMessageContaining("CreateCaseHealthWrapper");
    }

    @Test
    void emptyRateFails() throws IOException {
        Path file = write(circulationsWith("", "42", "17"));

        assertThatThrownBy(() -> LoadProfile.load(file))
                .isInstanceOf(LoadProfileException.class)
                .hasMessageContaining("15-15-direct-v3")
                .hasMessageContaining("CreateCaseHealthWrapper");
    }

    @Test
    void reportsEveryInvalidRateAtOnce() throws IOException {
        Path file = write(circulationsWith("-1", "42", "-2"));

        assertThatThrownBy(() -> LoadProfile.load(file))
                .isInstanceOf(LoadProfileException.class)
                .hasMessageContaining("CreateCaseHealthWrapper")
                .hasMessageContaining("ResourcesInfoCisuWrapper");
    }

    @Test
    void emptyCirculationFails() throws IOException {
        Path file = write("""
                circulations:
                  15-15-direct-v3:
                """);

        assertThatThrownBy(() -> LoadProfile.load(file))
                .isInstanceOf(LoadProfileException.class)
                .hasMessageContaining("15-15-direct-v3");
    }

    @Test
    void circulationThatIsNotAMapFails() throws IOException {
        Path file = write("""
                circulations:
                  15-15-direct-v3: 5
                """);

        assertThatThrownBy(() -> LoadProfile.load(file))
                .isInstanceOf(LoadProfileException.class)
                .hasMessageContaining("15-15-direct-v3");
    }

    @Test
    void missingCirculationsBlockFails() throws IOException {
        Path file = write("circulations:\n");

        assertThatThrownBy(() -> LoadProfile.load(file))
                .isInstanceOf(LoadProfileException.class)
                .hasMessageContaining("circulations")
                .hasMessageContaining(file.toString());
    }

    @Test
    void unknownRootPropertyFails() throws IOException {
        Path file = write("circulation:\n  15-15-direct-v3:\n    CreateCaseHealthWrapper: 5\n");

        assertThatThrownBy(() -> LoadProfile.load(file))
                .isInstanceOf(LoadProfileException.class)
                .hasMessageContaining("circulation")
                .hasMessageContaining(file.toString());
    }

    @Test
    void emptyFileFails() throws IOException {
        Path file = write("");

        assertThatThrownBy(() -> LoadProfile.load(file))
                .isInstanceOf(LoadProfileException.class)
                .hasMessageContaining(file.toString());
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
        Path file = write("circulations: [\n  - a\n");

        assertThatThrownBy(() -> LoadProfile.load(file))
                .isInstanceOf(LoadProfileException.class)
                .hasMessageContaining(file.toString());
    }

    @Test
    void duplicatedTypeFails() throws IOException {
        Path file = write(circulationsWith("5", "42", "17").replace(
                "    ResourcesInfoCisuWrapper: 17\n",
                "    ResourcesInfoCisuWrapper: 17\n    ResourcesInfoCisuWrapper: 3\n"));

        assertThatThrownBy(() -> LoadProfile.load(file))
                .isInstanceOf(LoadProfileException.class)
                .hasMessageContaining(file.toString());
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

    private static String circulationsWith(String eda, String maj, String rcRi) {
        return """
                circulations:
                  15-15-direct-v3:
                    CreateCaseHealthWrapper: %s
                    CreateCaseHealthUpdateWrapper: %s
                  18-15-transcode:
                    ResourcesInfoCisuWrapper: %s
                """.formatted(eda, maj, rcRi);
    }

    private Path write(String content) throws IOException {
        Path file = tempDir.resolve("load-profile.yaml");
        Files.writeString(file, content);
        return file;
    }
}
