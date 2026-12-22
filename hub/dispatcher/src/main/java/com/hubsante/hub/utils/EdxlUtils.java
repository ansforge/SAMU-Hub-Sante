/**
 * Copyright © 2023-2026 Agence du Numerique en Sante (ANS)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.hubsante.hub.utils;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.hubsante.hub.config.Constants;
import com.hubsante.model.builders.EDXL_DE_Builder;
import com.hubsante.model.edxl.*;
import java.util.Arrays;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

public class EdxlUtils {
    public static final String HUB_ID = "fr.health.hub";
    private static final long DEFAULT_HUB_MESSAGE_EXPIRATION = 1L;

    private static final Set<String> KNOWN_USE_CASES = listKnownUseCases();

    public static EdxlMessage edxlMessageFromHub(
            String recipientId, ContentMessage contentMessage) {
        return new EDXL_DE_Builder(UUID(), HUB_ID, recipientId)
                .dateTimeSentNowWithOffsetInDays(DEFAULT_HUB_MESSAGE_EXPIRATION)
                .distributionKind(DistributionKind.ERROR)
                .contentMessage(contentMessage)
                .build();
    }

    public static String getUseCaseFromMessage(ContentMessage contentMessage) {
        if (contentMessage == null) {
            return Constants.UNKNOWN;
        }
        return contentMessage.getUseCaseName();
    }

    /**
     * The use cases of the embedded models library: the {@link ContentMessage#getUseCaseName()} of
     * every content type it declares. The library exposes no such list in all its versions, but
     * always declares its content types as Jackson subtypes of {@link ContentMessage}. A type
     * without its own use case name ({@code unknown}, such as custom messages) is left out.
     */
    public static Set<String> knownUseCases() {
        return KNOWN_USE_CASES;
    }

    private static Set<String> listKnownUseCases() {
        JsonSubTypes subTypes = ContentMessage.class.getAnnotation(JsonSubTypes.class);
        if (subTypes == null) {
            return Set.of();
        }
        return Arrays.stream(subTypes.value())
                .map(JsonSubTypes.Type::value)
                .filter(ContentMessage.class::isAssignableFrom)
                .map(EdxlUtils::useCaseNameOf)
                .flatMap(Optional::stream)
                .filter(useCase -> !Constants.UNKNOWN.equals(useCase))
                .collect(Collectors.toUnmodifiableSet());
    }

    private static Optional<String> useCaseNameOf(Class<?> contentType) {
        try {
            ContentMessage instance =
                    (ContentMessage) contentType.getDeclaredConstructor().newInstance();
            return Optional.ofNullable(instance.getUseCaseName());
        } catch (ReflectiveOperationException e) {
            return Optional.empty();
        }
    }

    public static String getCaseIdFromMessage(ContentMessage contentMessage) {
        if (contentMessage == null) {
            return Constants.UNKNOWN;
        }
        Optional<String> caseId = contentMessage.getCaseId();
        return caseId.orElse(Constants.UNKNOWN);
    }

    private static String UUID() {
        return HUB_ID + "_" + UUID.randomUUID();
    }
}
