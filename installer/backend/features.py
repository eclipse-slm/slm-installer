"""Features and settings the installer UI offers, and how a choice becomes input of the playbooks.

The list is data (features.yml and the files in INSTALLER_FEATURES_DIR), so an image built on this one offers its own
features without code. The playbooks read their settings from ENV_DIRECTORY: a choice is written to a private copy of
that directory, the files in the image stay unchanged.
"""

from __future__ import annotations

import os
import re
import secrets
import shutil
import string
import tempfile
from pathlib import Path
from typing import Any, Dict, Mapping, Optional

import yaml
from pydantic import BaseModel, ConfigDict, Field

ENV_DIRECTORY = "/env"
FEATURES_DIR = "/env/features.d"
MASK_TYPE = "password"
# Written unquoted into a YAML template by the Keycloak role, so only characters that are safe there
KEYCLOAK_PASSWORD_PATTERN = r"[A-Za-z][A-Za-z0-9._~!@%^*+=-]{7,}"
LOOPBACK_PATTERN = r"^(localhost|.+\.localhost|127(\.[0-9]+){3}|::1|\[::1\])\.?$"


class _Model(BaseModel):
    model_config = ConfigDict(extra="forbid")


class Option(_Model):
    value: str
    label: str


class Setting(_Model):
    id: str
    label: str
    hint: str = ""
    type: str = Field(default="text", pattern="^(text|password|url|select|switch)$")
    default: str = ""
    required: bool = False
    options: list[Option] = []
    pattern: str = ""
    env: list[str] = []
    path: Optional[str] = None


class Change(_Model):
    env: Dict[str, str] = {}
    vars: Dict[str, Any] = {}


class Feature(_Model):
    id: str
    group: str
    name: str
    description: str = ""
    default: bool = False
    required: bool = False
    requires: list[str] = []
    uses: list[str] = []
    on: Change = Change()
    off: Change = Change()
    settings: list[Setting] = []


class Block(_Model):
    id: str
    name: str
    description: str = ""
    settings: list[Setting]


class Catalog(_Model):
    variant: str = ""
    # Name of the last phase the UI shows, what an image built on this one installs after SLM runs in it
    lastPhase: str = ""
    features: list[Feature] = []
    blocks: list[Block] = []


class Account(_Model):
    username: str = Field(pattern=r"^[a-z0-9._-]{1,60}$")
    password: str = Field(min_length=1, repr=False)


class Selection(_Model):
    features: Dict[str, bool] = {}
    settings: Dict[str, str] = Field(default={}, repr=False)
    admin: Optional[Account] = None
    keycloakPassword: str = Field(default="", repr=False)


class InvalidSelection(ValueError):
    """The choice cannot be installed; errors maps the id of a feature or setting to the reason."""

    def __init__(self, errors: Dict[str, str]) -> None:
        super().__init__("; ".join(errors.values()))
        self.errors = errors


class UserText(str):
    """Text a person typed: written with the tag !unsafe, so that Ansible never evaluates it as a template."""


class _Tagged:
    """A scalar with a tag of Ansible (!unsafe, !vault) in an existing file, kept as it is."""

    def __init__(self, tag: str, value: str, style: Optional[str]) -> None:
        self.tag, self.value, self.style = tag, value, style


class _Loader(yaml.SafeLoader):
    pass


class _Dumper(yaml.SafeDumper):
    pass


def _construct_tagged(loader: _Loader, suffix: str, node: yaml.Node) -> _Tagged:
    if not isinstance(node, yaml.ScalarNode):
        raise yaml.constructor.ConstructorError(None, None, f"unsupported tag !{suffix}", node.start_mark)
    return _Tagged(f"!{suffix}", node.value, node.style)


_Loader.add_multi_constructor("!", _construct_tagged)
_Dumper.add_representer(_Tagged, lambda dumper, data: dumper.represent_scalar(data.tag, data.value, style=data.style))
_Dumper.add_representer(UserText, lambda dumper, data: dumper.represent_scalar("!unsafe", str(data), style='"'))


def merge(base: Mapping[str, Any], changes: Mapping[str, Any]) -> Dict[str, Any]:
    merged = dict(base)
    for key, value in changes.items():
        if isinstance(value, Mapping) and isinstance(merged.get(key), Mapping):
            merged[key] = merge(merged[key], value)
        else:
            merged[key] = value
    return merged


