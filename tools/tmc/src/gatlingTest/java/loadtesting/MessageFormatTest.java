package loadtesting;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MessageFormatTest {
    @Test
    void eachFormatHasTheContentTypeExpectedByTheHub() {
        assertThat(MessageFormat.JSON.contentType()).isEqualTo("application/json");
        assertThat(MessageFormat.XML.contentType()).isEqualTo("application/xml");
    }
}
