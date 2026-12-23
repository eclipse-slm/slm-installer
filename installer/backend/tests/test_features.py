from __future__ import annotations

import stat
from pathlib import Path

import pytest
import yaml
from fastapi.testclient import TestClient

from backend import main
from backend.features import (
    Catalog,
    Change,
    Feature,
    InvalidSelection,
    Selection,
    describe_catalog,
    load_catalog,
    resolve,
    write_env_directory,
)

CATALOG = Catalog.model_validate(
    {
        "features": [
            {
                "id": "chat",
                "group": "AI",
                "name": "Chat",
                "requires": ["server"],
                "uses": ["llm"],
                "on": {"env": {"AI": "true", "CHAT": "true"}},
                "off": {"env": {"AI": "false", "CHAT": "false"}},
            },
            {
                "id": "server",
                "group": "AI",
                "name": "Server",
                "on": {"env": {"AI": "true"}},
                "off": {"env": {"AI": "false"}, "vars": {"SERVER": {"ENABLED": False}}},
                "settings": [{"id": "write", "label": "Changes", "type": "switch", "default": "false", "env": ["WRITE"]}],
            },
        ],
        "blocks": [
            {
                "id": "llm",
                "name": "Language model",
                "settings": [
                    {"id": "key", "label": "API key", "type": "password", "required": True, "env": ["KEY_A", "KEY_B"]},
                    {"id": "url", "label": "Address", "type": "url", "default": "https://llm.example", "env": ["URL"]},
                    {"id": "model", "label": "Model", "path": "LLM.MODEL"},
                ],
            }
        ],
    }
)
CHAT = {"chat": True, "server": True}


def load(text: str):
    """Reads the file the way Ansible does, with !unsafe as plain text."""

    class Loader(yaml.SafeLoader):
        pass

    Loader.add_constructor("!unsafe", lambda loader, node: loader.construct_scalar(node))
    return yaml.load(text, Loader=Loader)


def test_shared_switch_stays_on_when_one_of_its_features_is_selected():
    resolved = resolve(CATALOG, Selection(features={"chat": False, "server": True}))

    assert resolved.env == {"AI": "true", "CHAT": "false", "WRITE": "false"}


def test_shared_setting_sets_all_its_variables():
    resolved = resolve(CATALOG, Selection(features=CHAT, settings={"key": "s3cret", "model": "m"}))

    assert (resolved.env["KEY_A"], resolved.env["KEY_B"], resolved.env["URL"]) == ("s3cret", "s3cret", "https://llm.example")
    assert resolved.vars["LLM"]["MODEL"] == "m"


def test_missing_and_invalid_settings_are_reported_together():
    with pytest.raises(InvalidSelection) as error:
        resolve(CATALOG, Selection(features=CHAT, settings={"url": "llm.example"}, keycloakPassword="short"))

    assert set(error.value.errors) == {"key", "url", "keycloakPassword"}


def test_settings_of_features_that_are_not_selected_are_not_needed_and_not_used():
    resolved = resolve(CATALOG, Selection(features={}, settings={"key": "left over"}))

    assert "KEY_A" not in resolved.env
    assert resolved.vars["SERVER"] == {"ENABLED": False}


def test_feature_without_the_one_it_needs_is_rejected():
    with pytest.raises(InvalidSelection, match="Chat needs Server"):
        resolve(CATALOG, Selection(features={"chat": True}, settings={"key": "k"}))


def test_unknown_feature_is_rejected():
    with pytest.raises(InvalidSelection, match="Unknown feature"):
        resolve(CATALOG, Selection(features={"other": True}))


def test_secret_the_installer_was_started_with_is_used_but_not_shown(monkeypatch):
    monkeypatch.setenv("KEY_A", "from-environment")

    assert resolve(CATALOG, Selection(features=CHAT)).env["KEY_B"] == "from-environment"
    described = describe_catalog(CATALOG)
    assert described["blocks"][0]["settings"][0]["provided"] is True
    assert "from-environment" not in str(described)


def test_keycloak_password_is_generated_when_left_empty():
    first, second = resolve(CATALOG, Selection()), resolve(CATALOG, Selection())

    assert len(first.generatedKeycloakPassword) == 24
    assert first.generatedKeycloakPassword != second.generatedKeycloakPassword
    assert first.vars["KEYCLOAK"]["ADMIN_PASSWORD"] == first.generatedKeycloakPassword
    assert resolve(CATALOG, Selection(keycloakPassword="Chosen-123")).generatedKeycloakPassword == ""


