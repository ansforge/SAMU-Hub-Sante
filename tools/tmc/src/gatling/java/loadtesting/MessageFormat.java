package loadtesting;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.hubsante.model.EdxlHandler;
import com.hubsante.model.edxl.EdxlMessage;

public enum MessageFormat {
    JSON(Constants.JSON_CONTENT_TYPE) {
        @Override
        String serialize(JsonNode edxl) throws JsonProcessingException {
            return edxlHandler.jsonMapper.writeValueAsString(edxl);
        }
    },
    XML(Constants.XML_CONTENT_TYPE) {
        @Override
        String serialize(JsonNode edxl) throws JsonProcessingException {
            return edxlHandler.serializeXmlEDXL(edxlHandler.jsonMapper.treeToValue(edxl, EdxlMessage.class));
        }
    };

    private static final EdxlHandler edxlHandler = new EdxlHandler();

    private final String contentType;

    MessageFormat(String contentType) {
        this.contentType = contentType;
    }

    public String contentType() {
        return contentType;
    }

    abstract String serialize(JsonNode edxl) throws JsonProcessingException;
}
