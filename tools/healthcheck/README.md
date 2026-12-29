# Healthcheck app

## Setup

1. Create and activate a virtual environment (recommended):

```bash
uv venv
source .venv/bin/activate  # On Windows: .venv\Scripts\activate
```

2. Install dependencies:

```bash
uv sync
```

3. Create your local `.env` from the committed template, then adjust values if needed:

```bash
cp .env.example .env
```

The `.env` file is gitignored and only consumed by local commands (via `uv run --env-file .env`). In production the container receives env vars from the orchestration layer, so `.env` is also excluded from the Docker image via `.dockerignore`.

## Run healthcheck locally

```bash
uv run --env-file .env healthcheck.py --port 8085
```

## Hubex partners connections

Two checks monitor the connections with the Hubex partners (e.g. Hub Pompiers):

| Direction | Check | Config file | How the status is determined |
| --- | --- | --- | --- |
| Hubex -> Hub Santé | `checks/hubex_partners_shovels.py` | `monitored_partners_shovels.txt` | The shovel (`SHOVEL_STATUS_URL`) that fetches the partner messages is `running` |
| Hub Santé -> Hubex | `checks/hubex_consumers.py` | `monitored_hubex_queues.txt` | The queues made available to the partner (`QUEUES_URL`) have at least one consumer |

Both config files use one line per vhost, with the monitored queues separated by commas:

```
15-nexsis_vactive;fr.health.fire.message,fr.health.fire.ack
```

For the consumers check, each queue is exposed in the response as `<vhost>-<queue>-consumers` and in the Prometheus metric `hubex_consumers_status`. A queue is `DOWN` when it has no consumer, when it does not exist or when the RabbitMQ API cannot be reached. The `info` queue is not monitored since the partners choose not to consume it.

Each connection is also summarized per vhost in the response: `<vhost>-shovels` (Hubex -> Hub Santé) and `<vhost>-consumers` (Hub Santé -> Hubex). The status is `UP` when all the shovels (or queues) of the vhost are `UP`, `DOWN` when all are `DOWN` and `DEGRADED` otherwise. The same aggregation applies to the dispatchers, in the `dispatchers` entry.

`QUEUES_URL` is the RabbitMQ management API queues endpoint, restricted to the needed columns: `http://localhost:15672/api/queues?columns=vhost,name,consumers`.

## Platform status

In addition to `components`, `/health` and `/internal/health` return a `perimeters` block and a `technical` block, and the global `status` is computed from them (`UP`, `DEGRADED` or `DOWN`, always with HTTP 200). The rules are in `checks/platform_status.py`.

Each line of the dispatchers config file is `<name>;<url>`. The perimeter of a dispatcher is deduced from its name, `dispatcher-<perimeter>_v<version>`: `15-15` gives the `15-15` perimeter and `15-nexsis` gives `15-18` (the table is `PERIMETER_BY_DISPATCHER_PERIMETER` in `checks/dispatcher.py`). Other dispatchers (`15-smur`, `15-gps`, `15-sas`) are in no perimeter.

| Item | `DOWN` | `DEGRADED` |
| --- | --- | --- |
| `perimeters.15-15` (15-15 and 15-CAP) | all the 15-15 dispatchers are `DOWN` | a 15-15 dispatcher or the converter is `DOWN` |
| `perimeters.15-18.routing` | the 15-18 dispatcher is `DOWN`, or all the dispatchers are `DOWN` | a dispatcher is not `UP`, the converter is `DOWN` or MongoDB is unreachable |
| `perimeters.15-18` | the routing is `DOWN` | the routing is `DEGRADED`, or a connection of `fire_connections` (shovels or consumers) is not `UP` (even all of them) |
| Global `status` | RabbitMQ is `DOWN` or all the perimeters are `DOWN` | a perimeter or a `technical` item is not `UP` |

A `DEGRADED` dispatcher (MongoDB unreachable) only affects the 15-18 routing. The annuaire does not impact the status.

`perimeters.15-18.fire_connections` exposes the connections with the Hubex fire: `fire_to_health` (shovels) and `health_to_fire` (consumers). If a connection is not `UP` (a shovel of `fire_to_health`, or a queue of `health_to_fire` without consumer), the `perimeters.15-18` status and the global status are `DEGRADED` (never `DOWN` because of the connections, as the other direction may still work). A shovel that cannot connect, is blocked by a RabbitMQ resource alarm or is missing from the shovel API is counted as not `UP`. A consumer is on the partner side: the status changes when the partner is disconnected, even if nothing is wrong on the Hub side. The `fire_connections` key is omitted when there is nothing to monitor.

`technical` gives the status of `rabbitmq`, `dispatcher`, `converter` and `persistence` (MongoDB).

## Client path

The other checks use the RabbitMQ management API: they stay `UP` when the clients can no longer connect in AMQPS. When `CLIENT_PATH_ENABLED=true`, a background thread connects to the Hub as a client does, every `CLIENT_PATH_PERIOD` seconds. `/health` and `/internal/health` only read the last result, in the `client_path` component. It is published for information: it does not change the global `status`.

A cycle runs the steps of the connection and stops at the first failed one, the next ones are `SKIPPED`:

