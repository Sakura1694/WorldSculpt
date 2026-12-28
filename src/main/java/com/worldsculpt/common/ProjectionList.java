package com.worldsculpt.common;

import java.io.*;
import java.util.*;

/** Optional versioned appendix to a projection. No item tags, free text or entity identifiers. */
public record ProjectionList(List<Row> rows, boolean limited) {
    public static final ProjectionList NONE = new ProjectionList(List.of(), false);
    public static final int MAX_ROWS = 4096;
    public static final int MAX_LINES = 8192;
    public record Row(int section, String title, List<String> lines) {}

    public void write(DataOutputStream out) throws IOException {
        out.writeByte(1);
        out.writeBoolean(limited);
        out.writeInt(rows.size());
        for (Row r : rows) {
            out.writeByte(r.section);
            out.writeUTF(r.title);
            out.writeShort(r.lines.size());
            for (String line : r.lines) out.writeUTF(line);
        }
    }

    public static ProjectionList read(DataInputStream in) throws IOException {
        int version = in.read();
        if (version == -1) return NONE; // pre-appendix servers
        if (version != 1) throw new IOException("未知清单版本");
        boolean limited = in.readBoolean();
        int size = in.readInt(), lines = 0;
        if (size < 0 || size > MAX_ROWS) throw new IOException("清单过大");
        List<Row> rows = new ArrayList<>();
        for (int i=0; i<size; i++) {
            int s = in.readUnsignedByte();
            String label = in.readUTF();
            int n = in.readUnsignedShort();
            if (s > 3 || label.length()>350 || (lines+=n)>MAX_LINES)
                throw new IOException("清单超出限制");
            List<String> detail = new ArrayList<>();
            for (int j=0; j<n; j++) {
                String line = in.readUTF();
                if (line.length()>350) throw new IOException("清单行过长");
                detail.add(line);
            }
            rows.add(new Row(s,label,List.copyOf(detail)));
        }
        return new ProjectionList(List.copyOf(rows),limited);
    }
}