def test_secrets_do_not_show_up_in_representations():
    selection = Selection(features=CHAT, settings={"key": "s3cret"}, admin={"username": "admin", "password": "s3cret"})

    assert "s3cret" not in repr(selection) + repr(resolve(CATALOG, selection))


def test_env_directory_keeps_the_existing_override_and_never_evaluates_typed_text(tmp_path: Path):
    (tmp_path / "env.custom.yml").write_text("UI: {IMAGE: custom}\n")
    (tmp_path / "env.override.yml").write_text(
        "KEYCLOAK: {REALM: '{{ realm }}', ADMIN_PASSWORD: old}\nTOKEN: !unsafe 'a{{b'\n"
    )
    resolved = resolve(CATALOG, Selection(features=CHAT, settings={"key": "k", "model": "{{ lookup('env', 'HOME') }}"}))

    directory = Path(write_env_directory(resolved.vars, str(tmp_path)))
    text = (directory / "env.override.yml").read_text()

    assert load(text)["KEYCLOAK"] == {"REALM": "{{ realm }}", "ADMIN_PASSWORD": resolved.generatedKeycloakPassword}
    assert load(text)["TOKEN"] == "a{{b"
    assert "MODEL: !unsafe" in text
    assert "REALM: !unsafe" not in text
    assert (directory / "env.custom.yml").read_text() == "UI: {IMAGE: custom}\n"
    assert stat.S_IMODE((directory / "env.override.yml").stat().st_mode) == 0o600
    assert stat.S_IMODE(directory.stat().st_mode) == 0o700


def test_files_in_the_features_directory_extend_the_catalog(tmp_path: Path, monkeypatch):
    (tmp_path / "more.yml").write_text(
        "variant: Special\nfeatures:\n  - {id: extra, group: Devices, name: Extra}\n  - {id: docs, group: General, name: Other}\n"
    )
    monkeypatch.setenv("INSTALLER_FEATURES_DIR", str(tmp_path))

    catalog = load_catalog()

    assert catalog.variant == "Special"
    assert [feature.id for feature in catalog.features] == ["docs", "grafana", "irs", "catalog", "driver-tcpip", "extra"]
    assert catalog.features[0].name == "Other"


def test_tcpip_driver_is_added_to_the_drivers_of_the_override_file(tmp_path: Path):
    (tmp_path / "env.override.yml").write_text(
        "RESOURCE_MANAGEMENT: {DRIVERS: {ENABLED: true, COMPOSE_DEFINITION: {services: {other: {image: other}}}}}\n"
    )
    targets = "192.168.1.0/24, 10.0.0.5"
    resolved = resolve(load_catalog(), Selection(features={"driver-tcpip": True}, settings={"tcpipScanTargets": targets}))

    drivers = load((Path(write_env_directory(resolved.vars, str(tmp_path))) / "env.override.yml").read_text())[
        "RESOURCE_MANAGEMENT"
    ]["DRIVERS"]

    assert drivers["ENABLED"] is True
    services = drivers["COMPOSE_DEFINITION"]["services"]
    assert services["other"] == {"image": "other"}
    assert services["driver-tcpip"]["environment"] == {
        "GRPC_SERVER_ENDPOINT_ADDRESS": "driver-tcpip",
        "GRPC_REGISTRY_ADDRESS": "driver-registry:50051",
        "SCAN_TARGETS": targets,
    }


def test_drivers_stay_as_configured_without_the_tcpip_driver():
    assert "RESOURCE_MANAGEMENT" not in resolve(load_catalog(), Selection()).vars


@pytest.mark.parametrize(
    "targets", ["", "192.168.1.0/33", "10.0.0.0/8", "192.168.1.256", "192.168.1", "plant-1", "fd00::/64", "10.0.0.1 10.0.0.2"]
)
def test_networks_the_tcpip_driver_cannot_scan_are_rejected(targets):
    with pytest.raises(InvalidSelection) as error:
        resolve(load_catalog(), Selection(features={"driver-tcpip": True}, settings={"tcpipScanTargets": targets}))

    assert set(error.value.errors) == {"tcpipScanTargets"}


@pytest.fixture
def client(monkeypatch, tmp_path):
    monkeypatch.setenv("INSTALL_DIRECTORY", str(tmp_path))
    monkeypatch.setattr(main, "_count_docker_objects", lambda kind, project: 0)
    monkeypatch.setattr(main, "_ensure_container_hostname_mapping", lambda hostname: None)
    monkeypatch.setattr(main, "job_manager", main.JobManager())
    with TestClient(main.app, base_url="http://localhost") as test_client:
        yield test_client


