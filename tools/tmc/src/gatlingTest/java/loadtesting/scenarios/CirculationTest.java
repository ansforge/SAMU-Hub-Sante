package loadtesting.scenarios;

import loadtesting.profile.LoadProfile.Flow;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CirculationTest {
    private static final Circulation CIRCULATION = new Circulation("18-15-transcode", "15-nexsis_vactive",
            registry -> null, registry -> null);

    @Test
    void requestIsNamedAfterTheCirculationAndTheSample() {
        assertThat(CIRCULATION.requestName("rc-ri-maj-1.json")).isEqualTo("18-15-transcode / rc-ri-maj-1.json");
    }

    @Test
    void scenarioIsNamedAfterTheFlowPositionAndItsFirstSample() {
        Flow flow = new Flow(5.67, List.of("rc-ri-creation.json", "rc-ri-maj-1.json"));

        assertThat(CIRCULATION.scenarioName(2, flow)).isEqualTo("18-15-transcode / #2 rc-ri-creation.json");
    }
}