def _by_id(items: list[Any], more: list[Any]) -> list[Any]:
    result = {item.id: item for item in items}
    result.update({item.id: item for item in more})
    return list(result.values())


def load_catalog() -> Catalog:
    directory = Path(os.getenv("INSTALLER_FEATURES_DIR", FEATURES_DIR))
    catalog = Catalog()
    for file in [Path(__file__).with_name("features.yml"), *sorted(directory.glob("*.yml"))]:
        part = Catalog.model_validate(yaml.safe_load(file.read_text(encoding="utf-8")) or {})
        catalog = Catalog(
            variant=part.variant or catalog.variant,
            lastPhase=part.lastPhase or catalog.lastPhase,
            features=_by_id(catalog.features, part.features),
            blocks=_by_id(catalog.blocks, part.blocks),
        )
    _check_references(catalog)
    return catalog


def _check_references(catalog: Catalog) -> None:
    features = {feature.id for feature in catalog.features}
    blocks = {block.id for block in catalog.blocks}
    for feature in catalog.features:
        unknown = (set(feature.requires) - features) | (set(feature.uses) - blocks)
        if unknown:
            raise ValueError(f"Feature '{feature.id}' refers to unknown ids: {', '.join(sorted(unknown))}")


def _given(setting: Setting) -> str:
    """Value the installer was started with (environment of its container)."""
    return next((value for name in setting.env if (value := os.getenv(name, "").strip())), "")


def _preselected(feature: Feature) -> bool:
    """Whether a feature is selected at the start: as its variables are set in the container, otherwise its default."""
    given = {name: os.getenv(name, "").strip().lower() for name in feature.on.env}
    if not any(given.values()):
        return feature.default
    return all(given[name] == value.lower() for name, value in feature.on.env.items())


def _describe_setting(setting: Setting) -> Dict[str, Any]:
    given = _given(setting)
    secret = setting.type == MASK_TYPE
    return {
        **setting.model_dump(include={"id", "label", "hint", "type", "required", "options"}),
        "name": setting.env[0] if setting.env else (setting.path or ""),
        "default": "" if secret else (given or setting.default),
        # A secret is never sent to the browser, only that there is one
        "provided": secret and bool(given),
    }


def describe_catalog(catalog: Catalog) -> Dict[str, Any]:
    """The catalog as the UI needs it: without what a choice changes and without secrets."""
    return {
        "variant": catalog.variant,
        "lastPhase": catalog.lastPhase,
        "features": [
            {
                **feature.model_dump(
                    include={"id", "group", "name", "description", "required", "requires", "uses"}
                ),
                "default": _preselected(feature),
                "settings": [_describe_setting(setting) for setting in feature.settings],
            }
            for feature in catalog.features
        ],
        "blocks": [
            {
                **block.model_dump(include={"id", "name", "description"}),
                "settings": [_describe_setting(setting) for setting in block.settings],
            }
            for block in catalog.blocks
        ],
    }


def _nested(path: str, value: Any) -> Dict[str, Any]:
    for key in reversed(path.split(".")):
        value = {key: value}
    return value


def _invalid_value(setting: Setting, value: str) -> str:
    if "\n" in value or "\0" in value:
        return f"{setting.label}: line breaks are not allowed."
    if setting.type == "url" and not re.match(r"^https?://[^\s/]+", value):
        return f"{setting.label}: enter an address that starts with http:// or https://."
    if setting.type == "select" and value not in {option.value for option in setting.options}:
        return f"{setting.label}: unknown choice."
    if setting.type == "switch" and value not in {"true", "false"}:
        return f"{setting.label}: must be true or false."
    if setting.pattern and not re.fullmatch(setting.pattern, value):
        return f"{setting.label}: invalid value. {setting.hint}".rstrip()
    return ""


class Resolved(BaseModel):
    """Input of the playbooks for a choice."""

    env: Dict[str, str] = Field(default={}, repr=False)
    vars: Dict[str, Any] = Field(default={}, repr=False)
    generatedKeycloakPassword: str = Field(default="", repr=False)


