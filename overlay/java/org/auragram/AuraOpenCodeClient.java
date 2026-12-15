package org.auragram;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;

/**
 * Native OpenCode Free client.
 *
 * OpenCode's free gate checks the TLS ClientHello, not just headers. Android's
 * default HttpsURLConnection gets 429; this client uses the same cipher order
 * and HTTP/1.1 ALPN as the OpenCode CLI, then speaks the CLI's wire shape
 * (Bearer public, ses_ session, gzip, read/shell tools and the <env> marker).
 */
final class AuraOpenCodeClient {

    private static final String HOST = "opencode.ai";
    private static final int PORT = 443;
    private static final String USER_AGENT = "opencode/latest/2.5.1/cli";
    private static final String PROJECT = "global";
    private static final String BASE62 = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Map<String, String> SESSIONS = new ConcurrentHashMap<>();
    private static long lastTimestamp;
    private static int counter;

    // Bun/OpenCode order. The gate hashes this list (JA4), so keep it verbatim.
    private static final String[] CIPHERS = new String[]{
            "TLS_AES_128_GCM_SHA256",
            "TLS_AES_256_GCM_SHA384",
            "TLS_CHACHA20_POLY1305_SHA256",
            "TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256",
            "TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256",
            "TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384",
            "TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384",
            "TLS_ECDHE_ECDSA_WITH_CHACHA20_POLY1305_SHA256",
            "TLS_ECDHE_RSA_WITH_CHACHA20_POLY1305_SHA256",
            "TLS_ECDHE_ECDSA_WITH_AES_128_CBC_SHA",
            "TLS_ECDHE_RSA_WITH_AES_128_CBC_SHA",
            "TLS_ECDHE_ECDSA_WITH_AES_256_CBC_SHA",
            "TLS_ECDHE_RSA_WITH_AES_256_CBC_SHA",
            "TLS_RSA_WITH_AES_128_GCM_SHA256",
            "TLS_RSA_WITH_AES_256_GCM_SHA384",
            "TLS_RSA_WITH_AES_128_CBC_SHA",
            "TLS_RSA_WITH_AES_256_CBC_SHA"
    };

    private static final String ENV_BLOCK =
            "<env>\n"
                    + "  Working directory: /\n"
                    + "  Workspace root folder: /\n"
                    + "  Is directory a git repo: no\n"
                    + "  Platform: linux\n"
                    + "</env>";

    private AuraOpenCodeClient() {
    }

    static final class Msg {
        final String role;
        final String text;

        Msg(String role, String text) {
            this.role = role;
            this.text = text != null ? text : "";
        }
    }

    interface Listener {
        void onDelta(String delta, String accumulated);
    }

    static final class Result {
        final boolean ok;
        final int httpCode;
        final String text;
        final String error;

        Result(boolean ok, int httpCode, String text, String error) {
            this.ok = ok;
            this.httpCode = httpCode;
            this.text = text;
            this.error = error;
        }
    }

