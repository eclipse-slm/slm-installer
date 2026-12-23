from __future__ import annotations

import pytest
from fastapi import FastAPI, WebSocket
from fastapi.testclient import TestClient
from starlette.websockets import WebSocketDisconnect

from backend.local_ui import LocalUiMiddleware

app = FastAPI()
app.add_middleware(LocalUiMiddleware)


@app.post("/action")
async def action() -> dict[str, bool]:
    return {"ok": True}


@app.websocket("/stream")
async def stream(websocket: WebSocket) -> None:
    await websocket.accept()
    await websocket.close()


client = TestClient(app)


@pytest.mark.parametrize(
    "headers",
    [
        {"Host": "localhost:6060"},
        {"Host": "localhost:6060", "Origin": "http://localhost:6060"},
        {"Host": "10.0.0.5:6060", "Origin": "http://10.0.0.5:6060"},
        {"Host": "[::1]:6060", "Origin": "http://[::1]:6060"},
        {"Host": "SLM.example:6060", "Origin": "http://slm.example:6060"},
        {"Host": "alias:6060", "Origin": "http://alias:6060"},
    ],
)
def test_accepts_installer_ui(monkeypatch: pytest.MonkeyPatch, headers: dict[str, str]) -> None:
    monkeypatch.setenv("SLM_HOSTNAME", "slm.example")
    monkeypatch.setenv("INSTALLER_UI_ALLOWED_HOSTS", "other, alias")
    response = client.post("/action", headers=headers)
    assert response.status_code == 200
    assert "access-control-allow-origin" not in response.headers


@pytest.mark.parametrize(
    "headers",
    [
        {"Host": "localhost:6060", "Origin": "https://other.example"},
        {"Host": "localhost:6060", "Origin": "http://localhost:3000"},
        {"Host": "localhost:6060", "Origin": "null"},
        {"Host": "localhost:6060", "Sec-Fetch-Site": "cross-site"},
        {"Host": "other.example:6060", "Origin": "http://other.example:6060"},
        {"Host": "other.example:6060"},
    ],
)
def test_rejects_other_pages(monkeypatch: pytest.MonkeyPatch, headers: dict[str, str]) -> None:
    monkeypatch.delenv("SLM_HOSTNAME", raising=False)
    monkeypatch.delenv("INSTALLER_UI_ALLOWED_HOSTS", raising=False)
    assert client.post("/action", headers=headers).status_code == 403
    with pytest.raises(WebSocketDisconnect):
        with client.websocket_connect("/stream", headers=headers):
            pass


def test_accepts_stream_of_installer_ui() -> None:
    headers = {"Host": "localhost:6060", "Origin": "http://localhost:6060"}
    with client.websocket_connect("/stream", headers=headers) as websocket:
        with pytest.raises(WebSocketDisconnect) as closed:
            websocket.receive_text()
    assert closed.value.code == 1000