def generate_password() -> str:
    alphabet = string.ascii_letters + string.digits
    return secrets.choice(string.ascii_letters) + "".join(secrets.choice(alphabet) for _ in range(23))


def resolve(catalog: Catalog, selection: Selection) -> Resolved:
    features = {feature.id: feature for feature in catalog.features}
    errors = {name: f"Unknown feature '{name}'." for name in selection.features if name not in features}
    selected = [
        feature for feature in catalog.features if feature.required or selection.features.get(feature.id, _preselected(feature))
    ]
    selected_ids = {feature.id for feature in selected}
    for feature in selected:
        for needed in feature.requires:
            if needed not in selected_ids:
                errors[feature.id] = f"{feature.name} needs {features[needed].name}."

    blocks = {block.id: block for block in catalog.blocks}
    used_blocks = dict.fromkeys(name for feature in selected for name in feature.uses)
    settings = [setting for feature in selected for setting in feature.settings]
    settings += [setting for name in used_blocks for setting in blocks[name].settings]

    env: Dict[str, str] = {}
    changes: Dict[str, Any] = {}
    # What is switched off first: a switch several features share stays on when one of them is selected
    for feature in catalog.features:
        if feature.id not in selected_ids:
            env.update(feature.off.env)
            changes = merge(changes, feature.off.vars)
    for feature in selected:
        env.update(feature.on.env)
        changes = merge(changes, feature.on.vars)

    for setting in settings:
        value = selection.settings.get(setting.id, "").strip() or _given(setting)
        if not value and setting.type != MASK_TYPE and setting.id not in selection.settings:
            value = setting.default
        if not value:
            if setting.required:
                errors[setting.id] = f"{setting.label} is missing."
            continue
        invalid = _invalid_value(setting, value)
        if invalid:
            errors[setting.id] = invalid
            continue
        env.update({name: value for name in setting.env})
        if setting.path:
            changes = merge(changes, _nested(setting.path, value == "true" if setting.type == "switch" else UserText(value)))

    if selection.keycloakPassword and not re.fullmatch(KEYCLOAK_PASSWORD_PATTERN, selection.keycloakPassword):
        errors["keycloakPassword"] = (
            "Keycloak password: at least 8 characters, starting with a letter; letters, digits and . _ ~ ! @ % ^ * + = -"
        )
    if errors:
        raise InvalidSelection(errors)

    generated = "" if selection.keycloakPassword else generate_password()
    changes = merge(changes, {"KEYCLOAK": {"ADMIN_PASSWORD": UserText(selection.keycloakPassword or generated)}})
    if selection.admin:
        changes["USERS"] = [
            {
                "USERNAME": UserText(selection.admin.username),
                "PASSWORD": UserText(selection.admin.password),
                "IS_PASSWORD_TEMPORARY": False,
                "FIRSTNAME": UserText(selection.admin.username),
                "LASTNAME": "Administrator",
                "EMAIL": UserText(f"{selection.admin.username}@slm.local"),
                "IS_ADMIN": True,
                "ROLES": ["slm-operator"],
            }
        ]
    return Resolved(env=env, vars=changes, generatedKeycloakPassword=generated)


def write_env_directory(changes: Mapping[str, Any], source: Optional[str] = None) -> str:
    """A copy of ENV_DIRECTORY with the changes merged into env.override.yml, readable by the owner only."""
    origin = Path(source or os.getenv("ENV_DIRECTORY") or ENV_DIRECTORY)
    target = Path(tempfile.mkdtemp(prefix="slm-installer-env-"))
    try:
        custom, override = origin / "env.custom.yml", origin / "env.override.yml"
        existing = yaml.load(override.read_text(encoding="utf-8"), Loader=_Loader) if override.is_file() else None
        files = {
            custom.name: custom.read_text(encoding="utf-8") if custom.is_file() else "{}\n",
            override.name: yaml.dump(merge(existing or {}, changes), Dumper=_Dumper, sort_keys=False, allow_unicode=True),
        }
        for name, content in files.items():
            descriptor = os.open(target / name, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
            with os.fdopen(descriptor, "w", encoding="utf-8") as handle:
                handle.write(content)
    except BaseException:
        shutil.rmtree(target, ignore_errors=True)
        raise
    return str(target)
