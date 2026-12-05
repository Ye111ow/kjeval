package cn.edu.cumt.kjeval.ui;

import javafx.scene.image.Image;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.PixelReader;
import javafx.scene.image.WritableImage;

import java.io.InputStream;
import java.util.Arrays;

/**
 * 软件光栅化器：深度缓冲、透视校正的纹理坐标与逐顶点光照插值、近平面裁剪、按距离选择纹理层级（mipmap）和雾化。
 * <p>
 * 不依赖显卡，在无图形界面的截图环境和普通桌面上画面一致。坐标约定与 {@link Tunnel3DView} 相同：x 东、y 上、z 北。
 * 调用顺序：{@link #resize} → {@link #camera} → {@link #clear} → 多次 {@link #polygon} → {@link #image}。
 */
final class SoftRaster {
    /** 纹理：正方形、边长为 2 的幂，预先生成各级缩小图。 */
    static final class Texture {
        final int[][] levels;
        final int[] sizes;
        /** 一次重复对应的长度（米）：纹理坐标 = 米 / tile。 */
        final double tile;

        Texture(int[] argb, int size, double tile) {
            this.tile = tile;
            int n = Integer.numberOfTrailingZeros(size) + 1;
            levels = new int[n][];
            sizes = new int[n];
            levels[0] = argb;
            sizes[0] = size;
            for (int k = 1; k < n; k++) {
                int s = sizes[k - 1] / 2;
                int[] src = levels[k - 1];
                int[] dst = new int[s * s];
                int ps = sizes[k - 1];
                for (int y = 0; y < s; y++) {
                    for (int x = 0; x < s; x++) {
                        int a = 0;
                        int r = 0;
                        int g = 0;
                        int b = 0;
                        for (int j = 0; j < 4; j++) {
                            int c = src[(y * 2 + (j >> 1)) * ps + x * 2 + (j & 1)];
                            a += c >>> 24;
                            r += (c >> 16) & 255;
                            g += (c >> 8) & 255;
                            b += c & 255;
                        }
                        dst[y * s + x] = (a / 4) << 24 | (r / 4) << 16 | (g / 4) << 8 | (b / 4);
                    }
                }
                levels[k] = dst;
                sizes[k] = s;
            }
        }

        /** 从类路径读取 JPG/PNG，缩放到 size×size。 */
        static Texture load(String resource, int size, double tile) {
            try (InputStream in = SoftRaster.class.getResourceAsStream(resource)) {
                if (in == null) {
                    return solid(0xFF808080, tile);
                }
                Image img = new Image(in, size, size, false, true);
                PixelReader pr = img.getPixelReader();
                int[] px = new int[size * size];
                pr.getPixels(0, 0, size, size, PixelFormat.getIntArgbInstance(), px, 0, size);
                return new Texture(px, size, tile);
            } catch (Exception e) {
                return solid(0xFF808080, tile);
            }
        }

        static Texture solid(int argb, double tile) {
            int[] px = new int[4];
            Arrays.fill(px, argb);
            return new Texture(px, 2, tile);
        }
    }

    private int w;
    private int h;
    private int[] color = new int[0];
    private float[] depth = new float[0];
    private int[] ids = new int[0];
    private int curId;
    private double alpha = 1;

    /** 半透明多边形：与已画内容按 alpha 混合，做深度测试但不写深度与部件编号（透视显示用，需由远到近调用）。 */
    void polygonAlpha(double[] xyz, double[] light, double[] fog, int tint, double a) {
        alpha = a;
        polygon(xyz, null, light, fog, null, tint, false);
        alpha = 1;
    }
    private WritableImage img;

    // 相机
    private double ex;
    private double ey;
    private double ez;
    private final double[] rt = new double[3];
    private final double[] up = new double[3];
    private final double[] fw = new double[3];
    private double focal;
    private double cx;
    private double cy;
    private final double near;
    private int fogRgb;

    SoftRaster(double near) {
        this.near = near;
    }

    int width() {
        return w;
    }

    int height() {
        return h;
    }

    void resize(int width, int height) {
        width = Math.max(1, width);
        height = Math.max(1, height);
        if (width == w && height == h) {
            return;
        }
        w = width;
        h = height;
        color = new int[w * h];
        depth = new float[w * h];
        ids = new int[w * h];
        img = new WritableImage(w, h);
    }

    void camera(double eyeX, double eyeY, double eyeZ, double[] right, double[] upv, double[] forward, double focalPx, double centerX, double centerY) {
        ex = eyeX;
        ey = eyeY;
        ez = eyeZ;
        System.arraycopy(right, 0, rt, 0, 3);
        System.arraycopy(upv, 0, up, 0, 3);
        System.arraycopy(forward, 0, fw, 0, 3);
        focal = focalPx;
        cx = centerX;
        cy = centerY;
    }

