package lab.http3;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/// Stands between the client and the UDP port of Nginx. Closed, it swallows every packet without an
/// answer, like a firewall. `rebind` gives every client a new source port towards Nginx, like a
/// router that forgot the old one.
class UdpGate {
  private final InetAddress local = InetAddress.getLoopbackAddress();
  private final Map<SocketAddress, DatagramSocket> towardsServer = new ConcurrentHashMap<>();
  private final DatagramSocket front;
  private final int target;
  private volatile boolean open;

  UdpGate(int port, boolean open) throws IOException {
    this.front = new DatagramSocket(new InetSocketAddress(local, port));
    this.target = port + 1000;
    this.open = open;
    Thread.startVirtualThread(this::fromClients);
  }

  void open() {
    open = true;
  }

  /// The old sockets stay open, so answers that are already on their way still arrive.
  void rebind() {
    towardsServer.clear();
  }

  private void fromClients() {
    var packet = new DatagramPacket(new byte[65535], 65535);
    while (true) {
      try {
        packet.setLength(65535);
        front.receive(packet);
        if (!open) continue;
        var client = packet.getSocketAddress();
        towardsServer
            .computeIfAbsent(client, this::connect)
            .send(new DatagramPacket(packet.getData(), packet.getLength(), local, target));
      } catch (IOException e) {
        // a lost packet, QUIC sends it again
      }
    }
  }

  private DatagramSocket connect(SocketAddress client) {
    try {
      var socket = new DatagramSocket(new InetSocketAddress(local, 0));
      Thread.startVirtualThread(() -> fromServer(socket, client));
      return socket;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private void fromServer(DatagramSocket socket, SocketAddress client) {
    var packet = new DatagramPacket(new byte[65535], 65535);
    while (true) {
      try {
        packet.setLength(65535);
        socket.receive(packet);
        front.send(new DatagramPacket(packet.getData(), packet.getLength(), client));
      } catch (IOException e) {
        // a lost packet, QUIC sends it again
      }
    }
  }
}
