import os
import sys

# Required environment variables
REQUIRED_ENV_VARS = [
    "RABBITMQ_HEALTH_URL",
    "SHOVEL_STATUS_URL",
    "QUEUES_URL",
    "ANNUAIRE_HEALTH_URL",
    "CONVERTER_HEALTH_URL",
    "RABBITMQ_MONITORING_USERNAME",
    "RABBITMQ_MONITORING_PASSWORD",
    "DISPATCHER_CONFIG_FILE_PATH",
]

# Check all required environment variables
missing_vars = [var for var in REQUIRED_ENV_VARS if not os.getenv(var)]
if missing_vars:
    sys.exit(
        f"Error: The following environment variables are not set: {', '.join(missing_vars)}"
    )

HTTP_TIMEOUT = int(
    os.getenv("HTTP_TIMEOUT", 4)
)  # Timeout in seconds, configurable via environment variable
RABBITMQ_HEALTH_URL = os.getenv("RABBITMQ_HEALTH_URL")
SHOVEL_STATUS_URL = os.getenv("SHOVEL_STATUS_URL")
QUEUES_URL = os.getenv("QUEUES_URL")
CONVERTER_HEALTH_URL = os.getenv("CONVERTER_HEALTH_URL")
ANNUAIRE_HEALTH_URL = os.getenv("ANNUAIRE_HEALTH_URL")
RABBITMQ_MONITORING_USERNAME = os.getenv("RABBITMQ_MONITORING_USERNAME")
RABBITMQ_MONITORING_PASSWORD = os.getenv("RABBITMQ_MONITORING_PASSWORD")
DISPATCHER_CONFIG_FILE_PATH = os.getenv("DISPATCHER_CONFIG_FILE_PATH")
RABBITMQ_CA_CERT_PATH = "/etc/ssl/certs/hubsante-rabbitmq-ca.crt"

MONGODB_URI = os.getenv("MONGODB_URI", "mongodb://localhost:27017")

# Test of the AMQPS path of the clients, see "Client path" in the README.
# An empty variable gives the default value.
CLIENT_PATH_ENABLED = os.getenv("CLIENT_PATH_ENABLED", "").lower() == "true"
CLIENT_PATH_HOST = os.getenv("CLIENT_PATH_HOST")
CLIENT_PATH_PORT = int(os.getenv("CLIENT_PATH_PORT") or 5671)
CLIENT_PATH_VHOST = os.getenv("CLIENT_PATH_VHOST") or "healthcheck"
CLIENT_PATH_PERIOD = float(os.getenv("CLIENT_PATH_PERIOD") or 60)  # seconds
CLIENT_PATH_HANDSHAKE_MAX = float(
    os.getenv("CLIENT_PATH_HANDSHAKE_MAX") or 3
)  # seconds
CLIENT_PATH_CERT_PATH = (
    os.getenv("CLIENT_PATH_CERT_PATH") or "/etc/healthcheck/client/tls.crt"
)
CLIENT_PATH_KEY_PATH = (
    os.getenv("CLIENT_PATH_KEY_PATH") or "/etc/healthcheck/client/tls.key"
)
CLIENT_PATH_SERVER_CA_PATH = (
    os.getenv("CLIENT_PATH_SERVER_CA_PATH") or RABBITMQ_CA_CERT_PATH
)

if CLIENT_PATH_ENABLED:
    if not CLIENT_PATH_HOST:
        sys.exit("Error: CLIENT_PATH_HOST is required when CLIENT_PATH_ENABLED is true")
    if CLIENT_PATH_PERIOD <= 0:
        sys.exit("Error: CLIENT_PATH_PERIOD must be positive")
    if CLIENT_PATH_HANDSHAKE_MAX <= 0:
        sys.exit("Error: CLIENT_PATH_HANDSHAKE_MAX must be positive")
