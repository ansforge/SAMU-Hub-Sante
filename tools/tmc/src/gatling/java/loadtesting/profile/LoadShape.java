package loadtesting.profile;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.stream.Collectors;

public record LoadShape(Mode mode, int stepSeconds, double factor) {
    public static final String MODE_PROPERTY = "tmc.load.mode";
    public static final String STEP_PROPERTY = "tmc.load.step";
    public static final String FACTOR_PROPERTY = "tmc.load.factor";

    public static final int DEFAULT_STEP_SECONDS = 120;
    public static final double DEFAULT_FACTOR = 1.01;

    public enum Mode { CONSTANT, INCREMENTAL }

    public record Level(double usersPerSecond, int seconds) {}

    public static LoadShape from(Function<String, String> properties) {
        Mode mode = parseMode(properties.apply(MODE_PROPERTY));
        if (mode == Mode.CONSTANT) {
            return new LoadShape(mode, DEFAULT_STEP_SECONDS, DEFAULT_FACTOR);
        }
        return new LoadShape(mode,
                parseStep(properties.apply(STEP_PROPERTY)),
                parseFactor(properties.apply(FACTOR_PROPERTY)));
    }

    public List<Level> levels(double rate, int durationSeconds) {
        if (mode == Mode.CONSTANT || stepSeconds >= durationSeconds) {
            return List.of(new Level(rate, durationSeconds));
        }
        List<Level> levels = new ArrayList<>();
        double levelRate = rate;
        for (int elapsed = 0; elapsed < durationSeconds; elapsed += stepSeconds) {
            levels.add(new Level(levelRate, Math.min(stepSeconds, durationSeconds - elapsed)));
            levelRate *= factor;
        }
        return levels;
    }

    private static Mode parseMode(String value) {
        if (value == null) {
            return Mode.CONSTANT;
        }
        try {
            return Mode.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            String available = Arrays.stream(Mode.values())
                    .map(m -> m.name().toLowerCase(Locale.ROOT))
                    .collect(Collectors.joining(", "));
            throw new IllegalArgumentException(String.format(
                    "Invalid %s '%s': expected one of %s", MODE_PROPERTY, value, available), e);
        }
    }

    private static int parseStep(String value) {
        if (value == null) {
            return DEFAULT_STEP_SECONDS;
        }
        try {
            int step = Integer.parseInt(value.trim());
            if (step > 0) {
                return step;
            }
        } catch (NumberFormatException ignored) {
        }
        throw new IllegalArgumentException(String.format(
                "Invalid %s '%s': expected a whole number of seconds > 0", STEP_PROPERTY, value));
    }

    private static double parseFactor(String value) {
        if (value == null) {
            return DEFAULT_FACTOR;
        }
        try {
            double factor = Double.parseDouble(value.trim());
            if (Double.isFinite(factor) && factor > 1) {
                return factor;
            }
        } catch (NumberFormatException ignored) {
        }
        throw new IllegalArgumentException(String.format(
                "Invalid %s '%s': expected a number > 1", FACTOR_PROPERTY, value));
    }
}
