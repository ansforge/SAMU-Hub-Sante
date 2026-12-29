import unittest
from unittest.mock import patch, mock_open
from parameterized import parameterized
import json
import requests
from checks.status import Status
from config import (
    ANNUAIRE_HEALTH_URL,
    RABBITMQ_HEALTH_URL,
    CONVERTER_HEALTH_URL,
    SHOVEL_STATUS_URL,
    QUEUES_URL,
)
import logging

with (
    patch("checks.hubex_partners_shovels.open", mock_open(read_data="vhost1;queue1")),
    patch("checks.hubex_consumers.open", mock_open(read_data="vhost1;queue1")),
):
    from healthcheck import (
        HEALTH_INTERNAL_ENDPOINT,
        HEALTH_EXTERNAL_ENDPOINT,
        app,
        dispatcher,
        hubex_consumers,
        hubex_partners,
    )

MOCK_TARGET = "http_client.http_session.get"


def _dispatcher_url(name: str) -> str:
    return f"http://{name}/actuator/health"


def _dispatchers_config(*names: str) -> dict:
    return {name: _dispatcher_url(name) for name in names}


# Dispatchers used in the tests: each perimeter needs one to be computed.
DISPATCHER_PERIMETERS = {
    "dispatcher1": "15-15",
    "dispatcher2": "15-18",
    "dispatcher_instance": "15-15",
    "dispatcher_instance_18": "15-18",
}


