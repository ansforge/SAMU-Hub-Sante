package loadtesting.scenarios;

import io.gatling.javaapi.core.ActionBuilder;
import io.gatling.javaapi.core.ChainBuilder;
import io.gatling.javaapi.core.ScenarioBuilder;
import loadtesting.MessageFormat;
import loadtesting.SimulationUtils;
import loadtesting.clients.ClientPairPicker;
import loadtesting.clients.ClientPool;
import loadtesting.clients.ClientPropertiesRegistry;
import loadtesting.profile.LoadProfile.Flow;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static io.gatling.javaapi.core.CoreDsl.exec;
import static io.gatling.javaapi.core.CoreDsl.scenario;
import static loadtesting.Constants.*;
import static org.galaxio.gatling.amqp.javaapi.AmqpDsl.amqp;

public record Circulation(
        String key,
        String vhost,
        Function<ClientPropertiesRegistry, ClientPool> senders,
        Function<ClientPropertiesRegistry, ClientPool> recipients,
        MessageFormat format,
        String routingKey
) {
    public Circulation(String key, String vhost, Function<ClientPropertiesRegistry, ClientPool> senders,
                       Function<ClientPropertiesRegistry, ClientPool> recipients) {
        this(key, vhost, senders, recipients, MessageFormat.JSON, SENDER_ID_ROUTING_KEY);
    }

    public ClientPairPicker clientPairPicker(ClientPropertiesRegistry registry) {
        return new ClientPairPicker("circulation " + key, senders.apply(registry), recipients.apply(registry));
    }

    public String scenarioName(int index, Flow flow) {
        return String.format("%s / #%d %s", key, index, flow.messages().get(0));
    }

    public String requestName(String sample) {
        return key + " / " + sample;
    }

    public ScenarioBuilder scenarioFor(int index, Flow flow, ClientPairPicker picker, int pauseSeconds) throws Exception {
        ChainBuilder chain = exec(publish(flow.messages().get(0), 0));
        for (int i = 1; i < flow.messages().size(); i++) {
            chain = chain.pause(pauseSeconds).exec(publish(flow.messages().get(i), i));
        }

        return scenario(scenarioName(index, flow))
                .feed(feeder(flow, picker))
                .exec(chain);
    }

    Iterator<Map<String, Object>> feeder(Flow flow, ClientPairPicker picker) throws Exception {
        List<String> contents = new ArrayList<>();
        for (String sample : flow.messages()) {
            contents.add(SimulationUtils.loadSampleFile(sample));
        }
        return SimulationUtils.generateFlowFeeder(contents, picker::pick, format);
    }

    ActionBuilder publish(String sample, int position) {
        return amqp(requestName(sample))
                .publish()
                .topicExchange(HUBSANTE_EXCHANGE, routingKey)
                .textMessage(String.format("#{%s}", SimulationUtils.messageKey(position)))
                .contentType(format.contentType());
    }
}
