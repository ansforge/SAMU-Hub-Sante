package loadtesting.simulations;

import io.gatling.javaapi.core.OpenInjectionStep;
import io.gatling.javaapi.core.PopulationBuilder;
import io.gatling.javaapi.core.Simulation;
import loadtesting.AmqpConnectionFactory;
import loadtesting.clients.ClientPairPicker;
import loadtesting.clients.ClientPropertiesRegistry;
import loadtesting.profile.LoadProfile;
import loadtesting.profile.LoadShape;
import loadtesting.profile.LoadShape.Level;
import loadtesting.scenarios.Circulation;
import loadtesting.scenarios.LoadPlan;
import loadtesting.scenarios.LoadPlan.PlannedFlow;
import org.galaxio.gatling.amqp.javaapi.protocol.AmqpProtocolBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;

import static io.gatling.javaapi.core.CoreDsl.constantUsersPerSec;
import static io.gatling.javaapi.core.CoreDsl.global;
import static loadtesting.ConfigUtils.getEnvVar;
import static loadtesting.ConfigUtils.getNumericEnvVar;
import static loadtesting.Constants.DEFAULT_PAUSE_DURATION;

public class TmcSimulation extends Simulation {
    private final static int defaultDuration = 10;
    private static final String CLIENTS_CONFIGURATION_FILE_ENV_VAR = "CLIENTS_CONFIGURATION_FILE";
    private static final String LOAD_PROFILE_FILE_ENV_VAR = "LOAD_PROFILE_FILE";

    private final Logger log = LoggerFactory.getLogger(getClass());

    {
        try {
            int duration = getNumericEnvVar("SCENARIO_DURATION", defaultDuration);
            int pause = getNumericEnvVar("SCENARIO_PAUSE_SECONDS", DEFAULT_PAUSE_DURATION);
            Set<String> selected = parseSelectedCirculations(getEnvVar("TMC_SCENARIOS"));

            Path clientsConfigurationPath = ClientPropertiesRegistry.configurationPath(getEnvVar(CLIENTS_CONFIGURATION_FILE_ENV_VAR));
            ClientPropertiesRegistry clientRegistry = ClientPropertiesRegistry.load(clientsConfigurationPath);
            log.info("Loaded {} clients from {}", clientRegistry.all().size(), clientsConfigurationPath);

            Path loadProfilePath = LoadProfile.configurationPath(getEnvVar(LOAD_PROFILE_FILE_ENV_VAR));
            LoadProfile loadProfile = LoadProfile.load(loadProfilePath);
            log.info("Loaded load profile from {}", loadProfilePath);

            LoadShape loadShape = LoadShape.from(System::getProperty);
            logLoadShape(loadShape, duration);

            List<PlannedFlow> plan = LoadPlan.plan(LoadPlan.CIRCULATIONS, selected, loadProfile);

            AmqpConnectionFactory connectionFactory = new AmqpConnectionFactory();
            Map<String, AmqpProtocolBuilder> protocolsByVhost = new HashMap<>();
            Map<Circulation, ClientPairPicker> pickers = new HashMap<>();
            List<PopulationBuilder> populations = new ArrayList<>();

            for (PlannedFlow planned : plan) {
                Circulation circulation = planned.circulation();
                ClientPairPicker picker = pickers.computeIfAbsent(circulation, c -> c.clientPairPicker(clientRegistry));
                List<Level> levels = loadShape.levels(planned.usersPerSecond(), duration);
                log.info("Flow {} selected: {} -> {} users/s on vhost {} during {}s",
                        planned.name(), planned.usersPerSecond(), levels.getLast().usersPerSecond(),
                        circulation.vhost(), duration);
                List<OpenInjectionStep> injection = levels.stream()
                        .map(level -> (OpenInjectionStep) constantUsersPerSec(level.usersPerSecond()).during(level.seconds()))
                        .toList();
                populations.add(
                        circulation.scenarioFor(planned.index(), planned.flow(), picker, pause)
                                .injectOpen(injection)
                                .protocols(protocolsByVhost.computeIfAbsent(circulation.vhost(),
                                        connectionFactory::buildAmqpProtocolBuilder))
                );
            }

            setUp(populations)
                    .maxDuration(duration * 2L + (long) (LoadPlan.longestChain(plan) - 1) * pause)
                    .assertions(global().failedRequests().count().is(0L));
        } catch (Exception e) {
            log.error("Unexpected error during load test", e);
            throw new IllegalStateException("Simulation setup failed", e);
        }
    }

    private void logLoadShape(LoadShape loadShape, int duration) {
        if (loadShape.mode() == LoadShape.Mode.CONSTANT) {
            log.info("Load mode: constant");
            if (System.getProperty(LoadShape.STEP_PROPERTY) != null || System.getProperty(LoadShape.FACTOR_PROPERTY) != null) {
                log.info("{} and {} are ignored in constant mode", LoadShape.STEP_PROPERTY, LoadShape.FACTOR_PROPERTY);
            }
            return;
        }
        log.info("Load mode: incremental, rates multiplied by {} every {}s",
                loadShape.factor(), loadShape.stepSeconds());
        if (loadShape.stepSeconds() >= duration) {
            log.warn("Step of {}s is longer than SCENARIO_DURATION ({}s): the load stays constant",
                    loadShape.stepSeconds(), duration);
        }
    }

    private static Set<String> parseSelectedCirculations(String value) {
        if (value == null) {
            return Set.of();
        }
        return Arrays.stream(value.split(","))
                .map(String::trim)
                .filter(key -> !key.isEmpty())
                .collect(Collectors.toSet());
    }
}
