package dev.netguard.data;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import okhttp3.internal.http2.Header;
import okhttp3.internal.http2.Hpack;
import okio.Buffer;

/** One instance per TLS connection and direction; never shared across connections. */
public final class Http2HeaderDecoder {
    private final Buffer source = new Buffer();
    private final Hpack.Reader reader = new Hpack.Reader(source, 65536, 4096);
    public Map<String, String> read(byte[] block) throws IOException {
        source.write(block);
        reader.readHeaders();
        Map<String, String> result = new LinkedHashMap<>();
        for (Header header : reader.getAndResetHeaderList()) {
            String name = header.name.utf8(), value = header.value.utf8();
            result.merge(name, value, (a, b) -> a + "\n" + b);
        }
        return result;
    }
    public static Map<String, String> decode(byte[] block) throws IOException {
        return new Http2HeaderDecoder().read(block);
    }
}