    void clear(int fog) {
        fogRgb = fog & 0xFFFFFF;
        Arrays.fill(color, 0xFF000000 | fogRgb);
        Arrays.fill(depth, 0f);
        Arrays.fill(ids, 0);
    }

    /** 屏幕点处最前面的面片所属部件编号（0 表示背景），用于鼠标点选。 */
    int idAt(int x, int y) {
        if (x < 0 || y < 0 || x >= w || y >= h) {
            return 0;
        }
        return ids[y * w + x];
    }

    /** 带部件编号的多边形，编号写入编号缓冲区。 */
    void polygon(double[] xyz, double[] uv, double[] light, double[] fog, Texture tex, int tint, boolean alphaTest, int id) {
        curId = id;
        polygon(xyz, uv, light, fog, tex, tint, alphaTest);
        curId = 0;
    }

    /** 相机空间坐标 {右, 上, 前}。 */
    double[] toCamera(double x, double y, double z) {
        double dx = x - ex;
        double dy = y - ey;
        double dz = z - ez;
        return new double[]{dx * rt[0] + dy * rt[1] + dz * rt[2], dx * up[0] + dy * up[1] + dz * up[2], dx * fw[0] + dy * fw[1] + dz * fw[2]};
    }

    /** 屏幕点 (x, y) 处深度缓冲中的 1/z（0 表示该处没有画任何东西）。 */
    float depthAt(int x, int y) {
        if (x < 0 || y < 0 || x >= w || y >= h) {
            return 0;
        }
        return depth[y * w + x];
    }

    /**
     * 画一个凸多边形。
     *
     * @param xyz   世界坐标，每顶点 3 个数
     * @param uv    纹理坐标（米），每顶点 2 个数；无纹理时为 null
     * @param light 每顶点光照系数（1 为原色）
     * @param fog   每顶点雾化比例（0～1）
     * @param tex   纹理，可为 null
     * @param tint  颜色（有纹理时作为乘数，0xFFFFFF 表示原色）
     * @param alphaTest 纹理透明处（alpha&lt;128）不画，用于金属网
     */
    void polygon(double[] xyz, double[] uv, double[] light, double[] fog, Texture tex, int tint, boolean alphaTest) {
        int n = xyz.length / 3;
        // 顶点：相机空间 x, y, z, u, v, L, F
        double[][] v = new double[n][];
        boolean anyFront = false;
        boolean allLeft = true;
        boolean allRight = true;
        boolean allTop = true;
        boolean allBottom = true;
        double kx = (w / 2.0 + 2) / focal;
        double ky = (h / 2.0 + 2) / focal;
        for (int i = 0; i < n; i++) {
            double[] c = toCamera(xyz[i * 3], xyz[i * 3 + 1], xyz[i * 3 + 2]);
            v[i] = new double[]{c[0], c[1], c[2], uv == null ? 0 : uv[i * 2], uv == null ? 0 : uv[i * 2 + 1], light[i], fog[i]};
            anyFront |= c[2] > near;
            double zz = Math.max(c[2], near);
            allLeft &= c[0] < -zz * kx;
            allRight &= c[0] > zz * kx;
            allTop &= c[1] > zz * ky;
            allBottom &= c[1] < -zz * ky;
        }
        if (!anyFront || allLeft || allRight || allTop || allBottom) {
            return;
        }
        double[][] cl = clip(v);
        if (cl.length < 3) {
            return;
        }
        int level = 0;
        if (tex != null) {
            double zAvg = 0;
            for (double[] q : cl) {
                zAvg += q[2];
            }
            zAvg /= cl.length;
            double texelsPerPixel = tex.sizes[0] / tex.tile * zAvg / focal;
            level = texelsPerPixel <= 1 ? 0 : Math.min(tex.levels.length - 1, (int) (Math.log(texelsPerPixel) / Math.log(2) + 0.5));
        }
        double[][] s = new double[cl.length][];
        for (int i = 0; i < cl.length; i++) {
            double[] q = cl[i];
            double iz = 1 / q[2];
            s[i] = new double[]{cx + q[0] * focal * iz, cy - q[1] * focal * iz, iz, q[3] / tex(tex) * iz, q[4] / tex(tex) * iz, q[5] * iz, q[6] * iz};
        }
        for (int i = 1; i + 1 < s.length; i++) {
            tri(s[0], s[i], s[i + 1], tex, level, tint, alphaTest);
        }
    }

    private static double tex(Texture t) {
        return t == null ? 1 : t.tile;
    }

    /** Sutherland–Hodgman：按 z ≥ near 裁剪，属性线性插值（在相机空间中线性，裁剪点准确）。 */
    private double[][] clip(double[][] in) {
        double[][] out = new double[in.length * 2][];
        int k = 0;
        for (int i = 0; i < in.length; i++) {
            double[] a = in[i];
            double[] b = in[(i + 1) % in.length];
            boolean ain = a[2] >= near;
            boolean bin = b[2] >= near;
            if (ain) {
                out[k++] = a;
            }
            if (ain != bin) {
                double t = (near - a[2]) / (b[2] - a[2]);
                double[] m = new double[a.length];
                for (int j = 0; j < a.length; j++) {
                    m[j] = a[j] + (b[j] - a[j]) * t;
                }
                m[2] = near;
                out[k++] = m;
            }
        }
        return Arrays.copyOf(out, k);
    }

