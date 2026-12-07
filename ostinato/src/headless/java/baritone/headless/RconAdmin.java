/*
 * Ostinato: a Source RCON client for the arena. New file.
 */
package baritone.headless;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Ostinato: the server's RCON (enable-rcon=true), the arena's operator. One connection, reopened once if it drops. The
 * protocol: little-endian length, request id, type (3 login, 2 command), the body, two NULs. Calls are serialized.
 */
public final class RconAdmin implements ArenaAdmin {

    private final String host;
    private final int port;
    private final String password;
    private Socket socket;
    private int nextId = 1;

    public RconAdmin(String host, int port, String password) {
        this.host = host;
        this.port = port;
        this.password = password;
    }

    /** Ostinato: the environment variable a launcher sets the RCON password in, so it is on no command line or script. */
    public static final String PASSWORD_ENV = "OSTINATO_RCON_PASSWORD";

    /**
     * Ostinato: RCON from a request's {@code "rcon": {"host","port","password"}}, each defaulting to the fleet's launch
     * settings: {@code -Dostinato.rcon.host} (127.0.0.1), {@code .port} (25575), {@code .password}, and for the password
     * then the {@value #PASSWORD_ENV} environment variable.
     */
    static RconAdmin fromRequest(com.google.gson.JsonObject rcon) {
        com.google.gson.JsonObject r = rcon == null ? new com.google.gson.JsonObject() : rcon;
        return new RconAdmin(CombatAcademy.str(r, "host", System.getProperty("ostinato.rcon.host", "127.0.0.1")),
                CombatAcademy.num(r, "port", Integer.getInteger("ostinato.rcon.port", 25575)),
                CombatAcademy.str(r, "password", defaultPassword(System.getProperty("ostinato.rcon.password"), System.getenv(PASSWORD_ENV))));
    }

    /** The launch-time password: the system property, else the environment variable, else none. */
    static String defaultPassword(String property, String env) {
        if (property != null && !property.isEmpty()) return property;
        return env == null ? "" : env;
    }

    @Override
    public synchronized List<String> run(List<String> commands) {
        List<String> out = new ArrayList<>(commands.size());
        for (String c : commands) {
            out.add(runOne(c, true));
        }
        return out;
    }

    private String runOne(String command, boolean retry) {
        try {
            if (socket == null) {
                connect();
            }
            return request(2, command);
        } catch (IOException e) {
            closeQuietly();
            if (retry) {
                return runOne(command, false);
            }
            return "RCON ERROR " + e.getMessage();
        }
    }

    private void connect() throws IOException {
        Socket s = new Socket();
        s.connect(new InetSocketAddress(host, port), 5000);
        s.setSoTimeout(10000);
        socket = s;
        String reply = request(3, password);
        if (reply == null) {
            closeQuietly();
            throw new IOException("RCON authentication failed");
        }
    }

    /** One request; null when the server answered id -1 (bad password). */
    private String request(int type, String body) throws IOException {
        int id = nextId++;
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ByteBuffer buf = ByteBuffer.allocate(14 + b.length).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(10 + b.length).putInt(id).putInt(type).put(b).put((byte) 0).put((byte) 0);
        OutputStream out = socket.getOutputStream();
        out.write(buf.array());
        out.flush();
        DataInputStream in = new DataInputStream(socket.getInputStream());
        byte[] head = new byte[4];
        in.readFully(head);
        int len = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN).getInt();
        if (len < 10 || len > 1 << 20) {
            throw new IOException("bad RCON length " + len);
        }
        byte[] rest = new byte[len];
        in.readFully(rest);
        ByteBuffer r = ByteBuffer.wrap(rest).order(ByteOrder.LITTLE_ENDIAN);
        int rid = r.getInt();
        r.getInt();
        if (rid == -1) {
            return null;
        }
        return new String(rest, 8, len - 10, StandardCharsets.UTF_8);
    }

    private void closeQuietly() {
        try {
            if (socket != null) socket.close();
        } catch (IOException ignored) {
        }
        socket = null;
    }

    @Override
    public synchronized void close() {
        closeQuietly();
    }
}