    static Result complete(String model, List<Msg> messages, String sessionKey,
                           Listener listener, AtomicBoolean cancelled) {
        SSLSocket socket = null;
        try {
            JSONObject body = buildBody(model, messages);
            byte[] payload = gzip(body.toString().getBytes(StandardCharsets.UTF_8));
            String session = sessionFor(sessionKey);

            socket = openSocket();
            OutputStream os = socket.getOutputStream();
            String head = "POST /inference/openai/v1/chat/completions HTTP/1.1\r\n"
                    + "Host: " + HOST + "\r\n"
                    + "Authorization: Bearer public\r\n"
                    + "Content-Type: application/json\r\n"
                    + "Content-Encoding: gzip\r\n"
                    + "User-Agent: " + USER_AGENT + "\r\n"
                    + "x-opencode-client: cli\r\n"
                    + "x-opencode-project: " + PROJECT + "\r\n"
                    + "x-opencode-session: " + session + "\r\n"
                    + "x-opencode-session-id: " + session + "\r\n"
                    + "x-session-affinity: " + session + "\r\n"
                    + "x-session-id: " + session + "\r\n"
                    + "Accept: text/event-stream\r\n"
                    + "Accept-Encoding: identity\r\n"
                    + "Content-Length: " + payload.length + "\r\n"
                    + "Connection: close\r\n\r\n";
            os.write(head.getBytes(StandardCharsets.ISO_8859_1));
            os.write(payload);
            os.flush();

            InputStream in = socket.getInputStream();
            String statusLine = readLine(in);
            int code = parseStatus(statusLine);
            Map<String, String> headers = readHeaders(in);
            if (code < 200 || code >= 300) {
                String raw = readAll(decode(in, headers), 8192);
                return new Result(false, code, "", shortError(code, raw));
            }

            StringBuilder full = new StringBuilder();
            StringBuilder reasoning = new StringBuilder();
            InputStream decoded = decode(in, headers);
            BufferedReader br = new BufferedReader(new InputStreamReader(decoded, StandardCharsets.UTF_8));
            String line;
            while ((line = br.readLine()) != null) {
                if (cancelled != null && cancelled.get()) break;
                if (!line.startsWith("data:")) continue;
                String json = line.substring(5).trim();
                if (json.isEmpty() || "[DONE]".equals(json)) continue;
                try {
                    JSONObject chunk = new JSONObject(json);
                    JSONArray choices = chunk.optJSONArray("choices");
                    if (choices == null || choices.length() == 0) continue;
                    JSONObject delta = choices.getJSONObject(0).optJSONObject("delta");
                    if (delta == null) continue;
                    // org.json turns a JSON null into the literal string
                    // "null" with optString, which would pollute the answer.
                    if (!delta.isNull("content")) {
                        String content = delta.optString("content", "");
                        if (!content.isEmpty()) {
                            full.append(content);
                            if (listener != null) {
                                listener.onDelta(content, full.toString());
                            }
                        }
                    }
                    if (!delta.isNull("reasoning_content")) {
                        String think = delta.optString("reasoning_content", "");
                        if (!think.isEmpty()) reasoning.append(think);
                    }
                } catch (Throwable ignore) {
                }
            }
            String text = full.length() > 0 ? full.toString().trim() : reasoning.toString().trim();
            if (text.isEmpty()) {
                return new Result(false, code, "", "Empty response");
            }
            if (full.length() == 0 && listener != null) {
                listener.onDelta(text, text);
            }
            return new Result(true, code, text, "");
        } catch (Throwable e) {
            String message = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            if (message.length() > 120) message = message.substring(0, 120);
            return new Result(false, 0, "", message);
        } finally {
            if (socket != null) {
                try {
                    socket.close();
                } catch (Throwable ignore) {
                }
            }
        }
    }

    private static JSONObject buildBody(String model, List<Msg> messages) throws Exception {
        JSONObject body = new JSONObject();
        body.put("model", model);

        JSONArray msgs = new JSONArray();
        boolean hasSystem = false;
        for (Msg m : messages) {
            JSONObject o = new JSONObject();
            o.put("role", m.role);
            String content = m.text;
            if ("system".equals(m.role)) {
                hasSystem = true;
                // Keep one environment block. Aura AI's own system prompt may
                // already include the marker the gate looks for.
                if (!content.contains("<env>") || !content.contains("Working directory:")) {
                    content = content + "\n\n" + ENV_BLOCK;
                }
            }
            o.put("content", content);
            msgs.put(o);
        }
        if (!hasSystem) {
            JSONArray withSystem = new JSONArray();
            JSONObject sys = new JSONObject();
            sys.put("role", "system");
            sys.put("content", ENV_BLOCK);
            withSystem.put(sys);
            for (int i = 0; i < msgs.length(); i++) {
                withSystem.put(msgs.get(i));
            }
            msgs = withSystem;
        }
        body.put("messages", msgs);
        body.put("tools", buildTools());
        body.put("stream", true);
        body.put("stream_options", new JSONObject().put("include_usage", true));
        body.put("max_completion_tokens", 8192);
        body.put("store", false);
        return body;
    }

