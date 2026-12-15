"""Send one command over Minecraft RCON (dev testing). usage: rcon.py PORT PASSWORD COMMAND..."""
import socket, struct, sys

def pkt(i, t, body):
    b = struct.pack("<ii", i, t) + body.encode() + b"\0\0"
    return struct.pack("<i", len(b)) + b

def read(s):
    n = struct.unpack("<i", s.recv(4))[0]
    data = b""
    while len(data) < n:
        data += s.recv(n - len(data))
    return data[8:-2].decode()

port, pw, cmd = int(sys.argv[1]), sys.argv[2], " ".join(sys.argv[3:])
s = socket.create_connection(("127.0.0.1", port))
s.sendall(pkt(1, 3, pw)); read(s)
s.sendall(pkt(2, 2, cmd)); print(read(s))
