#!/usr/bin/env python3
"""Bounded probes for the private loopback SSH fixture and emulator gateway."""
import socket
import subprocess
import sys
import time


def main():
    mode, port, duration, *device = sys.argv[1:]
    port = int(port)
    deadline = time.monotonic() + float(duration)

    def remaining():
        return max(0, deadline - time.monotonic())

    def pause():
        time.sleep(min(.1, remaining()))

    if mode == 'host':
        while remaining():
            try:
                with socket.create_connection(('127.0.0.1', port), timeout=min(.2, remaining())):
                    print('host SSH fixture listening (127.0.0.1)')
                    return 0
            except OSError:
                pause()
        print('host SSH listen deadline expired (127.0.0.1 fixture)', file=sys.stderr)
        return 1

    if mode != 'guest':
        raise ValueError('unknown readiness mode')

    adb, adb_port, serial = device
    prefix = [adb, '-H', '127.0.0.1', '-P', adb_port, '-s', serial, 'shell']

    def probe(args, budget):
        if budget <= 0:
            return None, 'deadline expired'
        try:
            result = subprocess.run(prefix + args, stdin=subprocess.DEVNULL,
                                    stdout=subprocess.DEVNULL, stderr=subprocess.PIPE,
                                    timeout=budget, check=False)
        except subprocess.TimeoutExpired:
            return None, 'adb command timed out'
        except OSError:
            return None, 'adb command could not start'
        if result.returncode == 0:
            return True, 'available'
        # Only report fixed labels. Raw route and command output may contain
        # environment details unrelated to the private fixture.
        for message, label in (
            (b'Network is unreachable', 'network unreachable'),
            (b'No route to host', 'no route to host'),
            (b'Connection refused', 'connection refused'),
            (b'Connection timed out', 'connection timed out'),
            (b'Permission denied', 'not permitted'),
            (b'Operation not permitted', 'not permitted'),
        ):
            if message in result.stderr:
                return False, label
        return False, 'command failed'

    tcp_status = 'not attempted'
    control_status = 'not attempted'

    # Keep the negative control bound and not listening, so it cannot be claimed
    # by another process while checking whether nc actually reports failure.
    with socket.socket() as control:
        control.bind(('127.0.0.1', 0))
        control_port = control.getsockname()[1]
        control_failed = False
        while remaining():
            negative, status = probe(['toybox', 'nc', '-z', '-w', '1', '10.0.2.2', str(control_port)],
                                     min(1, remaining()))
            if status != 'deadline expired':
                control_status = status
            if negative is False:
                control_failed = True
                positive, status = probe(['toybox', 'nc', '-z', '-w', '1', '10.0.2.2', str(port)],
                                         min(1, remaining()))
                if positive is True:
                    print('guest TCP fixture reachable (10.0.2.2)')
                    return 0
                if positive is not None or tcp_status == 'not attempted':
                    tcp_status = status
            pause()

    _, route_status = probe(['ip', 'route', 'get', '10.0.2.2'], 1)
    control_result = 'rejected a closed port' if control_failed else 'not verified'
    print(f'guest TCP readiness deadline expired; TCP probe {tcp_status}; route lookup {route_status}; '
          f'negative control {control_result} ({control_status})', file=sys.stderr)
    return 1


if __name__ == '__main__':
    sys.exit(main())