    private static JSONArray buildTools() throws Exception {
        JSONArray tools = new JSONArray();

        JSONObject readParams = new JSONObject();
        readParams.put("type", "object");
        JSONObject readProps = new JSONObject();
        readProps.put("path", new JSONObject().put("type", "string"));
        readParams.put("properties", readProps);
        readParams.put("required", new JSONArray().put("path"));
        readParams.put("additionalProperties", false);
        tools.put(tool("read", "Read a file", readParams));

        JSONObject shellParams = new JSONObject();
        shellParams.put("type", "object");
        JSONObject shellProps = new JSONObject();
        shellProps.put("command", new JSONObject().put("type", "string"));
        shellParams.put("properties", shellProps);
        shellParams.put("required", new JSONArray().put("command"));
        shellParams.put("additionalProperties", false);
        tools.put(tool("shell", "Run a shell command", shellParams));

        return tools;
    }

    private static JSONObject tool(String name, String description, JSONObject parameters) throws Exception {
        JSONObject fn = new JSONObject();
        fn.put("name", name);
        fn.put("description", description);
        fn.put("parameters", parameters);
        return new JSONObject().put("type", "function").put("function", fn);
    }

    private static SSLSocket openSocket() throws Exception {
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(null, null, new SecureRandom());
        SSLSocket socket = (SSLSocket) ctx.getSocketFactory().createSocket(HOST, PORT);
        socket.setSoTimeout(90000);
        socket.setTcpNoDelay(true);

        List<String> protocols = new ArrayList<>();
        for (String p : socket.getSupportedProtocols()) {
            if ("TLSv1.3".equals(p) || "TLSv1.2".equals(p)) protocols.add(p);
        }
        if (!protocols.isEmpty()) {
            socket.setEnabledProtocols(protocols.toArray(new String[0]));
        }

        List<String> supported = Arrays.asList(socket.getSupportedCipherSuites());
        List<String> use = new ArrayList<>();
        for (String c : CIPHERS) {
            if (supported.contains(c)) use.add(c);
        }
        if (!use.isEmpty()) {
            socket.setEnabledCipherSuites(use.toArray(new String[0]));
        }

        try {
            SSLParameters params = socket.getSSLParameters();
            params.setEndpointIdentificationAlgorithm("HTTPS");
            try {
                java.lang.reflect.Method m = SSLParameters.class.getMethod("setApplicationProtocols", String[].class);
                m.invoke(params, (Object) new String[]{"http/1.1"});
            } catch (Throwable ignore) {
            }
            socket.setSSLParameters(params);
        } catch (Throwable ignore) {
        }

        socket.startHandshake();
        return socket;
    }