| Step | Check |
| --- | --- |
| `dns` | The name is resolved |
| `tcp` | The port is open (timeout of 3 s). If the name has several addresses, the first one that answers is used by the next steps |
| `server_cert` | Authority, host name and dates of the server certificate. The default certificate of Traefik means that the AMQPS route is missing |
| `tls` | RabbitMQ accepts the client certificate and gives its first answer in less than `CLIENT_PATH_HANDSHAKE_MAX` seconds |
| `amqp` | Connection to `CLIENT_PATH_VHOST`, authenticated by the certificate |

When TLS fails before the end of the handshake, `server_cert` is `SKIPPED` as it could not be confirmed.

Two more steps then run, even after a failure, unless the client certificate cannot be read. They announce a future outage and never make `client_path` `DOWN`:

| Step | Check |
| --- | --- |
| `cert_expiry` | Expiry of the client certificate, and of the server one when it was read: `WARN` under 30 days, `KO` under 7 days |
| `crl` | Download of the CRL given by the client certificate: `KO` on error, after 1.5 s in total, over 10 MB or when the CRL is outdated. `SKIPPED` when the certificate gives no HTTP address |

If `tls` and `crl` both fail, the reason also mentions the CRL.

| Status | Meaning |
| --- | --- |
| `UP` | The last cycle succeeded, or only the last one failed after a success |
| `DOWN` | At least two failed cycles in a row |
| `UNKNOWN` | The test itself does not work (client certificate missing, expired or revoked), no result yet, or last result older than 3 periods. A first failure after `UNKNOWN` stays `UNKNOWN` until the next cycle confirms it |

| Variable | Default |
| --- | --- |
| `CLIENT_PATH_ENABLED` | `false` |
| `CLIENT_PATH_HOST` | none, required when the test is enabled |
| `CLIENT_PATH_PORT` | `5671` |
| `CLIENT_PATH_VHOST` | `healthcheck` |
| `CLIENT_PATH_PERIOD` | `60` |
| `CLIENT_PATH_HANDSHAKE_MAX` | `3` |
| `CLIENT_PATH_CERT_PATH` | `/etc/healthcheck/client/tls.crt` |
| `CLIENT_PATH_KEY_PATH` | `/etc/healthcheck/client/tls.key` |
| `CLIENT_PATH_SERVER_CA_PATH` | `/etc/ssl/certs/hubsante-rabbitmq-ca.crt` |

Each Gunicorn worker runs its own test and keeps its own result: two calls in a row may differ for one period after a change.

These metrics are published on `/metrics` only when the test is enabled:

| Metric | Value |
| --- | --- |
| `client_path_status` | `1` = `UP`, `0` = `DOWN`, `-1` = `UNKNOWN` (initial value) |
| `client_path_step_ok{step}` | `1` if `OK` or `WARN`, `0` if `KO`, absent if `SKIPPED` |
| `client_path_handshake_duration_seconds` | Duration of the last TLS connection, first AMQP answer included |
| `client_path_cert_not_after_timestamp_seconds{cert}` | Expiry of the `client` or `server` certificate |
| `client_path_crl_duration_seconds` | Duration of the last CRL download |
| `client_path_crl_next_update_timestamp_seconds` | End of validity of the CRL |
| `client_path_last_run_timestamp_seconds` | End of the last cycle, `0` before the first one |

A duration that was not measured in the last cycle is `NaN`. The dates keep their last known value. If the test stops running, `client_path_status` keeps its last value too: an alert on it must also check `client_path_last_run_timestamp_seconds`.

## Status metrics

The connection to MongoDB is optional for the converter and the dispatchers: when it is lost they answer `DEGRADED` instead of `DOWN`. The healthcheck publishes the reachability of each component on `/metrics`:

| Metric | Source | Value |
| --- | --- | --- |
| `dispatcher_status{dispatcher}` | `status` of the dispatcher | `1` if `UP` or `DEGRADED`, `0` otherwise |
| `converter_status` | `status` of the converter | `1` if `UP` or `DEGRADED`, `0` otherwise |

`*_status` means "reachable": a `DEGRADED` component (MongoDB unreachable) does not trigger the "component down" alert. The MongoDB state itself is published by the components (`dispatcher_mongodb_up`, `converter_mongodb_up`) and alerted on from their own metrics, so that a single alert is raised for a given component:

| State | `*_status` | `*_mongodb_up` |
| --- | --- | --- |
| `UP` | `1` | `1` |
| `DEGRADED` (MongoDB unreachable) | `1` | `0` |
| Unreachable or `DOWN` | `0` | absent (the component is not scraped) |

A `DEGRADED` converter is reported `DEGRADED` in `components.converter`, and no longer `DOWN`.

## Tests

Run the tests:

```bash
uv run --env-file .env.test -m unittest tests/*.py -v
```

Tests use placeholder URLs that only need to satisfy `config.py` validation — they are intentionally kept inline rather than in `.env` so they cannot be confused with real local infra values.

Run the tests with coverage:

```bash
uv run --env-file .env.test coverage run -m unittest tests/*.py
```

Display the coverage report summary in the terminal:

```bash
uv run coverage report -m
```

Generate an HTML coverage report (open [htmlcov/index.html](htmlcov/index.html) afterwards):

```bash
uv run coverage html
```

Coverage doc available [here](https://coverage.readthedocs.io/en/7.8.0/).

## Lint and format

```bash
uv run ruff check --fix
uv run ruff format
```
