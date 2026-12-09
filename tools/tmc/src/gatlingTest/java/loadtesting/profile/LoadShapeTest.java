package loadtesting.profile;

import loadtesting.profile.LoadShape.Level;
import loadtesting.profile.LoadShape.Mode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LoadShapeTest {

    @Test
    void defaultsToConstantWithASingleLevel() {
        LoadShape shape = LoadShape.from(Map.<String, String>of()::get);

        assertThat(shape.mode()).isEqualTo(Mode.CONSTANT);
        assertThat(shape.levels(10, 300)).containsExactly(new Level(10, 300));
    }

    @Test
    void incrementalDefaultsToTwoMinuteStepsAndOnePercentFactor() {
        LoadShape shape = LoadShape.from(Map.of(LoadShape.MODE_PROPERTY, "incremental")::get);

        assertThat(shape).isEqualTo(new LoadShape(Mode.INCREMENTAL, 120, 1.01));
    }

    @ParameterizedTest
    @ValueSource(strings = {"INCREMENTAL", " Incremental ", "constant", "Constant"})
    void modeIgnoresCaseAndSurroundingSpaces(String mode) {
        LoadShape shape = LoadShape.from(Map.of(LoadShape.MODE_PROPERTY, mode)::get);

        assertThat(shape.mode()).isEqualTo(Mode.valueOf(mode.trim().toUpperCase()));
    }

    @Test
    void stepAndFactorCanBeOverridden() {
        LoadShape shape = LoadShape.from(Map.of(
                LoadShape.MODE_PROPERTY, "incremental",
                LoadShape.STEP_PROPERTY, "60",
                LoadShape.FACTOR_PROPERTY, "1.05")::get);

        assertThat(shape).isEqualTo(new LoadShape(Mode.INCREMENTAL, 60, 1.05));
    }

    @Test
    void incrementalStartsFromProfileRateAndMultipliesEachStep() {
        LoadShape shape = new LoadShape(Mode.INCREMENTAL, 120, 2);

        assertThat(shape.levels(10, 300)).containsExactly(
                new Level(10, 120), new Level(20, 120), new Level(40, 60));
    }

    @Test
    void durationMultipleOfStepHasNoEmptyLevel() {
        LoadShape shape = new LoadShape(Mode.INCREMENTAL, 100, 2);

        assertThat(shape.levels(1, 300)).containsExactly(
                new Level(1, 100), new Level(2, 100), new Level(4, 100));
    }

    @ParameterizedTest
    @ValueSource(ints = {300, 500})
    void stepNotShorterThanDurationGivesASingleLevel(int step) {
        LoadShape shape = new LoadShape(Mode.INCREMENTAL, step, 2);

        assertThat(shape.levels(10, 300)).containsExactly(new Level(10, 300));
    }

    @Test
    void stepAndFactorAreIgnoredInConstantMode() {
        LoadShape shape = LoadShape.from(Map.of(
                LoadShape.STEP_PROPERTY, "abc",
                LoadShape.FACTOR_PROPERTY, "0.5")::get);

        assertThat(shape.mode()).isEqualTo(Mode.CONSTANT);
        assertThat(shape.levels(10, 300)).containsExactly(new Level(10, 300));
    }

    @Test
    void rejectsUnknownMode() {
        assertThatThrownBy(() -> LoadShape.from(Map.of(LoadShape.MODE_PROPERTY, "foo")::get))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(LoadShape.MODE_PROPERTY)
                .hasMessageContaining("foo")
                .hasMessageContaining("constant, incremental");
    }

    @ParameterizedTest
    @CsvSource({
            "tmc.load.step, 0",
            "tmc.load.step, -5",
            "tmc.load.step, 1.5",
            "tmc.load.step, abc",
            "tmc.load.factor, 1",
            "tmc.load.factor, 0.9",
            "tmc.load.factor, abc",
            "tmc.load.factor, NaN",
            "tmc.load.factor, Infinity"
    })
    void rejectsInvalidStepOrFactor(String property, String value) {
        assertThatThrownBy(() -> LoadShape.from(Map.of(
                LoadShape.MODE_PROPERTY, "incremental",
                property, value)::get))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(property)
                .hasMessageContaining(value);
    }
}
