package cn.edu.cumt.kjeval.eval.twin;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 通风网络解算（Hardy Cross 迭代法）。
 * 风路阻力定律 h = R·Q|Q|（h 单位 Pa，R 单位 N·s²/m⁸，Q 单位 m³/s）；主通风机特性 H = a − b·Q²。
 * 每个回路的风量修正 ΔQ = −Σ s(R·Q|Q| − H_fan) / Σ (2R|Q| + |dH/dQ|)，逐回路修正直至收敛。
 * 初始风量须满足节点风量平衡，修正只在回路上进行，因此迭代过程中节点平衡始终成立。
 */
public final class VentNetwork {
    /** 一条风路（分支）。fanA、fanB 不为 0 时表示该风路含主通风机。 */
    public static final class Branch {
        public final String id;
        public final String name;
        public final int from;
        public final int to;
        public double r;
        public final double fanA;
        public final double fanB;
        public double q;

        public Branch(String id, String name, int from, int to, double r, double fanA, double fanB, double q0) {
            this.id = id;
            this.name = name;
            this.from = from;
            this.to = to;
            this.r = r;
            this.fanA = fanA;
            this.fanB = fanB;
            this.q = q0;
        }

        double fanH() {
            return fanA == 0 ? 0 : fanA - fanB * q * q;
        }

        double fanSlope() {
            return fanA == 0 ? 0 : Math.abs(2 * fanB * q);
        }
    }

    /** 回路：风路编号与方向（+1 顺回路方向，−1 逆向）。 */
    public record Loop(int[] branches, int[] signs) {
    }

    /** 解算结果。 */
    public record Result(int iterations, double maxCorrection, boolean converged) {
    }

    private final List<Branch> branches = new ArrayList<>();
    private final List<Loop> loops = new ArrayList<>();

    public Branch add(Branch b) {
        branches.add(b);
        return b;
    }

    public void loop(int[] branchIdx, int[] signs) {
        loops.add(new Loop(branchIdx, signs));
    }

    public List<Branch> branches() {
        return branches;
    }

    public Branch branch(String id) {
        return branches.stream().filter(b -> b.id.equals(id)).findFirst().orElseThrow();
    }

    public Result solve(int maxIter, double tol) {
        double maxCorr = 0;
        for (int it = 1; it <= maxIter; it++) {
            maxCorr = 0;
            for (Loop l : loops) {
                double f = 0;
                double df = 0;
                for (int k = 0; k < l.branches().length; k++) {
                    Branch b = branches.get(l.branches()[k]);
                    int s = l.signs()[k];
                    f += s * (b.r * b.q * Math.abs(b.q) - b.fanH());
                    df += 2 * b.r * Math.abs(b.q) + b.fanSlope();
                }
                double dq = df == 0 ? 0 : -f / df;
                for (int k = 0; k < l.branches().length; k++) {
                    branches.get(l.branches()[k]).q += l.signs()[k] * dq;
                }
                maxCorr = Math.max(maxCorr, Math.abs(dq));
            }
            if (maxCorr < tol) {
                return new Result(it, maxCorr, true);
            }
        }
        return new Result(maxIter, maxCorr, false);
    }

    /** 节点风量不平衡量的最大值（用于验证）。 */
    public double maxImbalance() {
        Map<Integer, Double> sum = new HashMap<>();
        for (Branch b : branches) {
            sum.merge(b.from, -b.q, Double::sum);
            sum.merge(b.to, b.q, Double::sum);
        }
        return sum.values().stream().mapToDouble(Math::abs).max().orElse(0);
    }
}
