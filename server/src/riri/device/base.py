"""Device adapter protocol."""

from __future__ import annotations

from typing import Protocol

from riri.models import DeviceMode, DeviceStatus, NativeProgram


class DeviceUnavailable(Exception):
    """The device did not answer (timeout, offline, bad reply)."""


class DeviceAdapter(Protocol):
    """Synchronous device interface; call through `asyncio.to_thread`."""

    def read_status(self) -> DeviceStatus: ...

    def set_setpoint(self, temp: float) -> None: ...

    def set_mode(self, mode: DeviceMode) -> None: ...

    def set_power(self, on: bool) -> None: ...

    def set_child_lock(self, on: bool) -> None: ...

    def write_native_program(self, program: NativeProgram) -> bool:
        """Write the native program; False if unsupported / not stored."""
        ...

    def read_native_program(self) -> NativeProgram | None: ...
