package loadtesting.scenarios;

import loadtesting.MessageFormat;
import loadtesting.SimulationUtils;
import loadtesting.clients.ClientPair;
import loadtesting.clients.ClientPool;
import loadtesting.clients.ClientPropertiesRegistry;
import loadtesting.profile.LoadProfile;
import loadtesting.profile.LoadProfile.Flow;
import loadtesting.profile.LoadProfileException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static loadtesting.Constants.*;

public final class LoadPlan {
    private static final Logger log = LoggerFactory.getLogger(LoadPlan.class);

    private static final ClientPair SAMPLE_CHECK_PAIR = new ClientPair("fr.health.test.sender", "fr.health.test.recipient");

    public record PlannedFlow(Circulation circulation, int index, Flow flow) {
        public double usersPerSecond() {
            return flow.rate();
        }

        public String name() {
            return circulation.scenarioName(index, flow);
        }
    }

    public static final List<Circulation> CIRCULATIONS = List.of(
            new Circulation("15-smur", "15-smur_v1.7",
                    ClientPropertiesRegistry::getSamuSmurClients, ClientPropertiesRegistry::getSmurClients),
            new Circulation("smur-15", "15-smur_v1.7",
                    ClientPropertiesRegistry::getSmurClients, ClientPropertiesRegistry::getSamuSmurClients),
            new Circulation("15-15-direct-v3", "15-15_v2.1",
                    ClientPropertiesRegistry::getSamuV3Clients, ClientPropertiesRegistry::getSamuV3Clients),
            new Circulation("15-15-direct-v1", "15-15_v1.5",
                    ClientPropertiesRegistry::getSamuV1Clients, ClientPropertiesRegistry::getSamuV1Clients),
            new Circulation("15-15-conversion-v1-v3", "15-15_v1.5",
                    ClientPropertiesRegistry::getSamuV1Clients, ClientPropertiesRegistry::getSamuV3Clients),
            new Circulation("15-15-conversion-v3-v1", "15-15_v2.1",
                    ClientPropertiesRegistry::getSamuV3Clients, ClientPropertiesRegistry::getSamuV1Clients),
            new Circulation("15-18-direct", "15-nexsis_v1.9",
                    ClientPropertiesRegistry::getDirectCisuClients, registry -> ClientPool.of(NEXSIS_CLIENT_ID)),
            new Circulation("18-15-direct", "15-nexsis_vactive",
                    registry -> ClientPool.of(NEXSIS_CLIENT_ID), ClientPropertiesRegistry::getDirectCisuClients,
                    MessageFormat.XML, FIRE_ROUTING_KEY),
            new Circulation("15-18-transcode", "15-15_v2.1",
                    ClientPropertiesRegistry::getTranscodingCisuClients, registry -> ClientPool.of(NEXSIS_CLIENT_ID)),
            new Circulation("18-15-transcode", "15-nexsis_vactive",
                    registry -> ClientPool.of(NEXSIS_CLIENT_ID), ClientPropertiesRegistry::getTranscodingCisuClients,
                    MessageFormat.XML, FIRE_ROUTING_KEY),
            new Circulation("15-cap-v3", "15-15_v2.1",
                    ClientPropertiesRegistry::getSamuV3Clients, registry -> ClientPool.of(CAP_CLIENT_ID)),
            new Circulation("cap-15-v3", "15-15_v2.1",
                    registry -> ClientPool.of(CAP_CLIENT_ID), ClientPropertiesRegistry::getSamuV3Clients),
            new Circulation("15-cap-v1", "15-15_v1.5",
                    ClientPropertiesRegistry::getSamuV1Clients, registry -> ClientPool.of(CAP_CLIENT_ID)),
            new Circulation("cap-15-v1", "15-15_v2.1",
                    registry -> ClientPool.of(CAP_CLIENT_ID), ClientPropertiesRegistry::getSamuV1Clients),
            new Circulation("portail-15-v3", "15-15_v2.1",
                    registry -> ClientPool.of(PORTAIL_CLIENT_ID), ClientPropertiesRegistry::getSamuV3Clients),
            new Circulation("portail-15-v1", "15-15_v2.1",
                    registry -> ClientPool.of(PORTAIL_CLIENT_ID), ClientPropertiesRegistry::getSamuV1Clients),
            new Circulation("15-cnr114-v3", "15-15_v2.1",
                    ClientPropertiesRegistry::getSamuV3Clients, registry -> ClientPool.of(CNR114_CLIENT_ID)),
            new Circulation("cnr114-15-v3", "15-15_v2.1",
                    registry -> ClientPool.of(CNR114_CLIENT_ID), ClientPropertiesRegistry::getSamuV3Clients),
            new Circulation("sas-15-v3", "15-sas_v1.0",
                    registry -> ClientPool.of(SAS_CLIENT_ID), ClientPropertiesRegistry::getSamuSasClients)
    );

    private LoadPlan() {}

    public static List<PlannedFlow> plan(List<Circulation> circulations, Set<String> selected, LoadProfile profile) {
        List<String> availableKeys = circulations.stream().map(Circulation::key).toList();
        List<String> unknownKeys = selected.stream().filter(key -> !availableKeys.contains(key)).sorted().toList();
        if (!unknownKeys.isEmpty()) {
            throw new IllegalArgumentException(String.format(
                    "Unknown circulation(s) in TMC_SCENARIOS: %s, available: %s", unknownKeys, availableKeys));
        }

        List<PlannedFlow> plan = new ArrayList<>();
        for (Circulation circulation : circulations) {
            if (!selected.isEmpty() && !selected.contains(circulation.key())) {
                log.info("Circulation {} skipped: not in TMC_SCENARIOS", circulation.key());
                continue;
            }
            List<Flow> flows = profile.flows(circulation.key());
            for (int i = 0; i < flows.size(); i++) {
                PlannedFlow planned = new PlannedFlow(circulation, i + 1, flows.get(i));
                if (planned.usersPerSecond() == 0) {
                    log.info("Flow {} skipped: rate is 0", planned.name());
                    continue;
                }
                checkSamples(planned);
                plan.add(planned);
            }
        }

        if (plan.isEmpty()) {
            throw new IllegalStateException("Nothing to inject: no circulation selected or every rate is 0");
        }
        return plan;
    }

    public static int longestChain(List<PlannedFlow> plan) {
        return plan.stream().mapToInt(planned -> planned.flow().messages().size()).max().orElse(0);
    }

    private static void checkSamples(PlannedFlow planned) {
        MessageFormat format = planned.circulation().format();
        for (String sample : planned.flow().messages()) {
            String content;
            try {
                content = SimulationUtils.loadSampleFile(sample);
            } catch (Exception e) {
                throw new LoadProfileException(String.format(
                        "Sample %s of flow %s not found in messages resources", sample, planned.name()), e);
            }
            try {
                SimulationUtils.buildEdxlMessageString(content, SAMPLE_CHECK_PAIR, format);
            } catch (Exception e) {
                throw new LoadProfileException(String.format(
                        "Sample %s of flow %s cannot be converted to %s", sample, planned.name(), format), e);
            }
        }
    }
}
