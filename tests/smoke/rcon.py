#!/usr/bin/env python3
"""Tiny Minecraft RCON client used by the YABM smoke test (stdlib only)."""
import argparse
import socket
import struct
import sys


def pack_packet(request_id, packet_type, body):
    payload = body.encode("utf-8") + b"\x00\x00"
    return struct.pack("<iii", len(payload) + 8, request_id, packet_type) + payload


def recv_exact(sock, count):
    buf = b""
    while len(buf) < count:
        chunk = sock.recv(count - len(buf))
        if not chunk:
            raise ConnectionError("RCON connection closed")
        buf += chunk
    return buf


def recv_packet(sock):
    length = struct.unpack("<i", recv_exact(sock, 4))[0]
    data = recv_exact(sock, length)
    request_id, packet_type = struct.unpack("<ii", data[:8])
    body = data[8:-2].decode("utf-8", "replace")
    return request_id, packet_type, body


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=25576)
    parser.add_argument("--password", required=True)
    parser.add_argument("commands", nargs="+")
    args = parser.parse_args()

    sock = socket.create_connection((args.host, args.port), timeout=10)
    sock.sendall(pack_packet(1, 3, args.password))
    while True:
        request_id, packet_type, _ = recv_packet(sock)
        if packet_type == 2:
            if request_id == -1:
                print("RCON authentication failed", file=sys.stderr)
                return 1
            break

    for command in args.commands:
        sock.sendall(pack_packet(2, 2, command))
        parts = []
        sock.settimeout(1.0)
        while True:
            try:
                _, packet_type, body = recv_packet(sock)
            except socket.timeout:
                break
            except ConnectionError:
                break
            if packet_type == 0:
                parts.append(body)
        text = "".join(parts)
        if text:
            print(text)
    sock.close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
