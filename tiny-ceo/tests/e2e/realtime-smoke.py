"""Opt-in CDC Compose: compare two guest WebSockets using real committed events."""
import base64
import hashlib
import os
import select
import socket
import time
from urllib.parse import urlsplit
from smoke import Office, ORIGIN

EXPECTED = b'{"type":"office_changed"}'


def cookie(office):
    return "; ".join(c.name + "=" + c.value for c in office.jar)


def handshake(office, origin=ORIGIN, token_cookie=None):
    parsed = urlsplit(ORIGIN)
    assert parsed.scheme == "http", "Local private test only"
    conn = socket.create_connection((parsed.hostname, parsed.port or 80), timeout=5)
    key = base64.b64encode(os.urandom(16)).decode()
    request = (
        f"GET /events HTTP/1.1\r\nHost: {parsed.netloc}\r\n"
        f"Origin: {origin}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
        f"Sec-WebSocket-Version: 13\r\nSec-WebSocket-Key: {key}\r\n"
        f"Cookie: {token_cookie if token_cookie is not None else cookie(office)}\r\n\r\n")
    conn.sendall(request.encode())
    headers = bytearray()
    while not headers.endswith(b"\r\n\r\n"):
        chunk = conn.recv(1)
        if not chunk or len(headers) >= 16384:
            conn.close()
            raise AssertionError("Invalid upgrade response")
        headers.extend(chunk)
    status = int(headers.split(b" ", 2)[1])
    if status != 101:
        conn.close()
        return status, None
    accept = base64.b64encode(hashlib.sha1((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").encode()).digest())
    assert accept.lower() in headers.lower(), "Invalid WebSocket accept"
    return status, conn


def exact(conn, n):
    data = b""
    while len(data) < n:
        chunk = conn.recv(n - len(data))
        if not chunk:
            raise AssertionError("Socket closed before message")
        data += chunk
    return data


def read_text(conn, timeout):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        remaining = deadline - time.monotonic()
        if not select.select([conn], [], [], remaining)[0]:
            return None
        conn.settimeout(remaining)
        first, length = exact(conn, 2)
        assert length < 126, "Only short final frames expected"
        payload = exact(conn, length)
        if first == 0x89:  # Ping: client frames must be masked.
            mask = os.urandom(4)
            masked = bytes(v ^ mask[i % 4] for i, v in enumerate(payload))
            conn.sendall(bytes([0x8A, length | 0x80]) + mask + masked)
            continue
        assert first == 0x81, f"Unexpected opcode: {first}"
        return payload
    return None


def await_revoked_close(conn, timeout=20):
    # Server must close a socket with a retired office cookie on periodic revalidation.
    # Receiving *any* application frame after reset is a failure.
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        remaining = deadline - time.monotonic()
        if not select.select([conn], [], [], remaining)[0]:
            break
        conn.settimeout(remaining)
        head = conn.recv(1)
        if not head:  # connection closed by server
            return
        opcode, length = head[0], exact(conn, 1)[0]
        assert length < 126
        payload = exact(conn, length)
        if opcode == 0x88:
            return
        if opcode == 0x89:
            mask = os.urandom(4)
            masked = bytes(v ^ mask[i % 4] for i, v in enumerate(payload))
            conn.sendall(bytes([0x8A, length | 0x80]) + mask + masked)
            continue
        raise AssertionError("Revoked office received an application frame")
    raise AssertionError("Revoked office WebSocket did not close")


def notice(conn, timeout=10):
    assert read_text(conn, timeout) == EXPECTED


def open_ready(office):
    # CDC connection assignment may take a few seconds. Respect ingress retry budgets.
    for _ in range(5):
        status, conn = handshake(office)
        if status == 101:
            return conn
        assert status == 503, status
        time.sleep(7)
    raise AssertionError("CDC stream did not become ready")


def main():
    first, second = Office(), Office()
    status, _ = handshake(first, origin="https://wrong.example")
    assert status == 403
    a = open_ready(first)
    b = open_ready(second)
    try:
        first.recruit()
        notice(a)
        # Another visitor's changes must not invalidate this visitor's office.
        assert read_text(b, 1.5) is None, "Unexpected cross-guest frame"
        second.recruit()
        notice(b)
        assert len(first.snapshot()["birbs"]) == 1
        assert len(second.snapshot()["birbs"]) == 1

        # Rotate the actual guest office cookie. The stale socket must not see
        # any application frame for the replacement workspace, and must close.
        retired_cookie = cookie(first)
        assert first.post("/api/v1/guest-sessions/reset", {"confirm": True})["ok"]
        assert cookie(first) != retired_cookie
        assert first.snapshot()["birbs"] == []
        status, _ = handshake(first, token_cookie=retired_cookie)
        assert status == 401, f"Retired cookie upgrade returned {status}"
        replacement = open_ready(first)
        try:
            first.recruit()
            notice(replacement)
            await_revoked_close(a)
            assert len(first.snapshot()["birbs"]) == 1
        finally:
            replacement.close()
        print("PASS: scoped real CDC WebSocket notifications, guest reset revocation and isolated GraphQL refresh")
    finally:
        a.close()
        b.close()


if __name__ == "__main__":
    main()
