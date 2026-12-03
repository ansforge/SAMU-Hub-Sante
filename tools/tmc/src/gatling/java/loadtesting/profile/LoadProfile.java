package loadtesting.profile;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class LoadProfile {
    public static final Path DEFAULT_PATH = Path.of("config/load-profile.yaml");

    private static final ObjectMapper yamlMapper = JsonMapper.builder(new YAMLFactory())
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .build();

    private record LoadProfileFile(Map<String, Map<String, Double>> circulations) {}

    private final Path source;
    private final Map<String, Map<String, Double>> circulations;

    private LoadProfile(Path source, Map<String, Map<String, Double>> circulations) {
        this.source = source;
        this.circulations = Map.copyOf(circulations);
    }

    public static Path configurationPath(String configuredPath) {
        if (configuredPath == null || configuredPath.isBlank()) {
            return DEFAULT_PATH;
        }
        return Path.of(configuredPath);
    }

    public static LoadProfile load(Path path) {
        LoadProfileFile file;
        try {
            file = yamlMapper.readValue(path.toFile(), LoadProfileFile.class);
        } catch (IOException e) {
            throw new LoadProfileException(
                    String.format("Unable to read load profile %s: %s", path, e.getMessage()), e);
        }

        if (file == null || file.circulations() == null) {
            throw new LoadProfileException(
                    String.format("Missing 'circulations' block in load profile %s", path));
        }

        List<String> errors = new ArrayList<>();
        file.circulations().forEach((circulation, flows) -> {
            if (flows == null) {
                errors.add(String.format("Circulation %s must map each message type to a rate", circulation));
                return;
            }
            flows.forEach((type, rate) -> {
                if (rate == null || rate < 0) {
                    errors.add(String.format("Invalid rate %s for type %s of circulation %s: expected a number >= 0",
                            rate, type, circulation));
                }
            });
        });

        if (!errors.isEmpty()) {
            StringBuilder message = new StringBuilder(String.format("Invalid load profile %s:\n", path));
            errors.forEach(error -> message.append("  - ").append(error).append("\n"));
            throw new LoadProfileException(message.toString());
        }

        return new LoadProfile(path, file.circulations());
    }

    public double rate(String circulation, String type) {
        Map<String, Double> flows = circulations.get(circulation);
        if (flows == null) {
            throw new LoadProfileException(
                    String.format("Circulation %s is missing from load profile %s", circulation, source));
        }
        Double rate = flows.get(type);
        if (rate == null) {
            throw new LoadProfileException(
                    String.format("Type %s of circulation %s is missing from load profile %s", type, circulation, source));
        }
        return rate;
    }
}
