"""How many watts this machine pulls from the wall, for the app's electricity cost.

In order of preference:

1. `watts` from the config: a number you measured with a plug-in meter.
2. `meter_url`: a smart plug's JSON status (Tasmota, Shelly and the like), read every poll.
3. Sensors: CPU package power from RAPL, GPU power from NVML/amdgpu, plus `other_watts`
   for the parts without a sensor, all divided by the PSU's efficiency.

Current kernels only let root read RAPL's energy counters. Without them the CPU's share
is estimated from its load: load x `cpu_watts`, or load x the TDP that RAPL reports.

A log of per-minute averages, saved between restarts, gives the average the app bills on.
"""

from __future__ import annotations

import json
import logging
import re
import threading
import time
import urllib.request
from pathlib import Path

from .config import PowerConfig
from .earnings import default_state_file
from .system import _read, _read_int

log = logging.getLogger("crunchometer")

# Don't report an average until it covers at least this many minutes.
MIN_MINUTES = 10
SAVE_EVERY_SECONDS = 10 * 60


def default_power_file() -> str:
    return str(Path(default_state_file()).with_name("power_samples.json"))


class PowerError(RuntimeError):
    pass


class Rapl:
    """CPU package energy counters under <sysfs>/class/powercap/intel-rapl:N (AMD Zen too)."""

    def __init__(self, sysfs_root: str | Path = "/sys"):
        # Top-level package zones only: core/uncore sub-zones are part of the package, psys
        # covers more than the CPU, and intel-rapl-mmio repeats package-0.
        zones = [z for z in Path(sysfs_root, "class/powercap").glob("intel-rapl:*")
                 if re.fullmatch(r"intel-rapl:\d+", z.name)
                 and (_read(z / "name") or "").startswith("package")]
        self.zones = sorted(zones, key=lambda z: int(z.name.split(":")[1]))
        self._last: tuple[float, list[int]] | None = None
        self.watts()  # prime, so the first real sample already has a reading to compare with

    def readable(self) -> bool:
        return bool(self.zones) and all(_read_int(z / "energy_uj") is not None for z in self.zones)

    def tdp_watts(self) -> float | None:
        total = sum(_read_int(z / "constraint_0_max_power_uw") or 0 for z in self.zones)
        return total / 1_000_000 if total > 0 else None

    def watts(self, now: float | None = None) -> float | None:
        """Average package watts since the previous call; None if unreadable or too soon."""
        now = time.monotonic() if now is None else now
        readings = [_read_int(z / "energy_uj") for z in self.zones]
        if not readings or None in readings:
            self._last = None
            return None
        prev, self._last = self._last, (now, readings)
        if prev is None or now - prev[0] < 0.5:
            return None
        joules = 0.0
        for zone, before, after in zip(self.zones, prev[1], readings):
            delta = after - before
            if delta < 0:  # the counter wrapped around
                delta += _read_int(zone / "max_energy_range_uj") or 0
                if delta < 0:
                    return None
            joules += delta / 1_000_000
        return joules / (now - prev[0])


def read_meter(url: str, field: str, timeout: float = 5) -> float:
    """Watts from a smart plug's JSON, e.g. field "StatusSNS.ENERGY.Power" for Tasmota."""
    try:
        with urllib.request.urlopen(url, timeout=timeout) as resp:
            value = json.loads(resp.read())
    except (OSError, ValueError) as exc:
        raise PowerError(f"can't read {url}: {exc}") from exc
    try:
        for key in field.split("."):
            value = value[int(key)] if isinstance(value, list) else value[key]
        if isinstance(value, bool):
            raise TypeError
        return float(value)
    except (KeyError, IndexError, TypeError, ValueError) as exc:
        raise PowerError(f"no number at '{field}' in the meter's reply") from exc


