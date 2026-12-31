package loadtesting;

public final class Constants {
    private Constants() {}

    public static final String TLS_PROTOCOL_VERSION = "TLSv1.2";

    public static final String JSON_CONTENT_TYPE = "application/json";

    public static final String XML_CONTENT_TYPE = "application/xml";

    public final static String HUBSANTE_EXCHANGE = "hubsante";

    public final static String GATLING_EL_MESSAGE_KEY = "message";

    public final static String GATLING_EL_SENDER_ID_KEY = "senderId";

    public final static String GATLING_EL_RECIPIENT_ID_KEY = "recipientId";

    public final static String SENDER_ID_ROUTING_KEY = "#{" + GATLING_EL_SENDER_ID_KEY + "}";

    public final static String FIRE_ROUTING_KEY = "fr.fire.sga";

    public final static String RC_DE_USER_PREFIX = "hubex";

    public final static String NEXSIS_CLIENT_ID = "fr.fire.nexsis.sdisZ";

    public final static String CAP_CLIENT_ID = "fr.health.test.si-cap";

    public final static String PORTAIL_CLIENT_ID = "fr.health.test.si-samu";

    public final static String CNR114_CLIENT_ID = "fr.health.test.cnr114";

    public final static String SAS_CLIENT_ID = "fr.health.test.ptfsas";

    public final static Integer DEFAULT_PAUSE_DURATION = 5;
}