class Runner:
    def __init__(self) -> None:
        self.files = ""
        self.env: dict[str, str] = {}

    def run(self, options, emit, on_process_started=None) -> int:
        self.env = options.execution_env
        self.files = (Path(self.env["ENV_DIRECTORY"]) / "env.override.yml").read_text() if "ENV_DIRECTORY" in self.env else ""
        return 0


def install(client, monkeypatch, **body):
    runner = Runner()
    monkeypatch.setattr(main, "create_runner", lambda: runner)
    response = client.post("/api/install", json={"slmHostname": "slm.example", "slmIp": "10.0.0.5", **body})
    if response.status_code == 201:
        for _ in range(200):
            if client.get("/api/job").json()["status"] in ("successful", "failed"):
                break
            main.threading.Event().wait(0.02)
    return response, runner


def test_install_hands_the_choice_to_the_playbook_and_removes_it_afterwards(client, monkeypatch):
    selection = {"features": {"docs": False}, "admin": {"username": "boss", "password": "s3cret-value"}}
    response, runner = install(client, monkeypatch, selection=selection)

    assert response.status_code == 201
    written = load(runner.files)
    assert written["DOCS"] == {"ENABLED": False}
    assert (written["USERS"][0]["USERNAME"], written["USERS"][0]["PASSWORD"]) == ("boss", "s3cret-value")
    main.threading.Event().wait(0.1)
    assert not Path(runner.env["ENV_DIRECTORY"]).exists()
    assert "s3cret-value" not in client.get("/api/logs").text + str(main.job_manager.get_latest_job().to_dict())


def test_generated_password_is_handed_out_once(client, monkeypatch):
    assert client.post("/api/generated-password").status_code == 409
    install(client, monkeypatch, selection={})

    assert len(client.post("/api/generated-password").json()["keycloakPassword"]) == 24
    assert client.post("/api/generated-password").json()["keycloakPassword"] == ""


def test_install_without_a_selection_uses_the_defaults_of_the_playbooks(client, monkeypatch):
    response, runner = install(client, monkeypatch)

    assert response.status_code == 201
    assert "ENV_DIRECTORY" not in runner.env


@pytest.mark.parametrize("hostname", ["localhost", "127.0.0.1", "slm.localhost"])
def test_loopback_host_name_is_rejected(client, monkeypatch, hostname):
    response = client.post("/api/install", json={"slmHostname": hostname, "slmIp": "10.0.0.5"})

    assert response.status_code == 422
    assert "slmHostname" in response.json()["detail"]


def test_installation_shows_the_address_but_no_secret(client, monkeypatch, tmp_path):
    (tmp_path / "env.yml").write_text("SLM_HOSTNAME: slm.example\nSLM_VERSION: 1.6.0\nKEYCLOAK: {ADMIN_PASSWORD: secret}\n")

    assert client.get("/api/installation").json() == {
        "installed": False,
        "containers": 0,
        "volumes": 0,
        "slmHostname": "slm.example",
        "slmVersion": "1.6.0",
        "generatedPasswordAvailable": False,
    }


def test_unknown_field_of_a_selection_is_rejected(client):
    response = client.post(
        "/api/install",
        json={
            "slmHostname": "slm.example.com",
            "slmIp": "10.0.0.5",
            "logLevel": "standard",
            "selection": {"username": "admin", "password": "secret"},
        },
    )
    assert response.status_code == 422


def test_switches_start_as_the_installer_was_started(monkeypatch):
    feature = Feature(id="f", group="g", name="F", on=Change(env={"SW_A": "true", "SW_B": "true"}))
    catalog = Catalog(features=[feature])

    def preselected():
        return describe_catalog(catalog)["features"][0]["default"]

    assert preselected() is False
    monkeypatch.setenv("SW_A", "true")
    monkeypatch.setenv("SW_B", "false")
    assert preselected() is False
    monkeypatch.setenv("SW_B", "True")
    assert preselected() is True


def test_installation_tells_whether_the_generated_password_is_still_available(client, monkeypatch):
    assert client.get("/api/installation").json()["generatedPasswordAvailable"] is False
    install(client, monkeypatch, selection={})
    assert client.get("/api/installation").json()["generatedPasswordAvailable"] is True
    client.post("/api/generated-password")
    assert client.get("/api/installation").json()["generatedPasswordAvailable"] is False
