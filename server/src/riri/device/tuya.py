"""tinytuya adapter driven by a configurable DP map."""

from __future__ import annotations

import logging
import threading
from typing import Any, Protocol

from riri.clock import Clock
from riri.config import TuyaDpMap
from riri.device.base import DeviceUnavailable
from riri.models import DeviceMode, DeviceStatus, NativeProgram

log = logging.getLogger(__name__)


class TuyaDevice(Protocol):
    """The subset of `tinytuya.Device` used here."""

    def status(self) -> dict[str, Any]: ...

    def set_value(self, index: int | str, value: Any) -> dict[str, Any] | None: ...


def _build_device(device_id: str, address: str, local_key: str, version: float,
                  timeout: float) -> TuyaDevice:
    import tinytuya

    dev = tinytuya.Device(device_id, address, local_key, version=version)
    dev.set_socketTimeout(timeout)
    dev.set_socketRetryLimit(1)
    return dev  # type: ignore[return-value]


class TuyaAdapter:
    """DeviceAdapter over the Tuya LAN protocol.

    Mode is reported OFF whenever the power DP is false.
    """

    def __init__(self, clock: Clock, dp_map: TuyaDpMap, *, device: TuyaDevice | None = None,
                 device_id: str = "", address: str = "", local_key: str = "",
                 version: float = 3.4, timeout: float = 5.0) -> None:
        self._clock = clock
        self._map = dp_map
        if device is None:
            if not (device_id and address and local_key):
                raise ValueError("TUYA_DEVICE_ID, TUYA_IP and TUYA_LOCAL_KEY are required")
            device = _build_device(device_id, address, local_key, version, timeout)
        self._dev = device
        self._lock = threading.Lock()
        self._dps: dict[str, Any] = {}

    # --- helpers -------------------------------------------------------------
    @staticmethod
    def _check(reply: dict[str, Any] | None) -> dict[str, Any]:
        if not isinstance(reply, dict):
            raise DeviceUnavailable("empty reply")
        if reply.get("Error") or reply.get("Err"):
            raise DeviceUnavailable(str(reply.get("Error") or reply.get("Err")))
        return reply

    def _set(self, dp: int, value: Any) -> None:
        with self._lock:
            try:
                reply = self._dev.set_value(dp, value)
            except (OSError, TimeoutError) as exc:
                raise DeviceUnavailable(str(exc)) from exc
            if reply is not None:
                self._check(reply)

    def _scale(self, value: float) -> int:
        return round(value * self._map.temp_scale)

    # --- DeviceAdapter -------------------------------------------------------
    def read_status(self) -> DeviceStatus:
        with self._lock:
            try:
                reply = self._check(self._dev.status())
            except (OSError, TimeoutError) as exc:
                raise DeviceUnavailable(str(exc)) from exc
            dps = reply.get("dps")
            if not isinstance(dps, dict):
                raise DeviceUnavailable("reply without dps")
            self._dps.update({str(k): v for k, v in dps.items()})
            cache = self._dps
        m = self._map

        def get(dp: int) -> Any:
            return cache.get(str(dp))

        temp, setpoint = get(m.current_temp), get(m.setpoint)
        if temp is None or setpoint is None:
            raise DeviceUnavailable("status missing temperature data")
        power = bool(get(m.power)) if get(m.power) is not None else True
        raw_mode = get(m.mode)
        program_value = m.mode_values.get("program", "program")
        if not power:
            mode = DeviceMode.OFF
        elif raw_mode == program_value:
            mode = DeviceMode.PROGRAM
        else:
            mode = DeviceMode.MANUAL
        return DeviceStatus(
            current_temp=float(temp) / m.temp_scale,
            setpoint=float(setpoint) / m.temp_scale,
            heating=bool(get(m.heating)),
            power=power,
            mode=mode,
            child_lock=bool(get(m.child_lock)),
            battery_low=bool(get(m.battery_low)),
            read_at=self._clock.now(),
        )

    def set_setpoint(self, temp: float) -> None:
        self._set(self._map.setpoint, self._scale(temp))

    def set_mode(self, mode: DeviceMode) -> None:
        if mode is DeviceMode.OFF:
            self._set(self._map.power, False)
            return
        key = "program" if mode is DeviceMode.PROGRAM else "manual"
        self._set(self._map.mode, self._map.mode_values.get(key, key))

    def set_power(self, on: bool) -> None:
        self._set(self._map.power, on)

    def set_child_lock(self, on: bool) -> None:
        self._set(self._map.child_lock, on)

    def write_native_program(self, program: NativeProgram) -> bool:
        log.warning("Native program DP %s encoding unknown: not written", self._map.program)
        return False

    def read_native_program(self) -> NativeProgram | None:
        return None