class PowerSampler:
    def __init__(self, cfg: PowerConfig, sysfs_root: str | Path = "/sys"):
        self.cfg = cfg
        self.rapl = Rapl(sysfs_root)

    def _cpu(self, system: dict | None, notes: list[str]) -> tuple[float | None, str | None]:
        measured = self.rapl.watts()
        if measured is not None:
            return measured, "rapl"
        full_load = self.cfg.cpu_watts or self.rapl.tdp_watts()
        usage = ((system or {}).get("cpu") or {}).get("usage_percent")
        if self.rapl.zones and not self.rapl.readable():
            notes.append("CPU watts are estimated from its load. "
                         "To measure them, let crunch-o-meter read RAPL (see the README).")
        if not full_load:
            notes.append("No CPU power sensor: set [power] cpu_watts to count the CPU.")
            return None, None
        if usage is None:
            return None, None
        return usage / 100 * full_load, "load"

    def sample(self, system: dict | None) -> dict:
        cfg = self.cfg
        notes: list[str] = []
        cpu_w, cpu_source = self._cpu(system, notes)
        gpu_w = 0.0
        for gpu in (system or {}).get("gpus") or []:
            if gpu.get("power_w") is None:
                notes.append(f"{gpu.get('name') or 'A GPU'} doesn't report its power draw.")
            else:
                gpu_w += gpu["power_w"]
        estimate = ((cpu_w or 0) + gpu_w + cfg.other_watts) / cfg.psu_efficiency

        watts, source = estimate, "sensors"
        if cfg.watts > 0:
            watts, source = cfg.watts, "config"
        elif cfg.meter_url:
            try:
                watts, source = read_meter(cfg.meter_url, cfg.meter_field), "meter"
            except PowerError as exc:
                notes.append(f"Smart plug: {exc}. Using the sensor estimate.")
        return {
            "watts": round(watts, 1),
            "source": source,
            "cpu_w": round(cpu_w, 1) if cpu_w is not None else None,
            "cpu_source": cpu_source,
            "gpu_w": round(gpu_w, 1),
            "other_w": cfg.other_watts,
            "psu_efficiency": cfg.psu_efficiency,
            "average": None,
            "notes": notes,
        }


class PowerLog:
    """Per-minute average watts over the last `hours`, saved so a restart keeps them."""

    def __init__(self, state_file: str, hours: float):
        self.path = Path(state_file).expanduser()
        self.window = hours * 3600
        self.minutes: list[tuple[float, float]] = []
        self._sum, self._count, self._started = 0.0, 0, None
        self._lock = threading.Lock()
        self._last_save = 0.0
        try:
            raw = json.loads(self.path.read_text())
            self.minutes = [(float(t), float(w)) for t, w in raw.get("minutes", [])]
        except FileNotFoundError:
            pass
        except (OSError, ValueError, TypeError, AttributeError) as exc:
            log.warning("Ignoring unreadable %s: %s", self.path, exc)

    def add(self, watts: float, now: float | None = None) -> None:
        now = time.time() if now is None else now
        with self._lock:
            if self._started is None:
                self._started = now
            self._sum += watts
            self._count += 1
            if now - self._started < 60:
                return
            self.minutes.append((now, self._sum / self._count))
            self._sum, self._count, self._started = 0.0, 0, now
            self.minutes = [m for m in self.minutes if m[0] >= now - self.window]
        if now - self._last_save >= SAVE_EVERY_SECONDS:
            self.save()

    def average(self, now: float | None = None) -> dict | None:
        """Mean watts over the window, or None until there are MIN_MINUTES of samples."""
        now = time.time() if now is None else now
        with self._lock:
            recent = [w for t, w in self.minutes if t >= now - self.window]
        if len(recent) < MIN_MINUTES:
            return None
        return {"watts": round(sum(recent) / len(recent), 1), "hours": round(len(recent) / 60, 2)}

    def save(self) -> None:
        with self._lock:
            data = {"minutes": [[round(t, 1), round(w, 1)] for t, w in self.minutes]}
        try:
            self.path.parent.mkdir(parents=True, exist_ok=True)
            tmp = self.path.with_suffix(".tmp")
            tmp.write_text(json.dumps(data))
            tmp.replace(self.path)
            self._last_save = time.time()
        except OSError as exc:
            log.warning("Couldn't save %s: %s", self.path, exc)
