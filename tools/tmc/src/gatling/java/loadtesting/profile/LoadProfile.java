package loadtesting.profile;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class LoadProfile {
    public static final Path DEFAULT_PATH = Path.of("config/load-profile.yaml");

    private static final ObjectMapper yamlMapper = JsonMapper.builder(new YAMLFactory())
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .build();

    public record Flow(double rate, List<String> messages) {
        public Flow {
            messages = List.copyOf(messages);
        }
    }

    private record FlowEntry(Double rate, List<String> messages) {}

    private record LoadProfileFile(Map<String, List<FlowEntry>> circulations) {}

    private final Path source;
    private final Map<String, List<Flow>> circulations;

    private LoadProfile(Path source, Map<String, List<Flow>> circulations) {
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
        Map<String, List<Flow>> circulations = new HashMap<>();
        file.circulations().forEach((circulation, entries) -> {
            if (entries == null || entries.isEmpty()) {
                errors.add(String.format("Circulation %s must list at least one flow", circulation));
                return;
            }
            List<Flow> flows = new ArrayList<>();
            for (int i = 0; i < entries.size(); i++) {
                FlowEntry entry = entries.get(i);
                String flow = String.format("flow #%d of circulation %s", i + 1, circulation);
                if (entry == null) {
                    errors.add(String.format("Empty %s", flow));
                    continue;
                }
                boolean valid = true;
                if (entry.rate() == null || entry.rate() < 0) {
                    errors.add(String.format("Invalid rate %s for %s: expected a number >= 0", entry.rate(), flow));
                    valid = false;
                }
                if (entry.messages() == null || entry.messages().isEmpty()
                        || entry.messages().stream().anyMatch(message -> message == null || message.isBlank())) {
                    errors.add(String.format("Invalid messages %s for %s: expected a non-empty list of sample names",
                            entry.messages(), flow));
                    valid = false;
                }
                if (valid) {
                    flows.add(new Flow(entry.rate(), entry.messages()));
                }
            }
            circulations.put(circulation, flows);
        });

        if (!errors.isEmpty()) {
            StringBuilder message = new StringBuilder(String.format("Invalid load profile %s:\n", path));
            errors.forEach(error -> message.append("  - ").append(error).append("\n"));
            throw new LoadProfileException(message.toString());
        }

        return new LoadProfile(path, circulations);
    }

    public List<Flow> flows(String circulation) {
        List<Flow> flows = circulations.get(circulation);
        if (flows == null) {
            throw new LoadProfileException(
                    String.format("Circulation %s is missing from load profile %s", circulation, source));
        }
        return flows;
    }
}
