"""Power draw from fake RAPL counters, GPU readings and a fake smart plug."""
import json
import threading
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

import pytest

from crunchometer.config import PowerConfig
from crunchometer.power import PowerError, PowerLog, PowerSampler, Rapl, read_meter

from . import fakes

SYSTEM = {"cpu": {"usage_percent": 50.0},
          "gpus": [{"name": "GPU A", "power_w": 200.0}, {"name": "GPU B", "power_w": 100.5}]}


def set_energy(root, zone, uj):
    Path(root, "class/powercap", f"intel-rapl:{zone}", "energy_uj").write_text(f"{uj}\n")


def test_rapl_measures_packages_only(tmp_path):
    fakes.make_rapl(tmp_path, 0, energy_uj=1_000_000)
    fakes.make_rapl(tmp_path, 1, name="psys", energy_uj=0)  # whole platform: left out
    fakes.make_rapl(tmp_path, 2, name="package-1", energy_uj=0)
    r = Rapl(tmp_path)
    assert [z.name for z in r.zones] == ["intel-rapl:0", "intel-rapl:2"]
    r.watts(now=100.0)
    set_energy(tmp_path, 0, 1_000_000 + 400_000_000)  # 400 J in 10 s
    set_energy(tmp_path, 2, 200_000_000)
    assert r.watts(now=110.0) == pytest.approx(60.0)
    assert r.tdp_watts() == pytest.approx(210.0)


def test_rapl_counter_wraps(tmp_path):
    fakes.make_rapl(tmp_path, 0, energy_uj=990, max_range_uj=1000)
    r = Rapl(tmp_path)
    r.watts(now=0.0)
    set_energy(tmp_path, 0, 10)  # 20 µJ after wrapping at 1000
    assert r.watts(now=1.0) == pytest.approx(20e-6)


def test_measured_cpu(tmp_path):
    fakes.make_rapl(tmp_path, 0, energy_uj=0)
    s = PowerSampler(PowerConfig(other_watts=30, psu_efficiency=0.9), sysfs_root=tmp_path)
    s.rapl._last = (s.rapl._last[0] - 10, s.rapl._last[1])  # pretend the prime was 10 s ago
    set_energy(tmp_path, 0, 450_000_000)
    p = s.sample(SYSTEM)
    assert p["cpu_source"] == "rapl" and p["cpu_w"] == pytest.approx(45.0, abs=0.5)
    assert p["gpu_w"] == 300.5
    assert p["source"] == "sensors"
    assert p["watts"] == pytest.approx((45 + 300.5 + 30) / 0.9, abs=1)
    assert p["notes"] == []


def test_unreadable_rapl_estimates_from_tdp(tmp_path):
    fakes.make_rapl(tmp_path, 0, energy_uj=None, tdp_uw=105_000_000)
    p = PowerSampler(PowerConfig(other_watts=0, psu_efficiency=1), sysfs_root=tmp_path).sample(SYSTEM)
    assert p["cpu_source"] == "load" and p["cpu_w"] == 52.5
    assert p["watts"] == 353.0
    assert "RAPL" in p["notes"][0]


def test_cpu_watts_beats_tdp(tmp_path):
    fakes.make_rapl(tmp_path, 0, energy_uj=None)
    p = PowerSampler(PowerConfig(cpu_watts=200), sysfs_root=tmp_path).sample(SYSTEM)
    assert p["cpu_w"] == 100.0


def test_no_cpu_sensor(tmp_path):
    p = PowerSampler(PowerConfig(other_watts=40, psu_efficiency=0.8), sysfs_root=tmp_path).sample(
        {"cpu": {"usage_percent": 99.0}, "gpus": [{"name": "Old card", "power_w": None}]})
    assert p["cpu_w"] is None and p["cpu_source"] is None
    assert p["watts"] == 50.0
    assert any("cpu_watts" in n for n in p["notes"])
    assert any("Old card" in n for n in p["notes"])


def test_fixed_watts_win(tmp_path):
    p = PowerSampler(PowerConfig(watts=420), sysfs_root=tmp_path).sample(SYSTEM)
    assert p["watts"] == 420 and p["source"] == "config"
    assert p["gpu_w"] == 300.5  # parts still reported


@pytest.fixture
def plug():
    """A fake smart plug serving whatever JSON the test puts in `reply`."""
    reply = {"body": b"{}"}

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *a): pass
        def do_GET(self):
            self.send_response(200)
            self.send_header("Content-Length", str(len(reply["body"])))
            self.end_headers()
            self.wfile.write(reply["body"])

    srv = HTTPServer(("127.0.0.1", 0), Handler)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    yield f"http://127.0.0.1:{srv.server_address[1]}/", reply
    srv.shutdown()


def test_meter_tasmota(plug, tmp_path):
    url, reply = plug
    reply["body"] = json.dumps({"StatusSNS": {"ENERGY": {"Power": 377}}}).encode()
    cfg = PowerConfig(meter_url=url, meter_field="StatusSNS.ENERGY.Power")
    p = PowerSampler(cfg, sysfs_root=tmp_path).sample(SYSTEM)
    assert p["watts"] == 377 and p["source"] == "meter"


def test_meter_list_index(plug):
    url, reply = plug
    reply["body"] = json.dumps({"meters": [{"power": 12.5}]}).encode()
    assert read_meter(url, "meters.0.power") == 12.5


def test_meter_bad_field_falls_back(plug, tmp_path):
    url, reply = plug
    reply["body"] = b'{"apower": "n/a"}'
    with pytest.raises(PowerError):
        read_meter(url, "apower")
    p = PowerSampler(PowerConfig(meter_url=url, meter_field="apower", other_watts=0, psu_efficiency=1),
                     sysfs_root=tmp_path).sample({"gpus": [{"power_w": 100.0}]})
    assert p["source"] == "sensors" and p["watts"] == 100.0
    assert any("Smart plug" in n for n in p["notes"])


def test_log_averages_per_minute(tmp_path):
    log = PowerLog(str(tmp_path / "p.json"), hours=1)
    for s in range(0, 30 * 60, 10):  # 15 minutes at 100 W, then 15 at 300 W, every 10 s
        log.add(100.0 if s < 15 * 60 else 300.0, now=s)
        if s == 9 * 60:
            assert log.average(now=s) is None  # under 10 minutes so far
    avg = log.average(now=30 * 60)
    assert avg["watts"] == pytest.approx(200, abs=10)
    assert avg["hours"] == pytest.approx(0.48, abs=0.02)


def test_log_window_and_restart(tmp_path):
    path = str(tmp_path / "p.json")
    log = PowerLog(path, hours=1)
    for s in range(0, 2 * 3600, 30):
        log.add(50.0 if s < 3600 else 150.0, now=s)
    log.save()
    again = PowerLog(path, hours=1)
    assert again.average(now=2 * 3600)["watts"] == pytest.approx(150, abs=3)  # first hour aged out


def test_corrupt_log_is_ignored(tmp_path):
    (tmp_path / "p.json").write_text("[not json")
    assert PowerLog(str(tmp_path / "p.json"), hours=1).average() is None
