package cn.edu.cumt.kjeval.kj.kb;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 检索评测：在标注查询集（kb/qrels.yaml）上计算 Hit@1/3/5、MRR（取第一个相关条款的名次倒数，前 10 名之外记 0），
 * 负例统计拒答率，正例统计误拒率。Hit@k 与 MRR 按信息检索评测的通用定义（Manning 等《Introduction to Information Retrieval》第 8 章）。
 */
public final class RetrievalEval {
    /** 单条查询的结果：rank 为第一个相关条款的名次（从 1 起，0 表示前 10 名内没有），top 为第一名。 */
    public record Row(String query, List<String> relevant, int rank, String top, double coverage, boolean grounded) {
    }

    public record Report(String mode, int positives, double hit1, double hit3, double hit5, double mrr, int negatives,
                         int rejected, int falseRejects, List<Row> rows) {
    }

    private RetrievalEval() {
    }

    public static Report run(KbLibrary lib, TextIndex.Mode mode) {
        return run(lib, mode, KbLibrary.qrels());
    }

    public static Report run(KbLibrary lib, TextIndex.Mode mode, List<KbModel.Qrel> qrels) {
        return run(lib.index(mode), mode.name(), qrels);
    }

    public static Report run(TextIndex idx, String name, List<KbModel.Qrel> qrels) {
        List<Row> rows = new ArrayList<>();
        int pos = 0;
        int neg = 0;
        int h1 = 0;
        int h3 = 0;
        int h5 = 0;
        int rejected = 0;
        int falseRejects = 0;
        double rr = 0;
        for (KbModel.Qrel q : qrels) {
            TextIndex.Result r = idx.search(q.q(), 10, Set.of("条款"), null);
            int rank = 0;
            for (int i = 0; i < r.hits().size(); i++) {
                if (q.relevant().contains(r.hits().get(i).doc().id())) {
                    rank = i + 1;
                    break;
                }
            }
            String top = r.hits().isEmpty() ? "" : r.hits().get(0).doc().id();
            double cov = r.hits().isEmpty() ? 0 : r.hits().get(0).coverage();
            rows.add(new Row(q.q(), q.relevant(), rank, top, cov, r.grounded()));
            if (q.relevant().isEmpty()) {
                neg++;
                rejected += r.grounded() ? 0 : 1;
                continue;
            }
            pos++;
            falseRejects += r.grounded() ? 0 : 1;
            h1 += rank == 1 ? 1 : 0;
            h3 += rank >= 1 && rank <= 3 ? 1 : 0;
            h5 += rank >= 1 && rank <= 5 ? 1 : 0;
            rr += rank == 0 ? 0 : 1.0 / rank;
        }
        return new Report(name, pos, (double) h1 / pos, (double) h3 / pos, (double) h5 / pos, rr / pos, neg,
                rejected, falseRejects, rows);
    }

    /** 调参集：两组已经看过的标注查询（qrels.yaml 与 qrels-holdout.yaml）。留出集 2 不参与。 */
    public static List<KbModel.Qrel> tuningSet() {
        List<KbModel.Qrel> all = new ArrayList<>(KbLibrary.qrels("kb/qrels.yaml"));
        all.addAll(KbLibrary.qrels("kb/qrels-holdout.yaml"));
        return all;
    }

    /**
     * 在调参集上对单字权重与整条权重做网格搜索（完整模式，按 MRR 选），再取“把调参集负例全部标出”的最小覆盖阈值。
     * 输出每组参数的指标，供设计文档记录。
     */
    public static Map<String, Object> tune(KbLibrary lib) {
        List<KbModel.Qrel> dev = tuningSet();
        List<Map<String, Object>> grid = new ArrayList<>();
        double bestMrr = -1;
        double[] best = null;
        for (double w : new double[]{0, 0.1, 0.2, 0.3, 0.5, 0.7, 1.0}) {
            for (double pb : new double[]{0, 0.25, 0.5, 0.75, 1.0}) {
                Report r = run(lib.index(TextIndex.Mode.FULL, new TextIndex.Options(w, pb, 0)), "FULL", dev);
                grid.add(Map.of("unigramWeight", w, "parentBlend", pb, "mrr", r.mrr(), "hit1", r.hit1(), "hit5", r.hit5()));
                if (r.mrr() > bestMrr + 1e-9) {
                    bestMrr = r.mrr();
                    best = new double[]{w, pb};
                }
            }
        }
        Report r = run(lib.index(TextIndex.Mode.FULL, new TextIndex.Options(best[0], best[1], 0)), "FULL", dev);
        double maxNeg = 0;
        for (Row row : r.rows()) {
            if (row.relevant().isEmpty()) {
                maxNeg = Math.max(maxNeg, row.coverage());
            }
        }
        double th = Math.ceil((maxNeg + 1e-9) * 100) / 100;
        long falseFlags = r.rows().stream().filter(x -> !x.relevant().isEmpty() && x.coverage() < th).count();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("tuningQueries", dev.size());
        out.put("best", Map.of("unigramWeight", best[0], "parentBlend", best[1], "mrr", bestMrr));
        out.put("minCoverage", th);
        out.put("positivesBelowThreshold", falseFlags);
        out.put("grid", grid);
        return out;
    }

    /**
     * 命令行：对六种检索模式（UNIGRAM、BIGRAM、BIGRAM_UNI、DICT、PARENT_CHILD、FULL）各跑一遍，结果写成 JSON。
     * 用法：RetrievalEval [输出文件，默认 runtime/kb/retrieval.json] [标注集，默认 kb/qrels.yaml；留出集为 kb/qrels-holdout.yaml]；
     * RetrievalEval tune [输出文件]：只用已看过的两组查询做参数网格搜索。
     */
    public static void main(String[] args) throws IOException {
        KbLibrary lib = KbLibrary.load();
        if (args.length > 0 && args[0].equals("tune")) {
            Map<String, Object> t = tune(lib);
            System.out.println("调参集 " + t.get("tuningQueries") + " 条；最优 " + t.get("best") + "；依据不足阈值 " + t.get("minCoverage")
                    + "（正例低于阈值 " + t.get("positivesBelowThreshold") + " 条）");
            Path p = Path.of(args.length > 1 ? args[1] : "runtime/kb/tune.json");
            if (p.getParent() != null) {
                Files.createDirectories(p.getParent());
            }
            new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(p.toFile(), t);
            System.out.println("已写入 " + p.toAbsolutePath());
            return;
        }
        String set = args.length > 1 ? args[1] : "kb/qrels.yaml";
        List<KbModel.Qrel> qrels = KbLibrary.qrels(set);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("qrels", set);
        out.put("corpus", lib.corpus().all().size());
        out.put("digests", lib.corpus().digests());
        out.put("options", lib.index().options());
        List<Report> reports = new ArrayList<>();
        for (TextIndex.Mode m : TextIndex.Mode.values()) {
            Report r = run(lib, m, qrels);
            reports.add(r);
            System.out.printf("%-13s Hit@1 %.3f  Hit@3 %.3f  Hit@5 %.3f  MRR %.3f  负例提示 %d/%d  正例误提示 %d/%d%n", r.mode(),
                    r.hit1(), r.hit3(), r.hit5(), r.mrr(), r.rejected(), r.negatives(), r.falseRejects(), r.positives());
        }
        out.put("reports", reports);
        Path p = Path.of(args.length > 0 ? args[0] : "runtime/kb/retrieval.json");
        if (p.getParent() != null) {
            Files.createDirectories(p.getParent());
        }
        new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(p.toFile(), out);
        System.out.println("已写入 " + p.toAbsolutePath());
    }

}
