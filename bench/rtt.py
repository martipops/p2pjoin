"""Measure TCP round-trip latency: an echo server, and a client doing N ping-pongs.

usage: rtt.py echo PORT
       rtt.py ping HOST PORT [ROUNDS] [SIZE]
"""
import socket, statistics, sys, threading, time

def echo(port):
    srv = socket.create_server(("127.0.0.1", port))
    def handle(c):
        c.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        while data := c.recv(65536):
            c.sendall(data)
        c.close()
    while True:
        c, _ = srv.accept()
        threading.Thread(target=handle, args=(c,), daemon=True).start()

def ping(host, port, rounds=500, size=64):
    t0 = time.perf_counter()
    s = socket.create_connection((host, port), timeout=30)
    s.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
    msg = b"x" * size
    s.sendall(msg); got = 0
    while got < size: got += len(s.recv(65536))
    first = (time.perf_counter() - t0) * 1000
    rtts = []
    for _ in range(rounds):
        t = time.perf_counter(); s.sendall(msg); got = 0
        while got < size: got += len(s.recv(65536))
        rtts.append((time.perf_counter() - t) * 1000)
    rtts.sort()
    q = lambda p: rtts[min(len(rtts) - 1, int(p * len(rtts)))]
    print(f"first byte (connect+1st rtt) {first:.1f} ms | rtt over {rounds}: p50 {q(.5):.3f} p95 {q(.95):.3f} p99 {q(.99):.3f} max {rtts[-1]:.3f} mean {statistics.mean(rtts):.3f} ms")

if __name__ == "__main__":
    if sys.argv[1] == "echo": echo(int(sys.argv[2]))
    else: ping(sys.argv[2], int(sys.argv[3]), *map(int, sys.argv[4:]))
