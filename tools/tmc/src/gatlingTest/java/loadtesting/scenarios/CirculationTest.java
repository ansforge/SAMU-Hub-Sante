package loadtesting.scenarios;

import io.gatling.commons.validation.Validation;
import io.gatling.core.Predef$;
import io.gatling.core.config.GatlingConfiguration;
import io.gatling.core.session.Session;
import io.gatling.javaapi.core.ActionBuilder;
import loadtesting.MessageFormat;
import loadtesting.SimulationUtils;
import loadtesting.clients.ClientPool;
import loadtesting.profile.LoadProfile.Flow;
import org.galaxio.gatling.amqp.action.PublishBuilder;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import scala.Function1;
import scala.Product;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CirculationTest {
    private static final Circulation CIRCULATION = new Circulation("18-15-transcode", "15-nexsis_vactive",
            registry -> null, registry -> null);

    @BeforeAll
    static void loadGatlingConfiguration() {
        Predef$.MODULE$._configuration_$eq(GatlingConfiguration.load());
    }

    @AfterAll
    static void resetGatlingConfiguration() {
        Predef$.MODULE$._configuration_$eq(null);
    }

    @Test
    void requestIsNamedAfterTheCirculationAndTheSample() {
        assertThat(CIRCULATION.requestName("rc-ri-maj-1.json")).isEqualTo("18-15-transcode / rc-ri-maj-1.json");
    }

    @Test
    void scenarioIsNamedAfterTheFlowPositionAndItsFirstSample() {
        Flow flow = new Flow(5.67, List.of("rc-ri-creation.json", "rc-ri-maj-1.json"));

        assertThat(CIRCULATION.scenarioName(2, flow)).isEqualTo("18-15-transcode / #2 rc-ri-creation.json");
    }

    @ParameterizedTest
    @EnumSource(MessageFormat.class)
    void publishesTheBodyAndTheContentTypeOfItsFormat(MessageFormat format) throws Exception {
        Circulation circulation = new Circulation("key", "vhost",
                registry -> ClientPool.of("sender"), registry -> ClientPool.of("recipient"), format, "routing.key");
        Flow flow = new Flow(1.0, List.of("rc-ri-creation.json", "rc-ri-maj-1.json"));

        Map<String, Object> entry = circulation.feeder(flow, circulation.clientPairPicker(null)).next();

        for (int i = 0; i < 2; i++) {
            assertThat((String) entry.get(SimulationUtils.messageKey(i))).startsWith(format == MessageFormat.XML ? "<?xml" : "{");
            assertThat(contentTypeOf(circulation.publish(flow.messages().get(i), i))).isEqualTo(format.contentType());
        }
    }

    @Test
    void publishesWithItsRoutingKey() {
        Circulation circulation = new Circulation("key", "vhost",
                registry -> null, registry -> null, MessageFormat.XML, "routing.key");

        assertThat(routingKeyOf(circulation.publish("rc-ri.json", 0))).isEqualTo("routing.key");
    }

    // AmqpTopicExchange(name, routingKey) is declared in a Scala package object: Java cannot name the class
    @SuppressWarnings("unchecked")
    private static String routingKeyOf(ActionBuilder request) {
        Product exchange = (Product) ((PublishBuilder) request.asScala()).attributes().destination();
        return ((Function1<Session, Validation<String>>) exchange.productElement(1)).apply(null).toOption().get();
    }

    private static String contentTypeOf(ActionBuilder request) {
        return ((PublishBuilder) request.asScala()).attributes().messageProperties().contentType().get()
                .apply(null).toOption().get();
    }
}