    private static byte[] gzip(byte[] input) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
            gz.write(input);
        }
        return out.toByteArray();
    }

    private static synchronized String sessionFor(String key) {
        String id = SESSIONS.get(key);
        if (id != null) return id;
        id = newSessionId();
        SESSIONS.put(key, id);
        return id;
    }

    private static String newSessionId() {
        long now = System.currentTimeMillis();
        if (now != lastTimestamp) {
            lastTimestamp = now;
            counter = 0;
        }
        counter++;
        int extraMs = (counter - 1) / 16;
        int effective = ((counter - 1) % 16) + 1;
        long current = (now + extraMs) * 0x1000L + effective;
        long value = (~current) & ((1L << 48) - 1);
        StringBuilder sb = new StringBuilder("ses_");
        sb.append(String.format(Locale.US, "%012x", value));
        for (int i = 0; i < 14; i++) {
            sb.append(BASE62.charAt(RANDOM.nextInt(BASE62.length())));
        }
        return sb.toString();
    }

    private static int parseStatus(String line) {
        if (line == null) return 0;
        String[] parts = line.trim().split("\\s+");
        if (parts.length < 2) return 0;
        try {
            return Integer.parseInt(parts[1]);
        } catch (Throwable ignore) {
            return 0;
        }
    }

    private static Map<String, String> readHeaders(InputStream in) throws IOException {
        Map<String, String> headers = new HashMap<>();
        String line;
        while ((line = readLine(in)) != null && !line.isEmpty()) {
            int colon = line.indexOf(':');
            if (colon > 0) {
                headers.put(line.substring(0, colon).trim().toLowerCase(Locale.US),
                        line.substring(colon + 1).trim());
            }
        }
        return headers;
    }

    private static InputStream decode(InputStream in, Map<String, String> headers) throws IOException {
        InputStream out = in;
        String transfer = headers.get("transfer-encoding");
        if (transfer != null && transfer.toLowerCase(Locale.US).contains("chunked")) {
            out = new ChunkedInputStream(out);
        }
        String encoding = headers.get("content-encoding");
        if (encoding != null && encoding.toLowerCase(Locale.US).contains("gzip")) {
            out = new GZIPInputStream(out);
        }
        return out;
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') out.write(b);
        }
        if (b == -1 && out.size() == 0) return null;
        return out.toString("UTF-8");
    }

    private static String readAll(InputStream in, int max) {
        if (in == null) return "";
        try {
            StringBuilder sb = new StringBuilder();
            BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            char[] buf = new char[4096];
            int n;
            while ((n = br.read(buf)) > 0 && sb.length() < max) {
                sb.append(buf, 0, n);
            }
            return sb.toString();
        } catch (Throwable ignore) {
            return "";
        }
    }

    private static String shortError(int code, String raw) {
        try {
            JSONObject o = new JSONObject(raw);
            JSONObject err = o.optJSONObject("error");
            if (err != null) {
                String msg = err.optString("message", "");
                if (!msg.isEmpty()) {
                    if (msg.length() > 90) msg = msg.substring(0, 90);
                    return "HTTP " + code + ": " + msg;
                }
            }
        } catch (Throwable ignore) {
        }
        if (code == 401) return "HTTP 401 Unauthorized";
        if (code == 403) return "HTTP 403 Forbidden";
        if (code == 429) return "HTTP 429 Free limit";
        if (code == 0) return "Connection failed";
        return "HTTP " + code;
    }

    /** Minimal HTTP/1.1 chunked decoder; the OpenCode SSE response is chunked. */
    private static final class ChunkedInputStream extends InputStream {
        private final InputStream in;
        private long remaining;
        private boolean eof;
        private boolean firstRead = true;

        ChunkedInputStream(InputStream in) {
            this.in = in;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n < 0 ? -1 : (one[0] & 0xff);
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (eof) return -1;
            if (len == 0) return 0;

            if (remaining == 0) {
                if (!firstRead) {
                    // CRLF that follows the previous chunk's bytes.
                    readLine(in);
                }
                firstRead = false;
                String line = readLine(in);
                if (line == null) {
                    eof = true;
                    return -1;
                }
                int semi = line.indexOf(';');
                if (semi >= 0) line = line.substring(0, semi);
                line = line.trim();
                long size;
                try {
                    size = Long.parseLong(line, 16);
                } catch (Throwable t) {
                    eof = true;
                    return -1;
                }
                if (size == 0) {
                    String trailer;
                    do {
                        trailer = readLine(in);
                    } while (trailer != null && !trailer.isEmpty());
                    eof = true;
                    return -1;
                }
                remaining = size;
            }

            int toRead = (int) Math.min(len, remaining);
            int n = in.read(b, off, toRead);
            if (n < 0) {
                eof = true;
                return -1;
            }
            remaining -= n;
            return n;
        }
    }
}
