package com.vanvatcorporation.doubleclips.live;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.StandardProtocolFamily;
import java.net.StandardSocketOptions;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Finding hosted projects on the local network without typing an address: standard DNS service discovery over multicast DNS (what Bonjour on
 * Apple devices and NsdManager on Android speak), service type {@code _doubleclips._tcp}. Only as much of it as is needed, so no library.
 *
 * <p>It is a convenience: some networks do not pass these messages on, and then the address is typed. What is announced (project name, the
 * host's name, the address) can be seen by everybody on the network; the join code is never in it.
 */
final class LanDiscovery {
    private LanDiscovery() {}

    static final String SERVICE = "_doubleclips._tcp.local";
    private static final int PORT = 5353, A = 1, PTR = 12, TXT = 16, SRV = 33, ANY = 255;
    private static final InetSocketAddress GROUP = new InetSocketAddress("224.0.0.251", PORT);

    /** A hosted project somebody announced. All of it is their word: text to show, an address to try. */
    record Found(String id, String project, String host, String address) {}

    private record Record(String name, int type, Map<String, String> txt, String target, int port, Inet4Address address) {}

    // ---- announcing ----------------------------------------------------------------------------------------

    /** Announces a project until closed. Never fails: without it, guests type the address. */
    static Advert advertise(String id, String project, String host, int port) { return new Advert(id, project, host, port); }

    static final class Advert implements AutoCloseable {
        private final String instance, target;
        private final Map<String, String> txt = new java.util.LinkedHashMap<>();
        private final int port;
        private DatagramChannel channel;
        private final Set<NetworkInterface> joined = new HashSet<>();
        private volatile boolean closed;

        private Advert(String id, String project, String host, int port) {
            String unique = Long.toHexString(System.nanoTime() ^ id.hashCode() ^ port).toLowerCase(Locale.ROOT);
            unique = unique.substring(Math.max(0, unique.length() - 6));
            this.port = port;
            instance = cut(project.replace('.', ' '), 40) + " " + unique;
            target = "doubleclips-" + unique + ".local";
            txt.put("v", "1");
            txt.put("id", id);
            txt.put("project", cut(project, 200));
            txt.put("host", cut(host, 200));
            try {
                channel = DatagramChannel.open(StandardProtocolFamily.INET);
                channel.setOption(StandardSocketOptions.SO_REUSEADDR, true);   // the system's own Bonjour uses this port too
                if (channel.supportedOptions().contains(StandardSocketOptions.SO_REUSEPORT)) channel.setOption(StandardSocketOptions.SO_REUSEPORT, true);
                channel.setOption(StandardSocketOptions.IP_MULTICAST_TTL, 255);
                channel.bind(new InetSocketAddress(PORT));
                joinAll();
                Thread.ofVirtual().name("lan-advert").start(this::listen);
                Thread.ofVirtual().name("lan-announce").start(this::announce);
            } catch (IOException | RuntimeException e) { close(); }
        }

        private synchronized void joinAll() {
            for (NetworkInterface n : LanNet.interfaces()) {
                try { if (n.supportsMulticast() && LanNet.ipv4(n) != null && !joined.contains(n)) { channel.join(GROUP.getAddress(), n); joined.add(n); } }
                catch (IOException | RuntimeException ignored) { /* this network cannot; the others may */ }
            }
        }

        private void announce() {
            try {
                for (int i = 0; !closed; i++) {
                    if (i > 0) joinAll();   // the computer may have changed networks
                    if (i < 3) send(120);
                    Thread.sleep(i < 3 ? 1000 : 15_000);
                }
            } catch (InterruptedException ignored) { /* never interrupted */ }
        }

        private void listen() {
            ByteBuffer in = ByteBuffer.allocate(9000);
            while (!closed) {
                try {
                    in.clear();
                    InetSocketAddress from = (InetSocketAddress) channel.receive(in);
                    in.flip();
                    answer(in, from);
                } catch (IOException e) { if (!channel.isOpen()) return; }
                catch (RuntimeException ignored) { /* not a message we can read */ }
            }
        }

        private void answer(ByteBuffer in, InetSocketAddress from) throws IOException {
            int id = in.getShort() & 0xFFFF, flags = in.getShort(), questions = in.getShort() & 0xFFFF;
            in.position(12);
            if ((flags & 0x8000) != 0) return;   // an answer, not a question
            for (int i = 0; i < Math.min(questions, 50); i++) {
                String name = readName(in);
                int type = in.getShort() & 0xFFFF;
                in.getShort();
                boolean mine = name.equalsIgnoreCase(SERVICE) && (type == PTR || type == ANY)
                        || name.equalsIgnoreCase(instance + "." + SERVICE) && (type == SRV || type == TXT || type == ANY)
                        || name.equalsIgnoreCase(target) && (type == A || type == ANY);
                if (!mine) continue;
                if (from.getPort() == PORT) { send(120); return; }
                // A one-off question from another port wants its answer back there, from the address that faces it.
                for (NetworkInterface n : LanNet.interfaces()) {
                    Inet4Address a = LanNet.ipv4(n);
                    if (a == null || !facing(n, from.getAddress())) continue;
                    channel.send(ByteBuffer.wrap(message(id, name, type, a, 10)), from);
                    return;
                }
                return;
            }
        }

        private static boolean facing(NetworkInterface n, InetAddress peer) {
            if (java.util.Collections.list(n.getInetAddresses()).contains(peer)) return true;   // this very computer
            try (java.net.DatagramSocket s = new java.net.DatagramSocket()) {
                s.connect(peer, 9);
                return java.util.Collections.list(n.getInetAddresses()).contains(s.getLocalAddress());
            } catch (IOException | RuntimeException e) { return false; }
        }

        private synchronized void send(int ttl) {
            // Only without any network: an Apple device on this computer that hears both cannot find the address behind the name.
            boolean alone = joined.stream().noneMatch(n -> LanNet.ipv4(n) != null && !loopback(n));
            for (NetworkInterface n : joined) {
                try {
                    Inet4Address a = LanNet.ipv4(n);
                    if (a == null || loopback(n) && !alone) continue;
                    channel.setOption(StandardSocketOptions.IP_MULTICAST_IF, n);
                    channel.send(ByteBuffer.wrap(message(0, null, 0, a, ttl)), GROUP);
                } catch (IOException | RuntimeException ignored) { /* this network is gone */ }
            }
        }

        private static boolean loopback(NetworkInterface n) {
            try { return n.isLoopback(); } catch (IOException e) { return false; }
        }

        private byte[] message(int id, String question, int type, Inet4Address address, int ttl) throws IOException {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            boolean direct = question != null;
            int unique = direct ? 1 : 0x8001;   // "forget what you knew about this name"
            for (int x : new int[]{id, 0x8400, direct ? 1 : 0, 4, 0, 0}) out.writeShort(x);
            if (direct) { writeName(out, question); out.writeShort(type); out.writeShort(1); }
            String full = instance + "." + SERVICE;
            record(out, SERVICE, PTR, 1, ttl, o -> writeInstance(o));
            record(out, full, SRV, unique, ttl, o -> { o.writeShort(0); o.writeShort(0); o.writeShort(port); writeName(o, target); });
            record(out, full, TXT, unique, ttl, o -> { for (Map.Entry<String, String> e : txt.entrySet()) writeText(o, e.getKey() + "=" + e.getValue()); });
            record(out, target, A, unique, ttl, o -> o.write(address.getAddress()));
            return bytes.toByteArray();
        }

        private void writeInstance(DataOutputStream o) throws IOException { writeName(o, instance + "." + SERVICE); }

        @Override public void close() {
            if (closed) return;
            if (channel != null && channel.isOpen()) send(0);   // "it is gone"
            closed = true;
            try { if (channel != null) channel.close(); } catch (IOException ignored) { /* gone */ }
        }
    }

    // ---- looking -------------------------------------------------------------------------------------------

    /** Looks for hosted projects until closed; {@code changed} gets the whole list, on a background thread, whenever it is different. */
    static Search search(Consumer<List<Found>> changed) { return new Search(changed); }

    static final class Search implements AutoCloseable {
        private static final long FORGET_MILLIS = 10_000;
        private record Seen(Found found, long at) {}
        /** By name and address: a host on two networks answers from both, and the list must not jump between them. */
        private final Map<String, Seen> seen = new java.util.TreeMap<>();
        private final Consumer<List<Found>> changed;
        private List<Found> last = List.of();
        private DatagramChannel channel;

        private Search(Consumer<List<Found>> changed) {
            this.changed = changed;
            try {
                channel = DatagramChannel.open(StandardProtocolFamily.INET);
                channel.setOption(StandardSocketOptions.IP_MULTICAST_TTL, 255);
                channel.bind(new InetSocketAddress(0));
                Thread.ofVirtual().name("lan-search-in").start(this::listen);
                Thread.ofVirtual().name("lan-search-out").start(this::ask);
            } catch (IOException | RuntimeException e) { close(); }
        }

        private void ask() {
            try {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                DataOutputStream out = new DataOutputStream(bytes);
                for (int x : new int[]{1, 0, 1, 0, 0, 0}) out.writeShort(x);
                writeName(out, SERVICE);
                out.writeShort(PTR);
                out.writeShort(1);
                for (int i = 0; channel.isOpen(); i++) {
                    for (NetworkInterface n : LanNet.interfaces()) {
                        try {
                            if (!n.supportsMulticast() || LanNet.ipv4(n) == null) continue;
                            channel.setOption(StandardSocketOptions.IP_MULTICAST_IF, n);
                            channel.send(ByteBuffer.wrap(bytes.toByteArray()), GROUP);
                        } catch (IOException | RuntimeException ignored) { /* this network cannot */ }
                    }
                    Thread.sleep(i < 3 ? 700 : 3000);
                    tell(null);
                }
            } catch (IOException | InterruptedException ignored) { /* closed */ }
        }

        private void listen() {
            ByteBuffer in = ByteBuffer.allocate(9000);
            while (channel.isOpen()) {
                try {
                    in.clear();
                    InetSocketAddress from = (InetSocketAddress) channel.receive(in);
                    in.flip();
                    if (LanNet.isNear(from.getAddress())) tell(read(in, from));
                } catch (IOException e) { if (!channel.isOpen()) return; }
                catch (RuntimeException ignored) { /* not a message we can read */ }
            }
        }

        private static Map<String, Found> read(ByteBuffer in, InetSocketAddress from) {
            Map<String, Found> out = new HashMap<>();
            List<Record> all = readRecords(in);
            for (Record srv : all) {
                if (srv.type() != SRV || !srv.name().toLowerCase(Locale.ROOT).endsWith("." + SERVICE) || srv.port() == 0) continue;
                Map<String, String> txt = Map.of();
                List<InetAddress> addresses = new ArrayList<>();
                for (Record r : all) {
                    if (r.type() == TXT && r.name().equalsIgnoreCase(srv.name())) txt = r.txt();
                    if (r.type() == A && r.name().equalsIgnoreCase(srv.target()) && LanNet.isNear(r.address())) addresses.add(r.address());
                }
                // The address the answer came from is known to work; a listed one may belong to another network of theirs.
                InetAddress a = addresses.isEmpty() || addresses.contains(from.getAddress()) ? from.getAddress() : addresses.get(0);
                String project = LanNet.clean(txt.getOrDefault("project", srv.name().substring(0, srv.name().length() - SERVICE.length() - 1)), 100);
                out.put(srv.name(), new Found(LanNet.clean(txt.getOrDefault("id", ""), 64), project, LanNet.clean(txt.getOrDefault("host", ""), 40), a.getHostAddress() + ":" + srv.port()));
            }
            return out;
        }

        private synchronized void tell(Map<String, Found> fresh) {
            long now = System.currentTimeMillis();
            if (fresh != null) fresh.forEach((name, v) -> { String k = name + "|" + v.address(); if (seen.size() < 100 || seen.containsKey(k)) seen.put(k, new Seen(v, now)); });
            seen.values().removeIf(s -> now - s.at() > FORGET_MILLIS);
            Map<String, Found> byName = new java.util.LinkedHashMap<>();
            seen.forEach((k, s) -> byName.putIfAbsent(k.substring(0, k.lastIndexOf('|')), s.found()));
            List<Found> list = List.copyOf(byName.values());
            if (list.equals(last)) return;
            last = list;
            changed.accept(list);
        }

        @Override public void close() { try { if (channel != null) channel.close(); } catch (IOException ignored) { /* gone */ } }
    }

    // ---- the DNS message format --------------------------------------------------------------------------------

    private interface Writer { void to(DataOutputStream out) throws IOException; }

    private static void record(DataOutputStream out, String name, int type, int cls, int ttl, Writer data) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        data.to(new DataOutputStream(b));
        writeName(out, name);
        out.writeShort(type);
        out.writeShort(cls);
        out.writeInt(ttl);
        out.writeShort(b.size());
        b.writeTo(out);
    }

    private static void writeName(DataOutputStream out, String name) throws IOException {
        for (String label : name.split("\\.")) writeText(out, label);
        out.writeByte(0);
    }

    private static void writeText(DataOutputStream out, String s) throws IOException {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        out.writeByte(b.length);
        out.write(b);
    }

    /** At most {@code bytes} bytes of UTF-8, without half a character at the end. */
    private static String cut(String s, int bytes) {
        while (s.getBytes(StandardCharsets.UTF_8).length > bytes) s = s.substring(0, s.offsetByCodePoints(s.length(), -1));
        return s;
    }

    private static String readName(ByteBuffer in) {
        StringBuilder b = new StringBuilder();
        int back = -1;
        for (int parts = 0; ; parts++) {
            if (parts > 60) throw new IllegalArgumentException("a name that never ends");
            int n = in.get() & 255;
            if (n == 0) break;
            if (n >= 192) {
                int to = (n & 63) << 8 | in.get() & 255;
                if (back < 0) back = in.position();
                in.position(to);
                continue;
            }
            byte[] label = new byte[n];
            in.get(label);
            b.append(b.isEmpty() ? "" : ".").append(new String(label, StandardCharsets.UTF_8));
        }
        if (back >= 0) in.position(back);
        return b.toString();
    }

    private static List<Record> readRecords(ByteBuffer in) {
        List<Record> out = new ArrayList<>();
        in.getShort();
        if ((in.getShort() & 0x8000) == 0) return out;
        int questions = in.getShort() & 0xFFFF, records = (in.getShort() & 0xFFFF) + (in.getShort() & 0xFFFF) + (in.getShort() & 0xFFFF);
        try {
            for (int i = 0; i < questions; i++) { readName(in); in.getInt(); }
            for (int i = 0; i < Math.min(records, 200); i++) {
                String name = readName(in);
                int type = in.getShort() & 0xFFFF;
                in.getShort();
                int ttl = in.getInt(), size = in.getShort() & 0xFFFF, end = in.position() + size;
                Map<String, String> txt = new HashMap<>();
                String target = null;
                int port = 0;
                Inet4Address address = null;
                if (type == SRV) { in.getInt(); port = in.getShort() & 0xFFFF; target = readName(in); }
                else if (type == A && size == 4) { byte[] b = new byte[4]; in.get(b); address = (Inet4Address) InetAddress.getByAddress(b); }
                else if (type == TXT) while (in.position() < end) {
                    byte[] b = new byte[in.get() & 255];
                    in.get(b);
                    String s = new String(b, StandardCharsets.UTF_8);
                    if (s.indexOf('=') > 0) txt.put(s.substring(0, s.indexOf('=')), s.substring(s.indexOf('=') + 1));
                }
                in.position(end);
                if (ttl > 0 && (type != A || address != null)) out.add(new Record(name, type, txt, target, port, address));
            }
        } catch (BufferUnderflowException | IllegalArgumentException | java.net.UnknownHostException e) { /* keep what was readable */ }
        return out;
    }
}
