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
package com.hubsante.hub.config;

import lombok.Getter;

@Getter
public enum LogConstants {
    SENDER_ID("senderId"),
    RECIPIENT_ID("recipientId"),
    DISTRIBUTION_ID("distributionId"),
    MESSAGE_TYPE("messageType"),
    ROUTING_KEY("routingKey"),
    EDITOR("editor"),
    CASE_ID("caseId"),
    ERROR_CODE("errorCode"),
    ERROR_CAUSE("errorCause");

    private final String key;

    LogConstants(String key) {
        this.key = key;
    }
}
