package sts1solver.audit;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.Charset;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import sts1solver.util.Log;

/** End-to-end candidate whitelist: combines write, fork, read and cost evidence and writes JSON. */
public final class ShareAudit {
    public static final String CANDIDATE = "CANDIDATE_WHITELIST";
    public static final String CLONE = "MUST_CLONE";
    public static final String INCONCLUSIVE = "INCONCLUSIVE";

    private static final List<Outcome> OUTCOMES = new ArrayList<Outcome>();

    public static final class Outcome {
        public final String name, candidate, field, verdict;
        public final String writeEvidence, readEvidence, oracleEvidence, cost;
        public final int writes;
        public Outcome(String name, String candidate, String field, String verdict, int writes,
                       String writeEvidence, String readEvidence, String oracleEvidence, String cost) {
            this.name = name; this.candidate = candidate; this.field = field; this.verdict = verdict;
            this.writes = writes; this.writeEvidence = writeEvidence; this.readEvidence = readEvidence;
            this.oracleEvidence = oracleEvidence; this.cost = cost;
        }
    }

    private ShareAudit() {}

    /** Rules are deliberately conservative: evidence gaps never become a whitelist entry. */
    public static String decide(boolean oracleChanged, int writes, boolean snapshotTruncated,
                                ReadSites.Result reads) {
        if (oracleChanged) return CLONE;
        if (writes == 0) return INCONCLUSIVE;
        if (snapshotTruncated || reads == null || !reads.complete() || reads.reads.isEmpty()) return INCONCLUSIVE;
        if (!reads.allReadsPresentation()) return CLONE;
        return CANDIDATE;
    }

    public static void add(Outcome o) {
        OUTCOMES.add(o);
        Log.info("  AUDIT " + o.name + " verdict=" + o.verdict + " candidate=" + o.candidate + " field=" + o.field
                + " writes=" + o.writes + " cost=" + o.cost);
        Log.info("    write: " + o.writeEvidence);
        Log.info("    reads: " + o.readEvidence);
        Log.info("    fork:  " + o.oracleEvidence);
    }

    public static void reset() { OUTCOMES.clear(); }

    public static List<Outcome> outcomes() { return new ArrayList<Outcome>(OUTCOMES); }

    /** Writes the evidence JSON into the solver directory and returns its absolute path. */
    public static String writeReport(String note) throws Exception {
        String path = Log.pathFor("share-audit-candidates.json");
        if (new File(path).getParentFile() != null) new File(path).getParentFile().mkdirs();
        StringBuilder b = new StringBuilder();
        b.append("{\n  \"format\": \"sts1-share-audit-v1\",\n");
        b.append("  \"generatedAt\": \"").append(q(new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.ROOT).format(new Date()))).append("\",\n");
        b.append("  \"note\": \"").append(q(note)).append("\",\n");
        b.append("  \"verdicts\": [\"CANDIDATE_WHITELIST\", \"MUST_CLONE\", \"INCONCLUSIVE\"],\n");
        b.append("  \"outcomes\": [\n");
        for (int i = 0; i < OUTCOMES.size(); i++) {
            Outcome o = OUTCOMES.get(i);
            b.append("    {\"name\": \"").append(q(o.name)).append("\", \"candidate\": \"").append(q(o.candidate))
                    .append("\", \"field\": \"").append(q(o.field)).append("\", \"verdict\": \"").append(q(o.verdict))
                    .append("\", \"writes\": ").append(o.writes)
                    .append(", \"writeEvidence\": \"").append(q(o.writeEvidence))
                    .append("\", \"readEvidence\": \"").append(q(o.readEvidence))
                    .append("\", \"forkEvidence\": \"").append(q(o.oracleEvidence))
                    .append("\", \"cost\": \"").append(q(o.cost)).append("\"}").append(i + 1 < OUTCOMES.size() ? "," : "").append("\n");
        }
        b.append("  ]\n}\n");
        Writer w = new OutputStreamWriter(new FileOutputStream(path), Charset.forName("UTF-8"));
        try { w.write(b.toString()); } finally { w.close(); }
        return path;
    }

    private static String q(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\': b.append("\\\\"); break;
                case '"': b.append("\\\""); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default: if (c < 32) b.append(String.format(Locale.ROOT, "\\u%04x", (int) c)); else b.append(c);
            }
        }
        return b.toString();
    }
}