@patch("checks.mongo.MongoClient")
class HealthCheckTestCase(unittest.TestCase):
    def setUp(self):
        # Prevent logging errors when the mocks throw exceptions.
        logging.disable(logging.CRITICAL)
        perimeters = patch.dict(dispatcher.dispatcher_perimeters, DISPATCHER_PERIMETERS)
        perimeters.start()
        self.addCleanup(perimeters.stop)
        # The result must not depend on the variables of the developer.
        client_path = patch("healthcheck.client_path_runner", None)
        client_path.start()
        self.addCleanup(client_path.stop)

    def tearDown(self):
        logging.disable(logging.NOTSET)

    def create_mock_side_effect(
        self,
        rabbitmq_response=None,
        dispatcher_response=None,
        converter_response=None,
        annuaire_response=None,
        shovel_status_response=None,
        queues_response=None,
        rabbitmq_error=False,
        dispatcher_error=False,
        converter_error=False,
        annuaire_error=False,
        shovel_status_error=False,
        queues_error=False,
    ):
        def side_effect(url, **kwargs):
            if CONVERTER_HEALTH_URL in url:
                if converter_error:
                    raise requests.exceptions.RequestException("Converter Error")
                mock_response = requests.Response()
                mock_response.status_code = 200
                response_data = converter_response or {"status": Status.UP.value}
                mock_response._content = json.dumps(response_data).encode()
                return mock_response
            elif RABBITMQ_HEALTH_URL in url:
                if rabbitmq_error:
                    raise requests.exceptions.RequestException("RabbitMQ Error")
                mock_response = requests.Response()
                mock_response.status_code = 200
                response_data = rabbitmq_response or {"status": Status.OK.value}
                mock_response._content = json.dumps(response_data).encode()
                return mock_response
            elif ANNUAIRE_HEALTH_URL in url:
                if annuaire_error:
                    raise requests.exceptions.RequestException("Annuaire Error")
                mock_response = requests.Response()
                mock_response.status_code = 200
                response_data = annuaire_response or {"status": Status.UP.value}
                mock_response._content = json.dumps(response_data).encode()
                return mock_response
            elif SHOVEL_STATUS_URL in url:
                if shovel_status_error:
                    raise requests.exceptions.RequestException("Shovel Status Error")
                mock_response = requests.Response()
                mock_response.status_code = 200
                response_data = shovel_status_response or [
                    {
                        "vhost": "vhost1",
                        "src_queue": "queue1",
                        "blocked_status": "running",
                    },
                ]
                mock_response._content = json.dumps(response_data).encode()
                return mock_response
            elif QUEUES_URL in url:
                if queues_error:
                    raise requests.exceptions.RequestException("Queues Error")
                mock_response = requests.Response()
                mock_response.status_code = 200
                response_data = queues_response or [
                    {"vhost": "vhost1", "name": "queue1", "consumers": 1},
                ]
                mock_response._content = json.dumps(response_data).encode()
                return mock_response
            else:
                if dispatcher_error:
                    raise requests.exceptions.RequestException("Dispatcher Error")
                mock_response = requests.Response()
                mock_response.status_code = 200
                response_data = dispatcher_response or {
                    "status": Status.UP.value,
                    "components": {},
                }
                mock_response._content = json.dumps(response_data).encode()
                return mock_response

        return side_effect

    @parameterized.expand(
        [
            (
                {"status": "ok"},
                {"status": "UP", "components": {}},
                {"status": "UP"},
                {"status": "UP"},
                [
                    {
                        "vhost": "vhost1",
                        "src_queue": "queue1",
                        "blocked_status": "running",
                    },
                ],
                "UP",
                "UP",
                "UP",
                "UP",
                "UP",
                "UP",
                "UP",
            ),
            (
                {"status": "down"},
                {"status": "UP", "components": {}},
                {"status": "UP"},
                {"status": "UP"},
                [
                    {
                        "vhost": "vhost1",
                        "src_queue": "queue1",
                        "blocked_status": "running",
                    },
                ],
                "DOWN",
                "DOWN",
                "UP",
                "UP",
                "UP",
                "UP",
                "UP",
            ),
            (
                {"status": "ok"},
                {"status": "DOWN", "components": {}},
                {"status": "DOWN"},
                {"status": "DOWN"},
                [
                    {
                        "vhost": "vhost1",
                        "src_queue": "queue1",
                        "blocked_status": "running",
                    },
                ],
                "DOWN",
                "UP",
                "DOWN",
                "DOWN",
                "DOWN",
                "UP",
                "UP",
            ),
            (
                {"status": "down"},
                {"status": "DOWN", "components": {}},
                {"status": "DOWN"},
                {"status": "DOWN"},
                [
                    {
                        "vhost": "vhost1",
                        "src_queue": "queue1",
                        "blocked_status": "not_running",
                    },
                ],
                "DOWN",
                "DOWN",
                "DOWN",
                "DOWN",
                "DOWN",
                "DOWN",
                "UP",
            ),
        ]
    )
    @patch(MOCK_TARGET)
    def test_health_check(
        self,
        rabbitmq_response,
        dispatcher_response,
        converter_response,
        annuaire_response,
        shovel_status_response,
        global_status,
        rabbitmq_status,
        dispatcher_status,
        converter_status,
        annuaire_status,
        shovel_status,
        mongodb_status,
        mock_get,
        mock_mongo_client,
    ):
        mock_get.side_effect = self.create_mock_side_effect(
            rabbitmq_response=rabbitmq_response,
            dispatcher_response=dispatcher_response,
            converter_response=converter_response,
            annuaire_response=annuaire_response,
            shovel_status_response=shovel_status_response,
        )

        with patch.object(
            dispatcher,
            "dispatcher_instances",
            _dispatchers_config("dispatcher1", "dispatcher2"),
        ):
            with app.test_client() as client:
                response = client.get(HEALTH_INTERNAL_ENDPOINT)
                self.assertEqual(response.status_code, 200)
                data = json.loads(response.data)
                self.assertEqual(data["status"], global_status)
                self.assertEqual(
                    data["components"]["rabbitmq_server"]["status"], rabbitmq_status
                )
                self.assertEqual(
                    data["components"]["dispatcher1"]["status"], dispatcher_status
                )
                self.assertEqual(
                    data["components"]["converter"]["status"], converter_status
                )
                self.assertEqual(
                    data["components"]["annuaire"]["status"], annuaire_status
                )
                self.assertEqual(
                    data["components"]["vhost1-queue1"]["status"], shovel_status
                )
                self.assertEqual(
                    data["components"]["mongodb"]["status"], mongodb_status
                )

    @patch(MOCK_TARGET)
    def test_rabbitmq_healthcheck_error(
        self,
        mock_get,
        mock_mongo_client,
    ):
        mock_get.side_effect = self.create_mock_side_effect(rabbitmq_error=True)

        with app.test_client() as client:
            response = client.get(HEALTH_INTERNAL_ENDPOINT)
            self.assertEqual(response.status_code, 200)
            data = json.loads(response.data)
            self.assertEqual(data["status"], Status.DOWN.value)
            self.assertIn("rabbitmq_server", data["components"])
            self.assertEqual(
                data["components"]["rabbitmq_server"]["status"], Status.DOWN.value
            )

    @patch(MOCK_TARGET)
    def test_converter_healthcheck_error(
        self,
        mock_get,
        mock_mongo_client,
    ):
        mock_get.side_effect = self.create_mock_side_effect(converter_error=True)

        with patch.object(
            dispatcher,
            "dispatcher_instances",
            _dispatchers_config("dispatcher_instance", "dispatcher_instance_18"),
        ):
            with app.test_client() as client:
                response = client.get(HEALTH_INTERNAL_ENDPOINT)
                self.assertEqual(response.status_code, 200)
                data = json.loads(response.data)
                self.assertEqual(data["status"], Status.DEGRADED.value)  # global status
                self.assertEqual(
                    data["components"]["converter"]["status"], Status.DOWN.value
                )

    @parameterized.expand(
        [
            (Status.UP.value, Status.UP.value, Status.UP.value),
            (Status.DEGRADED.value, Status.DEGRADED.value, Status.DEGRADED.value),
            (Status.DOWN.value, Status.DOWN.value, Status.DEGRADED.value),
            (Status.UNKNOWN.value, Status.DOWN.value, Status.DEGRADED.value),
        ]
    )
    @patch(MOCK_TARGET)
    def test_converter_healthcheck_status(
        self,
        converter_status,
        expected_converter_status,
        expected_global_status,
        mock_get,
        mock_mongo_client,
    ):
        mock_get.side_effect = self.create_mock_side_effect(
            converter_response={"status": converter_status}
        )

        with patch.object(
            dispatcher,
            "dispatcher_instances",
            _dispatchers_config("dispatcher_instance", "dispatcher_instance_18"),
        ):
            with app.test_client() as client:
                response = client.get(HEALTH_INTERNAL_ENDPOINT)
                self.assertEqual(response.status_code, 200)
                data = json.loads(response.data)
                self.assertEqual(data["status"], expected_global_status)
                self.assertEqual(
                    data["components"]["converter"]["status"], expected_converter_status
                )

    @parameterized.expand(
        [
            (1, Status.UP.value, Status.UP.value),
            # No consumer: the Hub -> Hubex flow is cut, the platform is degraded
            (0, Status.DOWN.value, Status.DEGRADED.value),
        ]
    )
    @patch(MOCK_TARGET)
    def test_hubex_consumers_healthcheck_status(
        self,
        consumers,
        expected_consumers_status,
        expected_global_status,
        mock_get,
        mock_mongo_client,
    ):
        mock_get.side_effect = self.create_mock_side_effect(
            queues_response=[
                {"vhost": "vhost1", "name": "queue1", "consumers": consumers}
            ]
        )

        with patch.object(
            dispatcher,
            "dispatcher_instances",
            _dispatchers_config("dispatcher_instance", "dispatcher_instance_18"),
        ):
            with app.test_client() as client:
                response = client.get(HEALTH_EXTERNAL_ENDPOINT)
                self.assertEqual(response.status_code, 200)
                data = json.loads(response.data)
                self.assertEqual(data["status"], expected_global_status)
                self.assertEqual(
                    data["components"]["vhost1-queue1-consumers"]["status"],
                    expected_consumers_status,
                )

    @parameterized.expand(
        [
            (
                "running",
                [
                    {
                        "vhost": "vhost1",
                        "src_queue": "queue1",
                        "blocked_status": "running",
                    }
                ],
                Status.UP.value,
            ),
            (
                "blocked",
                [
                    {
                        "vhost": "vhost1",
                        "src_queue": "queue1",
                        "blocked_status": "blocked",
                    }
                ],
                Status.DEGRADED.value,
            ),
            # A shovel that cannot connect is listed without src_queue nor blocked_status
            (
                "starting",
                [{"vhost": "vhost1", "state": "starting"}],
                Status.DEGRADED.value,
            ),
            (
                "absent",
                [
                    {
                        "vhost": "other",
                        "src_queue": "queue1",
                        "blocked_status": "running",
                    }
                ],
                Status.DEGRADED.value,
            ),
        ]
    )
    @patch(MOCK_TARGET)
    def test_shovel_not_running_degrades_the_platform(
        self, _, shovel_response, expected_global_status, mock_get, mock_mongo_client
    ):
        mock_get.side_effect = self.create_mock_side_effect(
            shovel_status_response=shovel_response
        )
        with patch.object(
            dispatcher,
            "dispatcher_instances",
            _dispatchers_config("dispatcher_instance", "dispatcher_instance_18"),
        ):
            with app.test_client() as client:
                data = json.loads(client.get(HEALTH_EXTERNAL_ENDPOINT).data)
                self.assertEqual(data["status"], expected_global_status)
                self.assertEqual(
                    data["perimeters"]["15-18"]["status"], expected_global_status
                )
                self.assertEqual(data["perimeters"]["15-15"]["status"], Status.UP.value)

    @patch(MOCK_TARGET)
    def test_shovel_status_api_error_degrades_the_platform(
        self, mock_get, mock_mongo_client
    ):
        mock_get.side_effect = self.create_mock_side_effect(shovel_status_error=True)
        with patch.object(
            dispatcher,
            "dispatcher_instances",
            _dispatchers_config("dispatcher_instance", "dispatcher_instance_18"),
        ):
            with app.test_client() as client:
                data = json.loads(client.get(HEALTH_EXTERNAL_ENDPOINT).data)
                self.assertEqual(data["status"], Status.DEGRADED.value)
                self.assertEqual(
                    data["components"]["vhost1-shovels"]["status"], Status.DOWN.value
                )

    @patch(MOCK_TARGET)
    def test_hubex_consumers_healthcheck_error(
        self,
        mock_get,
        mock_mongo_client,
    ):
        mock_get.side_effect = self.create_mock_side_effect(queues_error=True)

        with patch.object(
            dispatcher,
            "dispatcher_instances",
            _dispatchers_config("dispatcher_instance", "dispatcher_instance_18"),
        ):
            with app.test_client() as client:
                response = client.get(HEALTH_EXTERNAL_ENDPOINT)
                self.assertEqual(response.status_code, 200)
                data = json.loads(response.data)
                self.assertEqual(data["status"], Status.DEGRADED.value)
                self.assertEqual(
                    data["components"]["vhost1-queue1-consumers"]["status"],
                    Status.DOWN.value,
                )

    @patch(MOCK_TARGET)
    def test_consumers_api_error_degrades_the_platform(
        self, mock_get, mock_mongo_client
    ):
        mock_get.side_effect = self.create_mock_side_effect(queues_error=True)
        with patch.object(
            dispatcher,
            "dispatcher_instances",
            _dispatchers_config("dispatcher_instance", "dispatcher_instance_18"),
        ):
            with app.test_client() as client:
                data = json.loads(client.get(HEALTH_EXTERNAL_ENDPOINT).data)
                self.assertEqual(data["status"], Status.DEGRADED.value)
                self.assertEqual(
                    data["components"]["vhost1-consumers"]["status"],
                    Status.DOWN.value,
                )
                self.assertEqual(
                    data["perimeters"]["15-18"]["status"], Status.DEGRADED.value
                )
                self.assertEqual(
                    data["perimeters"]["15-18"]["routing"]["status"], Status.UP.value
                )
                self.assertEqual(data["perimeters"]["15-15"]["status"], Status.UP.value)

    @patch(MOCK_TARGET)
    def test_no_monitored_connection_leaves_the_status_unchanged(
        self, mock_get, mock_mongo_client
    ):
        # Even with the APIs reporting no running shovel and no consumer, nothing
        # is checked when no shovel nor queue is monitored
        mock_get.side_effect = self.create_mock_side_effect(
            shovel_status_response=[
                {"vhost": "other", "src_queue": "q", "blocked_status": "blocked"}
            ],
            queues_response=[{"vhost": "other", "name": "q", "consumers": 0}],
        )
        with (
            patch.object(hubex_partners, "SHOVELS_MAP", {}),
            patch.object(hubex_consumers, "QUEUES_MAP", {}),
            patch.object(
                dispatcher,
                "dispatcher_instances",
                _dispatchers_config("dispatcher_instance", "dispatcher_instance_18"),
            ),
        ):
            with app.test_client() as client:
                data = json.loads(client.get(HEALTH_EXTERNAL_ENDPOINT).data)
                self.assertEqual(data["status"], Status.UP.value)
                self.assertEqual(
                    data["perimeters"]["15-18"],
                    {
                        "status": Status.UP.value,
                        "routing": {"status": Status.UP.value},
                    },
                )

    @patch(MOCK_TARGET)
    def test_annuaire_healthcheck_error(
        self,
        mock_get,
        mock_mongo_client,
    ):
        mock_get.side_effect = self.create_mock_side_effect(annuaire_error=True)

        with patch.object(
            dispatcher,
            "dispatcher_instances",
            _dispatchers_config("dispatcher_instance", "dispatcher_instance_18"),
        ):
            with app.test_client() as client:
                response = client.get(HEALTH_INTERNAL_ENDPOINT)
                self.assertEqual(response.status_code, 200)
                data = json.loads(response.data)
                # The annuaire does not impact the platform status
                self.assertEqual(data["status"], Status.UP.value)
                self.assertEqual(
                    data["components"]["annuaire"]["status"], Status.DOWN.value
                )

    @parameterized.expand(
        [
            (Status.UP.value, Status.UP.value, Status.UP.value),
            (Status.DOWN.value, Status.DOWN.value, Status.UP.value),
            (Status.UNKNOWN.value, Status.DOWN.value, Status.UP.value),
        ]
    )
    @patch(MOCK_TARGET)
    def test_annuaire_healthcheck_status(
        self,
        annuaire_status,
        expected_annuaire_status,
        expected_global_status,
        mock_get,
        mock_mongo_client,
    ):
        mock_get.side_effect = self.create_mock_side_effect(
            annuaire_response={"status": annuaire_status}
        )

        with patch.object(
            dispatcher,
            "dispatcher_instances",
            _dispatchers_config("dispatcher_instance", "dispatcher_instance_18"),
        ):
            with app.test_client() as client:
                response = client.get(HEALTH_INTERNAL_ENDPOINT)
                self.assertEqual(response.status_code, 200)
                data = json.loads(response.data)
                self.assertEqual(data["status"], expected_global_status)
                self.assertEqual(
                    data["components"]["annuaire"]["status"], expected_annuaire_status
                )

    @parameterized.expand(
        [
            (
                {"status": "UP", "components": {}},
                {"status": "UP", "components": {}},
                {"status": "UP"},
                {"status": "UP"},
                "UP",
                "UP",
                "UP",
                "UP",
                "UP",
                "UP",
                "UP",
                "UP",
            ),
            (
                {"status": "UP", "components": {}},
                {"status": "DOWN", "components": {}},
                {"status": "DOWN"},
                {"status": "DOWN"},
                "DEGRADED",
                "UP",
                "UP",
                "DOWN",
                "DOWN",
                "DOWN",
                "UP",
                "UP",
            ),
        ]
    )
    @patch(MOCK_TARGET)
    def test_health_check_with_multiple_dispatchers(
        self,
        dispatcher1_response,
        dispatcher2_response,
        converter_response,
        annuaire_response,
        global_status,
        rabbitmq_status,
        dispatcher1_status,
        dispatcher2_status,
        converter_status,
        annuaire_status,
        shovel_status,
        mongodb_status,
        mock_get,
        mock_mongo_client,
    ):
        dispatcher1_name = "dispatcher1"
        dispatcher2_name = "dispatcher2"

        dispatcher_responses = {
            dispatcher1_name: dispatcher1_response,
            dispatcher2_name: dispatcher2_response,
        }

        def side_effect(url, **kwargs):
            for name, resp_data in dispatcher_responses.items():
                if name in url:
                    mock_response = requests.Response()
                    mock_response.status_code = 200
                    mock_response._content = json.dumps(resp_data).encode()
                    return mock_response
            return self.create_mock_side_effect(
                converter_response=converter_response,
                annuaire_response=annuaire_response,
            )(url, **kwargs)

        mock_get.side_effect = side_effect

        with patch.object(
            dispatcher,
            "dispatcher_instances",
            _dispatchers_config(dispatcher1_name, dispatcher2_name),
        ):
            with app.test_client() as client:
                response = client.get(HEALTH_INTERNAL_ENDPOINT)
                self.assertEqual(response.status_code, 200)
                data = json.loads(response.data)
                self.assertEqual(data["status"], global_status)
                self.assertEqual(
                    data["components"]["rabbitmq_server"]["status"], rabbitmq_status
                )
                self.assertEqual(
                    data["components"][dispatcher1_name]["status"], dispatcher1_status
                )
                self.assertEqual(
                    data["components"][dispatcher2_name]["status"], dispatcher2_status
                )
                self.assertEqual(
                    data["components"]["converter"]["status"], converter_status
                )
                self.assertEqual(
                    data["components"]["annuaire"]["status"], annuaire_status
                )
                self.assertEqual(
                    data["components"]["vhost1-queue1"]["status"], shovel_status
                )
                self.assertEqual(
                    data["components"]["mongodb"]["status"], mongodb_status
                )

    @patch(MOCK_TARGET)
    def test_external_health_check(
        self,
        mock_get,
        mock_mongo_client,
    ):
        mock_get.side_effect = self.create_mock_side_effect()

        with patch.object(
            dispatcher,
            "dispatcher_instances",
            _dispatchers_config("dispatcher_instance", "dispatcher_instance_18"),
        ):
            with app.test_client() as client:
                response = client.get(HEALTH_EXTERNAL_ENDPOINT)
                self.assertEqual(response.status_code, 200)
                data = json.loads(response.data)
                self.assertEqual(data["status"], Status.UP.value)
                self.assertEqual(len(data["components"]), 10)
                self.assertEqual(
                    data["components"]["dispatchers"]["status"], Status.UP.value
                )
                self.assertEqual(
                    data["components"]["vhost1-shovels"]["status"], Status.UP.value
                )
                self.assertEqual(
                    data["components"]["vhost1-consumers"]["status"], Status.UP.value
                )
                self.assertEqual(
                    data["components"]["rabbitmq_server"]["status"], Status.UP.value
                )
                self.assertEqual(
                    data["components"]["dispatcher_instance"]["status"],
                    Status.UP.value,
                )
                self.assertEqual(
                    data["components"]["converter"]["status"], Status.UP.value
                )
                self.assertEqual(
                    data["components"]["vhost1-queue1"]["status"], Status.UP.value
                )
                self.assertEqual(
                    data["components"]["mongodb"]["status"], Status.UP.value
                )
                self.assertNotIn("annuaire", data["components"].keys())
                self.assertEqual(
                    data["perimeters"],
                    {
                        "15-15": {"status": Status.UP.value},
                        "15-18": {
                            "status": Status.UP.value,
                            "routing": {"status": Status.UP.value},
                            "fire_connections": {
                                "fire_to_health": {"status": Status.UP.value},
                                "health_to_fire": {"status": Status.UP.value},
                            },
                        },
                    },
                )
                self.assertEqual(
                    data["technical"],
                    {
                        "rabbitmq": {"status": Status.UP.value},
                        "dispatcher": {"status": Status.UP.value},
                        "converter": {"status": Status.UP.value},
                        "persistence": {"status": Status.UP.value},
                    },
                )

    @patch(MOCK_TARGET)
    def test_update_metrics_before_scrapping_requests_are_made(
        self,
        mock_get,
        mock_mongo_client,
    ):
        mock_get.side_effect = self.create_mock_side_effect()

        with patch.object(
            dispatcher,
            "dispatcher_instances",
            _dispatchers_config("dispatcher1", "dispatcher2"),
        ):
            with app.test_client() as client:
                client.get("/metrics")

            called_urls = [call_args[0][0] for call_args in mock_get.call_args_list]

            # 7 calls for: converter, annuaire, rabbitmq, hubex queues, shovel status and the 2 dispatchers
            expected_numbers_of_requests = 7
            self.assertEqual(len(called_urls), expected_numbers_of_requests)
            self.assertIn(RABBITMQ_HEALTH_URL, called_urls)
            self.assertIn(CONVERTER_HEALTH_URL, called_urls)
            self.assertIn(ANNUAIRE_HEALTH_URL, called_urls)
            self.assertIn(SHOVEL_STATUS_URL, called_urls)
            self.assertIn(QUEUES_URL, called_urls)
            self.assertIn(_dispatcher_url("dispatcher1"), called_urls)
            self.assertIn(_dispatcher_url("dispatcher2"), called_urls)

    @patch("requests.get")
    def test_mongodb_healthcheck_up(
        self,
        mock_get,
        mock_mongo_client,
    ):
        mock_get.side_effect = self.create_mock_side_effect()

        with patch.object(
            dispatcher,
            "dispatcher_instances",
            _dispatchers_config("dispatcher_instance", "dispatcher_instance_18"),
        ):
            with app.test_client() as client:
                response = client.get(HEALTH_INTERNAL_ENDPOINT)
                self.assertEqual(response.status_code, 200)
                data = json.loads(response.data)
                self.assertEqual(
                    data["components"]["mongodb"]["status"], Status.UP.value
                )
                mock_mongo_client.return_value.admin.command.assert_called_with("ping")

    @patch("requests.get")
    def test_mongodb_healthcheck_error(
        self,
        mock_get,
        mock_mongo_client,
    ):
        mock_get.side_effect = self.create_mock_side_effect()
        mock_mongo_client.return_value.admin.command.side_effect = Exception(
            "MongoDB Error"
        )

        with patch.object(
            dispatcher,
            "dispatcher_instances",
            _dispatchers_config("dispatcher_instance", "dispatcher_instance_18"),
        ):
            with app.test_client() as client:
                response = client.get(HEALTH_INTERNAL_ENDPOINT)
                self.assertEqual(response.status_code, 200)
                data = json.loads(response.data)
                self.assertEqual(data["status"], Status.DOWN.value)
                self.assertEqual(
                    data["components"]["mongodb"]["status"], Status.DOWN.value
                )


if __name__ == "__main__":
    unittest.main()
