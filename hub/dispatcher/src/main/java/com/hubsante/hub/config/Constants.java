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

public class Constants {

    public static final String DISPATCH_ERROR = "dispatch.error";
    public static final String REASON_TAG = "reason";
    public static final String CLIENT_ID_TAG = "sender";
    public static final String VHOST_TAG = "vhost";
    public static final String EDITOR_TAG = "editor";
    public static final String RECIPIENT_ID_TAG = "recipient";
    public static final String SENDER_ARS_TAG = "sender_ars";
    public static final String RECIPIENT_ARS_TAG = "recipient_ars";
    public static final String METRIC_MESSAGE_PROCESSING = "message.processing";
    public static final String SENDER_SPAN_TAG = "hubsante.sender";
    public static final String RECIPIENT_SPAN_TAG = "hubsante.recipient";
    public static final String USE_CASE_SPAN_TAG = "hubsante.use_case";
    public static final String EDITOR_SPAN_TAG = "hubsante.editor";
    public static final String CASE_ID_SPAN_TAG = "hubsante.case_id";
    public static final String DISTRIBUTION_ID_SPAN_TAG = "hubsante.distribution_id";
    public static final String OPERATION = "operation";
    public static final String DISTRIBUTION_ID_UNAVAILABLE =
            "distributionId_could_not_be_extracted";
    public static final String DISPATCHED_MESSAGE = "dispatch.message";
    public static final String DISPATCHED_REFERENCE = "dispatch.reference";
    public static final String USE_CASE_TAG = "use_case";
    public static final String REFUSED_TAG = "refused";
    public static final String UNKNOWN = "unknown";
    // same value as in the ars column of the topology, unlike the other labels
    public static final String UNKNOWN_ARS = "UNKNOWN";
    public static final String FR_HEALTH_PREFIX = "fr.health";
    public static final String FR_FIRE_PREFIX = "fr.fire";
    public static final String FR_CISU_PREFIX = "fr.cisu";
    public static final String HEALTH_VHOST_PREFIX = "15-15_v";
    public static final String NEXSIS_HUBEX_PARTNER = "fire";
    public static final String INTERNAL_TRANSFER_EXCHANGE = "internal-transfer";

    public enum Perimeter {
        HEALTH("15-15"),
        CISU("15-nexsis");

        private final String name;

        Perimeter(String name) {
            this.name = name;
        }

        public String getName() {
            return name;
        }
    }
}