    /** 边函数法光栅化三角形；属性按 1/z 透视校正插值。 */
    private void tri(double[] a, double[] b, double[] c, Texture tex, int level, int tint, boolean alphaTest) {
        double area = (b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0]);
        if (Math.abs(area) < 1e-6) {
            return;
        }
        double inv = 1 / area;
        int minX = Math.max(0, (int) Math.floor(Math.min(a[0], Math.min(b[0], c[0]))));
        int maxX = Math.min(w - 1, (int) Math.ceil(Math.max(a[0], Math.max(b[0], c[0]))));
        int minY = Math.max(0, (int) Math.floor(Math.min(a[1], Math.min(b[1], c[1]))));
        int maxY = Math.min(h - 1, (int) Math.ceil(Math.max(a[1], Math.max(b[1], c[1]))));
        if (minX > maxX || minY > maxY) {
            return;
        }
        // 重心坐标 wa、wb 关于 (px, py) 的线性系数
        double a0 = (b[1] - c[1]) * inv;
        double b0 = (c[0] - b[0]) * inv;
        double c0 = (b[0] * c[1] - b[1] * c[0]) * inv;
        double a1 = (c[1] - a[1]) * inv;
        double b1 = (a[0] - c[0]) * inv;
        double c1 = (c[0] * a[1] - c[1] * a[0]) * inv;
        int[] texPx = tex == null ? null : tex.levels[level];
        int ts = tex == null ? 0 : tex.sizes[level];
        int tm = ts - 1;
        int tr = (tint >> 16) & 255;
        int tg = (tint >> 8) & 255;
        int tb = tint & 255;
        int fr = (fogRgb >> 16) & 255;
        int fgc = (fogRgb >> 8) & 255;
        int fb = fogRgb & 255;
        double eps = -1e-6;
        for (int y = minY; y <= maxY; y++) {
            double py = y + 0.5;
            double px0 = minX + 0.5;
            double wa = a0 * px0 + b0 * py + c0;
            double wb = a1 * px0 + b1 * py + c1;
            int row = y * w;
            for (int x = minX; x <= maxX; x++, wa += a0, wb += a1) {
                double wc = 1 - wa - wb;
                if (wa < eps || wb < eps || wc < eps) {
                    continue;
                }
                double iz = wa * a[2] + wb * b[2] + wc * c[2];
                int idx = row + x;
                if (iz <= depth[idx]) {
                    continue;
                }
                double z = 1 / iz;
                double l = (wa * a[5] + wb * b[5] + wc * c[5]) * z;
                double f = (wa * a[6] + wb * b[6] + wc * c[6]) * z;
                int r;
                int g;
                int bl;
                if (texPx != null) {
                    double u = (wa * a[3] + wb * b[3] + wc * c[3]) * z;
                    double vv = (wa * a[4] + wb * b[4] + wc * c[4]) * z;
                    int t = texPx[(((int) Math.floor(vv * ts)) & tm) * ts + (((int) Math.floor(u * ts)) & tm)];
                    if (alphaTest && (t >>> 24) < 128) {
                        continue;
                    }
                    r = ((t >> 16) & 255) * tr / 255;
                    g = ((t >> 8) & 255) * tg / 255;
                    bl = (t & 255) * tb / 255;
                } else {
                    r = tr;
                    g = tg;
                    bl = tb;
                }
                double k = l * (1 - f);
                int rr = (int) (r * k + fr * f);
                int gg = (int) (g * k + fgc * f);
                int bb = (int) (bl * k + fb * f);
                if (alpha < 1) {
                    int old = color[idx];
                    rr = (int) (Math.min(255, rr) * alpha + ((old >> 16) & 255) * (1 - alpha));
                    gg = (int) (Math.min(255, gg) * alpha + ((old >> 8) & 255) * (1 - alpha));
                    bb = (int) (Math.min(255, bb) * alpha + (old & 255) * (1 - alpha));
                    color[idx] = 0xFF000000 | rr << 16 | gg << 8 | bb;
                    continue;
                }
                color[idx] = 0xFF000000 | Math.min(255, rr) << 16 | Math.min(255, gg) << 8 | Math.min(255, bb);
                depth[idx] = (float) iz;
                ids[idx] = curId;
            }
        }
    }

    /** 把颜色缓冲写入图像。 */
    WritableImage image() {
        img.getPixelWriter().setPixels(0, 0, w, h, PixelFormat.getIntArgbPreInstance(), color, 0, w);
        return img;
    }
}
