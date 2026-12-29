import subprocess
import sys
import time

import pytest
from fastapi.testclient import TestClient

from sofos import remote
from sofos.manager import DeviceManager
from sofos.server import create_app

SECRET = "s3creto-de-prueba"


@pytest.fixture
def make_client():
    def make(host="testclient"):
        app = create_app(DeviceManager([]), remote_token=SECRET)
        return TestClient(app, client=(host, 50000), follow_redirects=False)
    return make


def test_sin_token_no_entra(make_client):
    c = make_client()
    assert c.get("/api/devices").status_code == 401
    assert c.get("/").status_code == 401
    assert c.get("/api/devices", headers={"X-Sofos-Token": "otro"}).status_code == 401


def test_esta_mac_entra_sin_token(make_client):
    assert make_client("127.0.0.1").get("/api/devices").status_code == 200


def test_cabecera_y_cookie(make_client):
    c = make_client()
    assert c.get("/api/remote/ping", headers={"X-Sofos-Token": SECRET}).json() == {"sofos": True}
    c.cookies.set(remote.COOKIE, SECRET)
    assert c.get("/api/devices").status_code == 200


def test_enlace_con_t_deja_cookie_y_quita_el_token(make_client):
    c = make_client()
    r = c.get(f"/?t={SECRET}&x=1")
    assert r.status_code == 303
    assert r.headers["location"] == "/?x=1"
    assert SECRET not in r.headers["location"]
    assert f"{remote.COOKIE}={SECRET}" in r.headers["set-cookie"]
    assert c.get("/api/devices").status_code == 200  # la cookie quedó guardada


def test_sin_modo_red_no_hay_middleware():
    c = TestClient(create_app(DeviceManager([])))
    assert c.get("/api/devices").status_code == 200
    assert c.get("/api/remote").json()["enabled"] is False


def test_token_persistente(tmp_path, monkeypatch):
    monkeypatch.setattr(remote, "TOKEN_FILE", tmp_path / "t")
    first = remote.token()
    assert len(first) > 30 and remote.token() == first
    assert oct((tmp_path / "t").stat().st_mode)[-3:] == "600"


def test_el_anuncio_no_queda_huerfano(tmp_path):
    """Aunque maten a Sofos de golpe, lo que corre en segundo plano también termina."""
    pid_file = tmp_path / "pid"
    code = (
        "import time; from sofos import remote; "
        f"p = remote._run_while_alive(['/bin/sh', '-c', 'echo $$ > {pid_file}; exec sleep 60']); time.sleep(60)"
    )
    parent = subprocess.Popen([sys.executable, "-c", code])

    def alive(pid):
        return subprocess.run(["ps", "-p", pid], capture_output=True).returncode == 0

    def wait_for(condition):
        end = time.time() + 10
        while time.time() < end and not condition():
            time.sleep(0.05)
        return condition()

    try:
        assert wait_for(lambda: pid_file.exists() and pid_file.read_text().strip())
        pid = pid_file.read_text().strip()
        assert alive(pid)
    finally:
        parent.kill()
        parent.wait()
    assert wait_for(lambda: not alive(pid))
