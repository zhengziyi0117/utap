package dev.utap.data;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import okhttp3.internal.http2.Header;
import okhttp3.internal.http2.Hpack;
import okhttp3.internal.http2.Huffman;
import okio.Buffer;
import okio.ByteString;

/** One instance per TLS connection and direction. */
public final class Http2HeaderDecoder {
    private static final int TABLE_LIMIT = 1024 * 1024;
    private static final Header[] STATIC_TABLE = Hpack.INSTANCE.getSTATIC_HEADER_TABLE();
    private final Buffer source = new Buffer();
    private Hpack.Reader reader = new Hpack.Reader(source, TABLE_LIMIT, 4096);
    private int tableSizeSetting = 262144;

    public void setTableSizeSetting(long size) {
        tableSizeSetting = (int) Math.min(size, TABLE_LIMIT);
    }

    public void reset() {
        source.clear();
        reader = new Hpack.Reader(source, TABLE_LIMIT, 4096);
    }

    public Map<String, String> read(byte[] block) throws IOException {
        try {
            source.write(block);
            // OkHttp's reader limit is immutable. Check the negotiated ceiling without
            // replacing the live reader (and losing its entries) when SETTINGS changes.
            validateRepresentations(source.clone());
            reader.readHeaders();
            HeaderValues result = new HeaderValues();
            for (Header header : reader.getAndResetHeaderList()) {
                result.add(header.name, header.value);
            }
            return result.strings();
        } catch (IOException | RuntimeException e) {
            reset(); // Also discard OkHttp's internal buffered source and partially applied entries.
            throw e;
        }
    }

    private void validateRepresentations(Buffer input) throws IOException {
        boolean sawField = false;
        while (!input.exhausted()) {
            int first = input.readByte() & 255;
            if ((first & 0xe0) == 0x20) {
                if (sawField || integer(input, first, 31) > tableSizeSetting) {
                    throw new IOException("Invalid HPACK table size update for SETTINGS");
                }
                continue;
            }
            sawField = true;
            if ((first & 0x80) != 0) {
                if (integer(input, first, 127) == 0) throw new IOException("Invalid HPACK index 0");
            } else {
                int name = integer(input, first, (first & 0x40) != 0 ? 63 : 15);
                if (name == 0) input.skip(integer(input, input.readByte(), 127));
                input.skip(integer(input, input.readByte(), 127));
            }
        }
    }

    public Map<String, String> readIndependent(byte[] block) throws IOException {
        Http2HeaderDecoder fresh = new Http2HeaderDecoder();
        fresh.tableSizeSetting = tableSizeSetting;
        return fresh.read(block);
    }

    public static Map<String, String> decode(byte[] block) throws IOException {
        return new Http2HeaderDecoder().read(block);
    }

    public static final class Partial {
        public final Map<String, String> headers;
        public final int missingDynamicCount;

        private Partial(Map<String, String> headers, int missingDynamicCount) {
            this.headers = headers;
            this.missingDynamicCount = missingDynamicCount;
        }
    }

    /** Decode one block without consulting or creating a dynamic table. */
    public static Partial decodePartial(byte[] block) throws IOException {
        HeaderValues result = new HeaderValues();
        int missingDynamicCount = 0;
        Buffer input = new Buffer().write(block);
        boolean sawField = false;
        while (!input.exhausted()) {
            int first = input.readByte() & 255;
            if ((first & 0xe0) == 0x20) {
                if (sawField || integer(input, first, 31) > TABLE_LIMIT) {
                    throw new IOException("Invalid HPACK table size update");
                }
                continue;
            }
            sawField = true;
            if ((first & 0x80) != 0) {
                int index = integer(input, first, 127);
                if (index == 0) throw new IOException("Invalid HPACK index 0");
                if (index > STATIC_TABLE.length) {
                    missingDynamicCount++;
                } else {
                    Header header = STATIC_TABLE[index - 1];
                    result.add(header.name, header.value);
                }
                continue;
            }
            int index = integer(input, first, (first & 0x40) != 0 ? 63 : 15);
            ByteString name = null;
            if (index == 0) {
                name = Hpack.INSTANCE.checkLowercase(string(input));
            } else if (index <= STATIC_TABLE.length) {
                name = STATIC_TABLE[index - 1].name;
            }
            ByteString value = string(input); // Consume the value even when its name is unknown.
            if (name == null) missingDynamicCount++;
            else result.add(name, value);
        }
        return new Partial(result.strings(), missingDynamicCount);
    }

    private static int integer(Buffer input, int first, int mask) throws IOException {
        long value = first & mask;
        if (value < mask) return (int) value;
        for (int shift = 0; shift <= 28; shift += 7) {
            int next = input.readByte() & 255;
            value += (long) (next & 127) << shift;
            if (value > Integer.MAX_VALUE) break;
            if ((next & 128) == 0) return (int) value;
        }
        throw new IOException("HPACK integer exceeds implementation limit");
    }

    private static ByteString string(Buffer input) throws IOException {
        int first = input.readByte() & 255;
        ByteString encoded = input.readByteString(integer(input, first, 127));
        if ((first & 128) == 0) return encoded;
        Buffer decoded = new Buffer();
        try {
            Huffman.INSTANCE.decode(new Buffer().write(encoded), encoded.size(), decoded);
        } catch (RuntimeException invalidCode) {
            throw new IOException("Invalid HPACK Huffman code", invalidCode);
        }
        ByteString value = decoded.readByteString();
        // OkHttp tolerates trailing bits. Re-encoding checks EOS padding as well.
        Buffer canonical = new Buffer();
        Huffman.INSTANCE.encode(value, canonical);
        if (!encoded.equals(canonical.readByteString())) throw new IOException("Invalid HPACK Huffman padding");
        return value;
    }

    // An indexed field can expand to a large value from an earlier block. Bound
    // the expanded list before joining values, and avoid quadratic string copying.
    private static final class HeaderValues {
        private final Map<String, StringBuilder> values = new LinkedHashMap<>();
        private long byteCount;

        void add(ByteString name, ByteString value) throws IOException {
            byteCount += 32L + name.size() + value.size();
            if (byteCount > 4 * 1024 * 1024) throw new IOException(AppI18n.http2HeaderTooLarge());
            String key = name.utf8();
            StringBuilder group = values.get(key);
            if (group == null) {
                group = new StringBuilder();
                values.put(key, group);
            } else {
                group.append('\n');
            }
            group.append(value.utf8());
        }

        Map<String, String> strings() {
            Map<String, String> headers = new LinkedHashMap<>();
            values.forEach((key, group) -> headers.put(key, group.toString()));
            return headers;
        }
    }
}
